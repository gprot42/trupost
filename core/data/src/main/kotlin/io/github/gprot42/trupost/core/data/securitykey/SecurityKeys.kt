package io.github.gprot42.trupost.core.data.securitykey

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.nfc.Tag
import android.nfc.tech.IsoDep
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.card.CardException
import io.github.gprot42.trupost.core.crypto.card.CardInfo
import io.github.gprot42.trupost.core.crypto.card.CardTransport
import io.github.gprot42.trupost.core.crypto.card.OpenPgpCard
import io.github.gprot42.trupost.core.crypto.card.PinBlockedException
import io.github.gprot42.trupost.core.crypto.card.WrongPinException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Why the app wants the security key; the prompt says so. */
enum class SecurityKeyPurpose { SET_UP, OPEN_MESSAGE, OPEN_DRAFT, SEND }

/** What the security-key prompt shows. One prompt at a time, app-wide; the main screen draws it. */
data class SecurityKeyPrompt(
    val purpose: SecurityKeyPurpose,
    val stage: Stage,
    /** After a wrong PIN: tries left before the key blocks it. */
    val triesLeft: Int? = null,
    val notice: Notice? = null,
) {
    enum class Stage {
        /** Type the key's PIN. */
        PIN,

        /** Hold the key to the phone, or plug it in. */
        PRESENT,

        /** Talking to the key: keep holding it. */
        WORKING,

        /** Too many wrong PINs; nothing more can be done here. */
        BLOCKED,
    }

    enum class Notice {
        /** A key was found, but not the one with this account's key on it. */
        WRONG_KEY,

        /** The key was taken away too soon, or the connection dropped. */
        CONNECTION_LOST,

        /** Not an OpenPGP security key, or its OpenPGP part is empty. */
        NOT_OPENPGP,

        /** Android was refused permission to use the plugged-in key. */
        USB_REFUSED,
    }
}

/** The person closed the security-key prompt. */
class SecurityKeyCancelledException : Exception("security key prompt cancelled")

/**
 * Brings a security key and the person together for one operation: asks for the PIN, waits for the key to be held
 * to the phone (NFC) or plugged in (USB), checks it is the right key, and runs the operation while it is there.
 * A wrong PIN asks again; a key pulled away too soon waits for it again. The PIN is cleared as soon as it is done.
 *
 * The screen side is small: the main activity shows [prompt], turns on NFC reader mode while there is one, passes
 * tags to [nfcTag], and the person's answers to [enterPin] and [cancel].
 */
@Singleton
class SecurityKeys @Inject constructor(@ApplicationContext private val context: Context) {
    private val _prompt = MutableStateFlow<SecurityKeyPrompt?>(null)
    val prompt: StateFlow<SecurityKeyPrompt?> = _prompt.asStateFlow()

    private val oneAtATime = Mutex()
    private var pinAnswer = CompletableDeferred<CharArray?>()
    private var cancelled = CompletableDeferred<Unit>()
    private val tags = Channel<CardTransport>(Channel.CONFLATED)
    private val usb get() = context.getSystemService(UsbManager::class.java)

    fun enterPin(pin: CharArray) {
        pinAnswer.complete(pin)
    }

    fun cancel() {
        pinAnswer.complete(null)
        cancelled.complete(Unit)
    }

    /** A tag the phone found while the prompt was up. Anything but a smartcard is ignored. */
    fun nfcTag(tag: Tag) {
        if (_prompt.value?.stage != SecurityKeyPrompt.Stage.PRESENT) return
        val isoDep = IsoDep.get(tag) ?: return
        runCatching { NfcCardTransport(isoDep) }
            .onSuccess(::offer)
            .onFailure { MailLog.w(TAG, "couldn't connect to the tag", it) }
    }

    /** A connected key, from NFC here or from a test. Ignored (and closed) when nothing is waiting for one. */
    internal fun offer(transport: CardTransport) {
        if (_prompt.value?.stage != SecurityKeyPrompt.Stage.PRESENT || tags.trySend(transport).isFailure) transport.close()
    }

    /**
     * Runs [block] with a connected key that [accept]s (the right key for the account). [block] gets the PIN to
     * check for what it does (signing and decrypting are checked separately). Throws
     * [SecurityKeyCancelledException] if the person gives up.
     */
    suspend fun <T> use(
        purpose: SecurityKeyPurpose,
        needsPin: Boolean,
        accept: (CardInfo) -> Boolean,
        block: suspend (OpenPgpCard, CardInfo, CharArray?) -> T,
    ): T = oneAtATime.withLock {
        cancelled = CompletableDeferred()
        var pin: CharArray? = null
        try {
            attempt(purpose, needsPin, accept, block) { pin = it }
        } finally {
            pin?.fill(Char(0))
            _prompt.value = null
            // Anything that arrived meanwhile belongs to no one now.
            tags.tryReceive().getOrNull()?.close()
        }
    }

    /** Ask, wait, try; again after a wrong PIN or a lost connection. [keepPin] lets [use] clear the PIN at the end. */
    private suspend fun <T> attempt(
        purpose: SecurityKeyPurpose,
        needsPin: Boolean,
        accept: (CardInfo) -> Boolean,
        block: suspend (OpenPgpCard, CardInfo, CharArray?) -> T,
        keepPin: (CharArray?) -> Unit,
    ): T {
        var pin: CharArray? = null
        var triesLeft: Int? = null
        var notice: SecurityKeyPrompt.Notice? = null
        while (true) {
            if (needsPin && pin == null) pin = askPin(purpose, triesLeft, notice).also(keepPin)
            _prompt.value = SecurityKeyPrompt(purpose, SecurityKeyPrompt.Stage.PRESENT, notice = notice)
            val transport = awaitKey()
            _prompt.value = SecurityKeyPrompt(purpose, SecurityKeyPrompt.Stage.WORKING)
            when (val outcome = once(purpose, transport, accept, block, pin)) {
                is Outcome.Done -> return outcome.value
                is Outcome.WrongPin -> {
                    pin?.fill(Char(0))
                    pin = null
                    triesLeft = outcome.triesLeft
                    notice = null
                }
                is Outcome.Again -> notice = outcome.notice
            }
        }
    }

    private sealed interface Outcome<out T> {
        class Done<T>(val value: T) : Outcome<T>
        class WrongPin(val triesLeft: Int) : Outcome<Nothing>
        class Again(val notice: SecurityKeyPrompt.Notice) : Outcome<Nothing>
    }

    /** Ready for the answer before the question shows, so a quick answer can't be lost. */
    private suspend fun askPin(purpose: SecurityKeyPurpose, triesLeft: Int?, notice: SecurityKeyPrompt.Notice?): CharArray {
        val answer = CompletableDeferred<CharArray?>().also { pinAnswer = it }
        if (cancelled.isCompleted) throw SecurityKeyCancelledException()
        _prompt.value = SecurityKeyPrompt(purpose, SecurityKeyPrompt.Stage.PIN, triesLeft, notice)
        return answer.await() ?: throw SecurityKeyCancelledException()
    }

    /** One go with the key that turned up. A blocked PIN ends everything once the person has read why. */
    @Suppress("SwallowedException") // each failure becomes what the prompt tells the person next
    private suspend fun <T> once(
        purpose: SecurityKeyPurpose,
        transport: CardTransport,
        accept: (CardInfo) -> Boolean,
        block: suspend (OpenPgpCard, CardInfo, CharArray?) -> T,
        pin: CharArray?,
    ): Outcome<T> = try {
        Outcome.Done(withContext(Dispatchers.IO) { transport.use { run(it, accept, block, pin) } })
    } catch (e: WrongKeyException) {
        Outcome.Again(SecurityKeyPrompt.Notice.WRONG_KEY)
    } catch (e: WrongPinException) {
        Outcome.WrongPin(e.triesLeft)
    } catch (e: PinBlockedException) {
        _prompt.value = SecurityKeyPrompt(purpose, SecurityKeyPrompt.Stage.BLOCKED)
        cancelled.await()
        throw SecurityKeyCancelledException()
    } catch (e: CardException) {
        MailLog.w(TAG, "the key refused", e)
        val missing = e.status == NO_OPENPGP || e.status == NO_KEY
        Outcome.Again(if (missing) SecurityKeyPrompt.Notice.NOT_OPENPGP else SecurityKeyPrompt.Notice.CONNECTION_LOST)
    } catch (e: IOException) {
        MailLog.w(TAG, "lost the key", e)
        Outcome.Again(SecurityKeyPrompt.Notice.CONNECTION_LOST)
    }

    private suspend fun <T> run(
        transport: CardTransport,
        accept: (CardInfo) -> Boolean,
        block: suspend (OpenPgpCard, CardInfo, CharArray?) -> T,
        pin: CharArray?,
    ): T {
        val card = OpenPgpCard(transport)
        card.select()
        val info = card.info()
        if (!accept(info)) throw WrongKeyException()
        if (pin != null && info.pinTriesLeft == 0) throw PinBlockedException()
        return block(card, info, pin)
    }

    private class WrongKeyException : IOException("not this account's key")

    /** The first key to turn up: held to the phone, or plugged in. Throws if the person cancels meanwhile. */
    private suspend fun awaitKey(): CardTransport = coroutineScope {
        val plugged = async { pluggedInKey() }
        val nfc = async { tags.receive() }
        val gaveUp = async { cancelled.await() }
        try {
            select {
                nfc.onAwait { it }
                plugged.onAwait { it }
                gaveUp.onAwait { throw SecurityKeyCancelledException() }
            }
        } finally {
            plugged.cancel()
            nfc.cancel()
            gaveUp.cancel()
        }
    }

    /** Watches for a key on USB; asks Android for permission to use it the first time. */
    private suspend fun pluggedInKey(): CardTransport {
        var asked: String? = null
        while (true) {
            val manager = usb
            val device = manager?.deviceList?.values?.firstOrNull { UsbCcidTransport.cardInterface(it) != null }
            when {
                manager == null || device == null -> asked = null
                manager.hasPermission(device) -> return withContext(Dispatchers.IO) { UsbCcidTransport.open(manager, device) }
                asked != device.deviceName -> {
                    asked = device.deviceName
                    if (!askPermission(manager, device)) {
                        _prompt.value = _prompt.value?.copy(notice = SecurityKeyPrompt.Notice.USB_REFUSED)
                    }
                    continue
                }
            }
            delay(USB_POLL_MS)
        }
    }

    private suspend fun askPermission(manager: UsbManager, device: UsbDevice): Boolean {
        val answer = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                answer.complete(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        return try {
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
            // Mutable: Android adds the answer to it.
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.requestPermission(device, pending)
            answer.await()
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private companion object {
        const val TAG = "SecurityKey"
        const val USB_POLL_MS = 700L
        const val NO_OPENPGP = 0x6A82
        const val NO_KEY = 0x6A88
        const val ACTION_USB_PERMISSION = "io.github.gprot42.trupost.USB_PERMISSION"
    }
}
