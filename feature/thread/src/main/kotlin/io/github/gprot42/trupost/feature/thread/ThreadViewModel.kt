package io.github.gprot42.trupost.feature.thread

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.AttachmentPreviews
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.providers.masked.Masked
import io.github.gprot42.trupost.providers.masked.MaskedAddresses
import io.github.gprot42.trupost.core.data.SmartReplySource
import io.github.gprot42.trupost.core.data.AccountRepository
import io.github.gprot42.trupost.core.data.AssistantCard
import io.github.gprot42.trupost.core.data.AssistantRepository
import io.github.gprot42.trupost.core.data.MessageSecurity
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import io.github.gprot42.trupost.core.data.OpenedFile
import io.github.gprot42.trupost.core.data.OpenedMail
import io.github.gprot42.trupost.core.data.PgpMail
import io.github.gprot42.trupost.core.data.SmimeMail
import io.github.gprot42.trupost.core.data.SecurityRepository
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.data.OpenedFromList
import io.github.gprot42.trupost.core.mime.InviteAnswer
import io.github.gprot42.trupost.core.data.Invites
import io.github.gprot42.trupost.core.data.MailSelection
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.MailFolder
import io.github.gprot42.trupost.core.data.FolderEditResult
import io.github.gprot42.trupost.core.data.InlineImages
import io.github.gprot42.trupost.core.data.FolderRepository
import io.github.gprot42.trupost.core.data.MailSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import io.github.gprot42.trupost.core.data.MailActions
import io.github.gprot42.trupost.core.data.MailRules
import io.github.gprot42.trupost.core.data.UnsubscribeOptions
import io.github.gprot42.trupost.core.data.Unsubscriber
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import io.github.gprot42.trupost.core.data.MailRepository
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.ThreadId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Optional
import javax.inject.Inject

data class SenderInfo(
    val address: String,
    val name: String,
    val vip: Boolean,
    val unsubscribe: UnsubscribeOptions?,
    val accountId: String,
)

private val MessageDetail.unsubscribe: UnsubscribeOptions?
    get() = UnsubscribeOptions.parse(summary.listUnsubscribe, summary.listUnsubscribePost)

data class ThreadPlace(
    val accountId: AccountId,
    val labels: Set<String>,
    val folders: List<MailFolder>,
    /** Whether Move to can offer "New folder…" (the provider lets apps make folders). */
    val canMakeFolder: Boolean = false,
    /** Your own addresses in this account, in lower case. */
    val own: Set<String> = emptySet(),
) {
    val inSpam: Boolean get() = SystemLabels.SPAM in labels
    val inInbox: Boolean get() = SystemLabels.INBOX in labels

    /** Gmail labels can be ticked on and off; folders can only be moved between. */
    val labelChoices: List<MailFolder> get() = folders.filter { it.isLabel }
}

sealed interface ThreadEvent {
    data class OpenFile(val uri: android.net.Uri, val mimeType: String) : ThreadEvent
    data class MaskedSwitched(val email: String, val enabled: Boolean) : ThreadEvent
    data object MaskedFailed : ThreadEvent
    data object FolderExists : ThreadEvent
    data object FolderFailed : ThreadEvent
    data object AttachmentFailed : ThreadEvent

    /** Public keys were saved for these addresses (none: the file held no key). */
    data class KeysSaved(val addresses: List<String>) : ThreadEvent

    /**
     * The thread left the inbox (archived/deleted/marked unread): go back, where the inbox offers Undo, or open
     * [next] when the "after archiving or deleting" setting asks for the neighbouring conversation.
     */
    data class Close(val next: ThreadId? = null) : ThreadEvent

    data class InviteAnswered(val answer: InviteAnswer) : ThreadEvent

    data object InviteProposed : ThreadEvent

    data object InviteFailed : ThreadEvent

    data object Unsubscribed : ThreadEvent
    data object UnsubscribeFailed : ThreadEvent
    data class OpenUnsubscribePage(val url: String) : ThreadEvent
}

// One collaborator, and one function, per thing a person can do with a conversation.
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel
class ThreadViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val mail: MailRepository,
    private val actions: MailActions,
    private val rules: MailRules,
    private val unsubscriber: Unsubscriber,
    private val accounts: AccountRepository,
    private val assistant: AssistantRepository,
    private val securityRepo: SecurityRepository,
    /** Absent in the F-Droid build: the only implementation is Google's closed-source ML Kit. */
    private val smartReplies: Optional<SmartReplySource>,
    private val settingsRepo: SettingsRepository,
    private val openedFrom: OpenedFromList,
    private val folderRepo: FolderRepository,
    private val invites: Invites,
    private val pgpMail: PgpMail,
    private val smimeMail: SmimeMail,
    /** Pictures of photo and PDF attachments, drawn on the phone. */
    val previews: AttachmentPreviews,
    private val masked: MaskedAddresses,
    /** Pictures shown inside a message's text. */
    val inlineImages: InlineImages,
) : ViewModel() {

    private val threadId = ThreadId(checkNotNull(savedStateHandle.get<String>(ARG_THREAD_ID)))

    val settings: StateFlow<MailSettings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, MailSettings())

    /** Set when opened from an ungrouped list: show and act on this one message, not the conversation. */
    private val onlyMessage: MessageId? = savedStateHandle.get<String>(ARG_MESSAGE_ID)?.let(::MessageId)

    /** What archive, delete, move and label apply to. */
    private val target: MailSelection
        get() = onlyMessage?.let { MailSelection(messages = listOf(it)) } ?: MailSelection(threads = listOf(threadId))

    /** Null while loading; empty if the thread was deleted on the server. */
    private val stored = mail.observeThread(threadId)
        .map { list -> if (onlyMessage == null) list else list.filter { it.summary.id == onlyMessage } }

    /**
     * Encrypted messages in this conversation, opened with your key. Kept here only: the readable text is never
     * written to the phone's storage and is gone when the conversation closes.
     */
    private val _opened = MutableStateFlow<Map<String, OpenedMail>>(emptyMap())
    val opened: StateFlow<Map<String, OpenedMail>> = _opened.asStateFlow()

    /** Messages that carry a public key which could be saved. */
    val offeredKeys: StateFlow<Set<String>> = stored
        .map { list -> list.filter { it.body != null && pgpMail.offersKey(it) }.map { it.summary.id.value }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Null while loading; empty if the thread was deleted on the server. Encrypted messages appear opened. */
    val messages: StateFlow<List<MessageDetail>?> = combine(stored, _opened) { list, opened ->
        list.map { m ->
            val read = opened[m.summary.id.value] ?: return@map m
            val files = smimeMail.visibleAttachments(m.copy(attachments = pgpMail.visibleAttachments(m)))
            // Signed-only mail keeps its own text; only its signature file is tucked away.
            if (read.body != null) m.copy(body = read.body, attachments = files) else m.copy(attachments = files)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // Open each encrypted message once, as its body arrives.
        viewModelScope.launch {
            stored.collect { list ->
                list.filter { it.body != null && it.summary.id.value !in _opened.value }.forEach { m ->
                    val result = when {
                        pgpMail.looksEncrypted(m) -> pgpMail.open(m)
                        smimeMail.concerns(m) -> smimeMail.open(m)
                        else -> return@forEach
                    }
                    _opened.update { it + (m.summary.id.value to result) }
                }
            }
        }
    }

    /** Opens a file that was inside an encrypted message. */
    fun openDecryptedFile(messageId: String, file: OpenedFile) {
        viewModelScope.launch {
            runCatching { pgpMail.uriFor(messageId, file) }
                .onSuccess { _events.send(ThreadEvent.OpenFile(it, file.mimeType)) }
                .onFailure { _events.send(ThreadEvent.AttachmentFailed) }
        }
    }

    /** Opens a message encrypted to a security key: the app-wide prompt asks for the PIN and the key. */
    fun openWithSecurityKey(messageId: String) {
        viewModelScope.launch {
            val message = stored.first().firstOrNull { it.summary.id.value == messageId } ?: return@launch
            val result = pgpMail.openWithSecurityKey(message)
            _opened.update { it + (messageId to result) }
        }
    }

    /** Which of your masked addresses each message came to, by message ID (only those that came to one). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val maskedFor: StateFlow<Map<String, Masked>> = stored.flatMapLatest { list ->
        val recipients = list.associate { m ->
            m.summary.id.value to (EmailAddress.parseList(m.summary.to) + EmailAddress.parseList(m.summary.cc)).map { it.address.lowercase() }
        }
        val everyone = recipients.values.flatten().distinct()
        if (everyone.isEmpty()) {
            flowOf(emptyMap())
        } else {
            masked.observeFor(everyone).map { found ->
                recipients.mapNotNull { (id, to) -> found.firstOrNull { it.email in to }?.let { id to it } }.toMap()
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Switches a masked address off (or back on) at its service, straight from a message that came to it. */
    fun setMaskedEnabled(address: Masked, enabled: Boolean) {
        viewModelScope.launch {
            runCatching { masked.setEnabled(address, enabled) }
                .onSuccess { _events.send(ThreadEvent.MaskedSwitched(address.email, enabled)) }
                .onFailure {
                    MailLog.w(TAG, "couldn't switch the masked address", it)
                    _events.send(ThreadEvent.MaskedFailed)
                }
        }
    }

    /** Saves the public key a message carries, so mail to that person can be encrypted. */
    fun saveKey(messageId: String) {
        viewModelScope.launch {
            val message = stored.first().firstOrNull { it.summary.id.value == messageId } ?: return@launch
            val saved = runCatching { pgpMail.saveKeys(message) }.getOrDefault(emptyList())
            _events.send(ThreadEvent.KeysSaved(saved.flatMap { it.info.emails }.distinct()))
            // A message that couldn't be checked before may verify now.
            _opened.update { it - messageId }
        }
    }

    /** Privacy & security assessment per message ID, for messages whose body is loaded. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val security: StateFlow<Map<String, MessageSecurity>> = combine(
        messages.filterNotNull(),
        settingsRepo.settings.map { it.trustedSenders to it.safeMessages }.distinctUntilChanged(),
        ::Pair,
    ).mapLatest { (ms, marks) ->
        val (trusted, safe) = marks
        ms.filter { it.body != null }.associate { m ->
            val id = m.summary.id.value
            id to securityRepo.assess(m).copy(markedSafe = id in safe, senderTrusted = m.summary.from.address.lowercase() in trusted)
        }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val cards: StateFlow<List<AssistantCard>> =
        assistant.observeThread(threadId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun hideCard(card: AssistantCard) {
        viewModelScope.launch { assistant.hide(card) }
    }

    fun cardNotCorrect(card: AssistantCard) {
        viewModelScope.launch { assistant.notCorrect(card) }
    }

    /** Where the conversation is filed, and where it could go: for Move to, Label as and Report spam. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val place: StateFlow<ThreadPlace?> = messages.filterNotNull().map { it.firstOrNull()?.summary?.accountId }.distinctUntilChanged()
        .flatMapLatest { account ->
            if (account == null) {
                flowOf(null)
            } else {
                combine(mail.observeThreadLabels(threadId), folderRepo.observe(account), accounts.accounts) { labels, folders, all ->
                    val mine = all.firstOrNull { it.id == account }
                    val editable = mine?.let { !it.needsReauth && folderRepo.canEdit(it) } == true
                    val own = mine?.let { a -> (a.aliases.map { it.address } + a.email).map { it.lowercase() }.toSet() }.orEmpty()
                    ThreadPlace(account, labels, folders, canMakeFolder = editable, own = own)
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** What you've answered to invitations, by event UID. */
    val inviteAnswers: StateFlow<Map<String, InviteAnswer>> =
        invites.answers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Accept, maybe or decline: emails the organiser a calendar reply. [subject] words it ("Accepted: Lunch"). */
    @Suppress("TooGenericExceptionCaught") // any failure to send is reported the same way
    fun answerInvite(messageId: MessageId, answer: InviteAnswer, subject: (InviteAnswer, String) -> String) {
        viewModelScope.launch {
            try {
                invites.respond(messageId, answer, subject)
                _events.send(ThreadEvent.InviteAnswered(answer))
            } catch (e: Exception) {
                MailLog.w(TAG, "invite answer failed", e)
                _events.send(ThreadEvent.InviteFailed)
            }
        }
    }

    /** Asks the organiser to move the event to [newStartMillis]; [subject] and [body] word the email. */
    @Suppress("TooGenericExceptionCaught") // any failure to send is reported the same way
    fun proposeInviteTime(messageId: MessageId, newStartMillis: Long, subject: (String) -> String, body: String) {
        viewModelScope.launch {
            try {
                invites.propose(messageId, java.time.Instant.ofEpochMilli(newStartMillis), subject, body)
                _events.send(ThreadEvent.InviteProposed)
            } catch (e: Exception) {
                MailLog.w(TAG, "invite proposal failed", e)
                _events.send(ThreadEvent.InviteFailed)
            }
        }
    }

    fun moveTo(label: String) = closeAfter(moveOn = true) { actions.moveTo(target, label) }

    /** Move to's "New folder…": makes the folder on the server, then moves the conversation into it. */
    fun moveToNewFolder(name: String) {
        viewModelScope.launch {
            val accountId = place.value?.accountId ?: return@launch
            val account = accounts.accounts.first().firstOrNull { it.id == accountId } ?: return@launch
            when (val made = folderRepo.create(account, name)) {
                is FolderEditResult.Done -> made.labelId?.let(::moveTo)
                FolderEditResult.Exists -> _events.send(ThreadEvent.FolderExists)
                else -> _events.send(ThreadEvent.FolderFailed)
            }
        }
    }

    fun setLabel(labelId: String, on: Boolean) {
        viewModelScope.launch { actions.setLabel(target, labelId, on) }
    }

    val muted: StateFlow<Boolean> = rules.observeMuted(threadId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Short reply suggestions for the newest message, when it's from a person and the setting is on. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val suggestions: StateFlow<List<String>> = combine(messages.filterNotNull(), accounts.accounts, settingsRepo.settings) { ms, acc, s ->
        if (!s.smartReplies) null else SmartReplyInput.turns(ms, acc.map { it.email.lowercase() }.toSet())
    }.distinctUntilChanged().mapLatest { turns ->
        if (turns == null) emptyList() else runCatching { smartReplies.orElse(null)?.suggest(turns).orEmpty() }.getOrDefault(emptyList()).take(3)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The other party: the newest message not sent by one of your own accounts. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val sender: StateFlow<SenderInfo?> = combine(messages.filterNotNull(), accounts.accounts) { ms, acc ->
        val own = acc.map { it.email.lowercase() }.toSet()
        val m = ms.lastOrNull { it.summary.from.address.lowercase() !in own } ?: return@combine null
        m to ms.lastOrNull { it.unsubscribe != null }
    }.flatMapLatest { pair ->
        val (m, listMessage) = pair ?: return@flatMapLatest flowOf(null)
        rules.observeSender(m.summary.from.address).map { s ->
            SenderInfo(
                address = m.summary.from.address,
                name = m.summary.from.displayName,
                vip = s?.vip == true,
                unsubscribe = listMessage?.unsubscribe,
                accountId = m.summary.accountId.value,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _bodyLoadFailed = MutableStateFlow(false)
    val bodyLoadFailed: StateFlow<Boolean> = _bodyLoadFailed.asStateFlow()

    private val _events = Channel<ThreadEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        loadBodies()
        // Opening a conversation reads it.
        viewModelScope.launch { actions.setRead(target, read = true) }
    }

    fun archive() = closeAfter(moveOn = true) { actions.archive(target) }

    fun delete() = closeAfter(moveOn = true) { actions.trash(target) }

    fun markUnread() = closeAfter {
        if (onlyMessage != null) actions.setRead(target, read = false) else actions.markThreadUnread(threadId)
    }

    fun snooze(atMillis: Long) = closeAfter(moveOn = true) { rules.snooze(threadId, atMillis) }

    fun markSafe(messageId: String, safe: Boolean) {
        viewModelScope.launch { settingsRepo.setWarningsHidden(safe, messageId = messageId) }
    }

    fun trustSender(address: String, trusted: Boolean) {
        viewModelScope.launch { settingsRepo.setWarningsHidden(trusted, sender = address) }
    }

    fun setMessageTextZoom(percent: Int) {
        viewModelScope.launch { settingsRepo.setMessageTextZoom(percent) }
    }

    fun imagesLoaded(messageId: String) {
        viewModelScope.launch { settingsRepo.rememberImagesLoaded(messageId) }
    }

    fun alwaysLoadImagesFrom(address: String) {
        viewModelScope.launch { settingsRepo.setImagesFromSender(address, always = true) }
    }

    fun toggleMute() {
        viewModelScope.launch {
            if (muted.value) rules.unmute(threadId) else {
                rules.mute(threadId)
                _events.send(ThreadEvent.Close())
            }
        }
    }

    fun blockSender() {
        val s = sender.value ?: return
        closeAfter { rules.block(s.address) }
    }

    fun toggleVip() {
        val s = sender.value ?: return
        viewModelScope.launch { rules.setVip(s.address, !s.vip) }
    }

    fun unsubscribe() {
        val s = sender.value ?: return
        val options = s.unsubscribe ?: return
        viewModelScope.launch {
            _events.send(
                when (val outcome = unsubscriber.unsubscribe(s.address, s.accountId, options)) {
                    Unsubscriber.Outcome.Done -> ThreadEvent.Unsubscribed
                    is Unsubscriber.Outcome.OpenPage -> ThreadEvent.OpenUnsubscribePage(outcome.url)
                    Unsubscriber.Outcome.Failed -> ThreadEvent.UnsubscribeFailed
                },
            )
        }
    }

    fun setStarred(messageId: MessageId, starred: Boolean) {
        viewModelScope.launch { actions.setStarred(messageId, starred) }
    }

    /** [moveOn]: archive, delete and snooze may open the neighbouring conversation instead of going back. */
    private fun closeAfter(moveOn: Boolean = false, block: suspend () -> Unit) {
        viewModelScope.launch {
            // Before the action: afterwards this conversation is no longer in the list.
            val next = if (moveOn) openedFrom.neighbour(threadId, settingsRepo.current().afterThreadAction) else null
            block()
            _events.send(ThreadEvent.Close(next))
        }
    }

    fun loadBodies() {
        _bodyLoadFailed.value = false
        viewModelScope.launch {
            // A dropped connection or a busy server usually clears in seconds: try again quietly before saying so.
            for (wait in BODY_RETRY_WAITS_MS) {
                val failure = runCatching { mail.ensureBodies(threadId) }.exceptionOrNull() ?: return@launch
                if (failure is CancellationException) throw failure
                MailLog.w(TAG, "body load failed${if (wait > 0) "; trying again in $wait ms" else ""}", failure)
                if (wait == 0L) _bodyLoadFailed.value = true else delay(wait)
            }
        }
    }

    fun openAttachment(attachmentId: String, mimeType: String) {
        viewModelScope.launch {
            runCatching { mail.attachmentUri(attachmentId) }
                .onSuccess { _events.send(ThreadEvent.OpenFile(it, mimeType)) }
                .onFailure {
                    MailLog.w(TAG, "attachment failed", it)
                    _events.send(ThreadEvent.AttachmentFailed)
                }
        }
    }

    companion object {
        const val ARG_THREAD_ID = "threadId"
        const val ARG_MESSAGE_ID = "messageId"
        private const val TAG = "Thread"

        /** Pauses after each failed try; the last one (0) gives up and shows "Couldn't load". */
        private val BODY_RETRY_WAITS_MS = listOf(2_000L, 5_000L, 0L)
    }
}
