package io.github.gprot42.trupost.feature.compose

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.MissingPgpKeyException
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyCancelledException
import io.github.gprot42.trupost.core.ai.DraftText
import io.github.gprot42.trupost.core.html.ComposeHtml
import io.github.gprot42.trupost.core.data.AccountRepository
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.data.MailCrypto
import io.github.gprot42.trupost.core.data.MailRepository
import io.github.gprot42.trupost.core.data.PgpMail
import io.github.gprot42.trupost.core.data.SealedDraft
import io.github.gprot42.trupost.core.data.SmimeMail
import io.github.gprot42.trupost.core.data.RecipientSuggestions
import io.github.gprot42.trupost.core.data.RecipientMatcher
import io.github.gprot42.trupost.core.data.Contact
import io.github.gprot42.trupost.core.data.DraftRepository
import io.github.gprot42.trupost.core.data.ReplyMode
import io.github.gprot42.trupost.core.data.SendCheck
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Draft
import io.github.gprot42.trupost.core.model.DraftAttachment
import io.github.gprot42.trupost.core.model.MessageId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ComposeMode { NEW, REPLY, REPLY_ALL, FORWARD, DRAFT }

enum class RecipientField { TO, CC, BCC }

sealed interface ComposeError {
    data object NoRecipients : ComposeError
    data class InvalidAddresses(val addresses: List<String>) : ComposeError
    data object AttachFailed : ComposeError
    data object LoadFailed : ComposeError

    /** Encryption is on, but there is no OpenPGP key for these recipients. */
    data class NoKeys(val addresses: List<String>) : ComposeError

    /** Encryption names every recipient's key in the message itself, so everyone could see who was in Bcc. */
    data object EncryptedBcc : ComposeError

    /** Answering an encrypted message from an account that has no key: said up front, not found out afterwards. */
    data object ReplyNotEncrypted : ComposeError
}

data class ComposeUiState(
    val loading: Boolean = true,
    val mode: ComposeMode = ComposeMode.NEW,
    val accounts: List<Account> = emptyList(),
    val from: AccountId? = null,
    /** Sending from one of [from]'s aliases instead of its own address. */
    val fromAlias: EmailAddress? = null,
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val subject: String = "",
    val body: String = "",
    /** The body with its formatting, as the editor wrote it. Null until the body is edited, and after AI rewrites it. */
    val bodyHtml: String? = null,
    /** Where the cursor starts in [body]: after a suggested reply, otherwise at the top. */
    val bodyCursor: Int = 0,
    /** Goes up when the body is replaced from outside the text field (AI text accepted), so the field re-reads it. */
    val bodyRevision: Int = 0,
    val showCcBcc: Boolean = false,
    val attachments: List<DraftAttachment> = emptyList(),
    /** "Remind me if nobody replies by" this time; null for no reminder. */
    val followUpAt: Long? = null,
    /** Follow-up reminders are switched on in Settings, so the option is offered. */
    val followUpsOffered: Boolean = false,
    val error: ComposeError? = null,
    val sending: Boolean = false,
    /** Address suggestions for the name being typed in [suggestFor]. */
    val suggestions: List<Contact> = emptyList(),
    val suggestFor: RecipientField? = null,
    /** Send this message encrypted with OpenPGP (and keep the draft encrypted, on this phone only). */
    val encrypt: Boolean = false,
    /** The sending account has an OpenPGP key, so encryption can be offered. */
    val canEncrypt: Boolean = false,
)

sealed interface ComposeEvent {
    data object Closed : ComposeEvent
    data object Sent : ComposeEvent
}

@OptIn(FlowPreview::class)
@HiltViewModel
class ComposeViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val drafts: DraftRepository,
    private val accounts: AccountRepository,
    private val settings: SettingsRepository,
    private val recipients: RecipientSuggestions,
    private val crypto: MailCrypto,
    private val mail: MailRepository,
    private val pgpMail: PgpMail,
    private val smimeMail: SmimeMail,
) : ViewModel() {
    /** Loaded once per compose screen; the list doesn't change while you type. */
    private var contacts: List<Contact> = emptyList()

    private val _state = MutableStateFlow(ComposeUiState())
    val state: StateFlow<ComposeUiState> = _state.asStateFlow()

    private val _events = Channel<ComposeEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val edits = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var draftId: String? = savedStateHandle[ARG_DRAFT_ID]
    /** The message as first shown (prefilled reply, signature…). Closing without changes discards it. */
    private var initial: ComposeUiState? = null

    /** Files and pictures still being copied in; each gives whether it worked. Sending and closing wait for them. */
    private val attaching = mutableListOf<Deferred<Boolean>>()

    init {
        viewModelScope.launch { load() }
        viewModelScope.launch { contacts = runCatching { recipients.contacts() }.getOrDefault(emptyList()) }
        viewModelScope.launch { edits.debounce(AUTOSAVE_MS).collect { save() } }
    }

    private suspend fun load() {
        val all = accounts.accounts.first()
        val mode = savedStateHandle.get<String>(ARG_MODE)?.let { runCatching { ComposeMode.valueOf(it) }.getOrNull() }
            ?: if (draftId != null) ComposeMode.DRAFT else ComposeMode.NEW
        try {
            val draft: Draft = draftId?.let { drafts.get(it) } ?: when (mode) {
                ComposeMode.REPLY, ComposeMode.REPLY_ALL, ComposeMode.FORWARD -> {
                    val messageId = MessageId(checkNotNull(savedStateHandle.get<String>(ARG_MESSAGE_ID)))
                    drafts.createReply(messageId, mode.toReplyMode()).let { d ->
                        // A suggested reply chosen in the conversation goes above the signature and quote.
                        val start = savedStateHandle.get<String>(ARG_BODY)
                        if (start.isNullOrBlank()) d else d.copy(body = start + (if (d.body.startsWith("\n")) "" else "\n\n") + d.body)
                    }
                }
                else -> {
                    val requested = savedStateHandle.get<String>(ARG_ACCOUNT_ID)?.let(::AccountId)
                    // The account being viewed, else the "write new mail from" setting, else the first.
                    val preferred = settings.current().defaultAccountId?.let(::AccountId)
                    val account = all.firstOrNull { it.id == requested } ?: all.firstOrNull { it.id == preferred } ?: all.first()
                    drafts.createNew(account.id).let { d ->
                        val to = savedStateHandle.get<String>(ARG_TO)
                        if (to.isNullOrBlank()) d else d.copy(to = to)
                    }
                }
            }
            val canEncrypt = crypto.canEncrypt(draft.accountId.value)
            // Brought back after Android closed the app: what is here now is what you wrote, not the starting point.
            val restored = savedStateHandle.get<Boolean>(KEY_OPENED) == true
            savedStateHandle[KEY_OPENED] = true
            val answersEncrypted = !crypto.isSealed(draft.body) && answersEncrypted(mode)
            val opened = openEncrypted(draft, canEncrypt).let { if (answersEncrypted) it.copy(encrypt = canEncrypt) else it }
            draftId = draft.id
            drafts.opened(draft.id)
            savedStateHandle[ARG_DRAFT_ID] = draft.id // survive process death without creating a second draft
            _state.value = ComposeUiState(
                loading = false,
                mode = if (draftId != null && mode == ComposeMode.DRAFT && draft.isReply) ComposeMode.REPLY else mode,
                accounts = all,
                from = draft.accountId,
                fromAlias = draft.fromAlias,
                to = draft.to,
                cc = draft.cc,
                bcc = draft.bcc,
                subject = draft.subject,
                body = opened.text,
                bodyHtml = opened.html,
                encrypt = opened.encrypt,
                error = ComposeError.ReplyNotEncrypted.takeIf { answersEncrypted && !canEncrypt },
                canEncrypt = canEncrypt,
                bodyCursor = savedStateHandle.get<String>(ARG_BODY)?.takeIf { it.isNotBlank() && mode != ComposeMode.DRAFT }?.length ?: 0,
                showCcBcc = draft.cc.isNotBlank() || draft.bcc.isNotBlank(),
                attachments = draft.attachments,
                followUpAt = draft.followUpAtMillis,
                followUpsOffered = settings.current().followUpReminders,
            )
            if (mode != ComposeMode.DRAFT && !restored) initial = _state.value
            // Kept encrypted from the start, so it is still a message to encrypt if Android closes the app.
            if (opened.encrypt && !crypto.isSealed(draft.body)) edits.tryEmit(Unit)
        } catch (e: Exception) {
            MailLog.w(TAG, "could not open draft", e)
            _state.update { it.copy(loading = false, error = ComposeError.LoadFailed) }
        }
    }

    override fun onCleared() {
        draftId?.let(drafts::closed)
    }

    fun onTo(v: String) = editRecipients(RecipientField.TO, v)
    fun onCc(v: String) = editRecipients(RecipientField.CC, v)
    fun onBcc(v: String) = editRecipients(RecipientField.BCC, v)

    /** Replaces the half-typed name with the chosen address, ready for the next one. */
    fun pickSuggestion(contact: Contact) {
        val field = _state.value.suggestFor ?: return
        val current = _state.value.field(field)
        val kept = current.substring(0, lastSeparator(current) + 1).trimEnd()
        val prefix = if (kept.isEmpty()) "" else "$kept "
        editRecipients(field, prefix + RecipientMatcher.format(contact) + ", ", suggest = false)
    }

    fun dismissSuggestions() = _state.update { it.copy(suggestions = emptyList(), suggestFor = null) }

    private fun editRecipients(field: RecipientField, value: String, suggest: Boolean = true) {
        val token = value.substring(lastSeparator(value) + 1).trim()
        val already = (EmailAddress.parseList(_state.value.to) + EmailAddress.parseList(_state.value.cc) + EmailAddress.parseList(_state.value.bcc))
            .map { it.address.lowercase() }.toSet()
        val found = if (suggest && token.isNotEmpty() && '<' !in token) RecipientMatcher.match(contacts, token, already) else emptyList()
        edit {
            when (field) {
                RecipientField.TO -> copy(to = value)
                RecipientField.CC -> copy(cc = value)
                RecipientField.BCC -> copy(bcc = value)
            }.copy(suggestions = found, suggestFor = field.takeIf { found.isNotEmpty() })
        }
    }

    private fun ComposeUiState.field(f: RecipientField) = when (f) {
        RecipientField.TO -> to
        RecipientField.CC -> cc
        RecipientField.BCC -> bcc
    }

    /** Index of the last comma or semicolon outside a quoted name, or -1. */
    private fun lastSeparator(s: String): Int {
        var quoted = false
        var last = -1
        s.forEachIndexed { i, c ->
            if (c == '"') quoted = !quoted
            if (!quoted && (c == ',' || c == ';')) last = i
        }
        return last
    }
    fun onSubject(v: String) = edit { copy(subject = v) }

    /** Puts accepted AI text where the user's own words go, leaving the signature and any quoted message as they are. */
    fun replaceWriting(text: String) = edit {
        val updated = DraftText.replaceOwn(body, text)
        copy(body = updated, bodyHtml = null, bodyCursor = text.trim().length.coerceAtMost(updated.length), bodyRevision = bodyRevision + 1)
    }
    fun onBody(text: String, html: String?) = edit { copy(body = text, bodyHtml = html) }
    fun onFrom(id: AccountId, alias: EmailAddress? = null) {
        val before = _state.value
        edit { copy(from = id, fromAlias = alias) }
        viewModelScope.launch {
            // Each account and send-as address can have its own signature: put the new sender's in place.
            val old = before.from?.let { drafts.signatureBlock(it, before.fromAlias) }.orEmpty()
            val new = drafts.signatureBlock(id, alias)
            edit {
                val swapped = swapSignature(body, bodyHtml?.takeIf(ComposeHtml::hasFormatting), old, new) ?: return@edit this
                copy(body = swapped, bodyHtml = null, bodyRevision = bodyRevision + 1)
            }
            // Encryption needs the sending account's own key; another account may not have one.
            val has = crypto.canEncrypt(id.value)
            _state.update { it.copy(canEncrypt = has, encrypt = it.encrypt && has) }
        }
    }
    fun showCcBcc() = _state.update { it.copy(showCcBcc = true) }
    fun dismissError() = _state.update { it.copy(error = null) }

    /** "Remind me if nobody replies by" [at]; null takes the reminder off. */
    fun setFollowUp(at: Long?) = edit { copy(followUpAt = at) }

    private fun edit(change: ComposeUiState.() -> ComposeUiState) {
        _state.update { it.change().copy(error = if (it.error is ComposeError.AttachFailed) null else it.error) }
        edits.tryEmit(Unit)
    }

    fun addAttachments(uris: List<Uri>) {
        val id = draftId ?: return
        copying {
            val worked = uris.map { uri ->
                runCatching { drafts.addAttachment(id, uri) }.onFailure {
                    MailLog.w(TAG, "attach failed", it)
                    _state.update { s -> s.copy(error = ComposeError.AttachFailed) }
                }.isSuccess
            }
            refreshAttachments()
            worked.all { it }
        }
    }

    private fun copying(block: suspend () -> Boolean) {
        attaching.removeAll { it.isCompleted }
        attaching += viewModelScope.async { block() }
    }

    /** Waits for files still being copied in; false if one of them couldn't be. */
    private suspend fun attached(): Boolean = attaching.toList().filter { it.isActive }.awaitAll().all { it }

    /** A picture placed in the text: [onPlaced] gets the marker to put at the cursor. */
    fun insertPicture(uri: Uri, onPlaced: (String) -> Unit) {
        val id = draftId ?: return
        copying {
            val marker = runCatching { drafts.addInlinePicture(id, uri) }.onFailure { MailLog.w(TAG, "picture failed", it) }.getOrNull()
            if (marker == null) {
                _state.update { s -> s.copy(error = ComposeError.AttachFailed) }
            } else {
                onPlaced(marker)
                refreshAttachments()
            }
            marker != null
        }
    }

    fun removeAttachment(attachment: DraftAttachment) {
        viewModelScope.launch {
            drafts.removeAttachment(attachment.id, attachment.path)
            refreshAttachments()
        }
    }

    /**
     * The text to edit and whether encryption starts on. A draft kept encrypted is opened with your key. A reply to
     * an encrypted message starts encrypted too, without the unreadable block it would otherwise quote.
     */
    private suspend fun openEncrypted(draft: Draft, canEncrypt: Boolean): Opened {
        val body = draft.body
        if (crypto.isSealed(body)) {
            val plain = crypto.openDraft(body, withSecurityKey = true)
            if (plain == null) {
                MailLog.w(TAG, "couldn't open the encrypted draft")
                return Opened(body, draft.bodyHtml, encrypt = false)
            }
            val content = SealedDraft.split(plain, draft.bodyHtml)
            return Opened(content.text, content.html, encrypt = true)
        }
        val quoted = body.lines()
        val first = quoted.indexOfFirst { it.trimStart('>', ' ').startsWith(ARMOR_START) && it.startsWith(">") }
        val last = quoted.indexOfLast { it.trimStart('>', ' ').startsWith(ARMOR_END) && it.startsWith(">") }
        if (first < 0 || last < first) return Opened(body, draft.bodyHtml, encrypt = false)
        return Opened((quoted.take(first) + quoted.drop(last + 1)).joinToString("\n"), draft.bodyHtml, canEncrypt)
    }

    private data class Opened(val text: String, val html: String?, val encrypt: Boolean)

    /** Replying to, or forwarding, a message that came encrypted, in whichever form. */
    private suspend fun answersEncrypted(mode: ComposeMode): Boolean {
        if (mode != ComposeMode.REPLY && mode != ComposeMode.REPLY_ALL && mode != ComposeMode.FORWARD) return false
        val original = savedStateHandle.get<String>(ARG_MESSAGE_ID)?.let { mail.messageDetail(MessageId(it)) } ?: return false
        return pgpMail.looksEncrypted(original) || smimeMail.mayBeEncrypted(original)
    }

    fun onEncrypt(on: Boolean) {
        _state.update { it.copy(encrypt = on && it.canEncrypt, error = null) }
        edits.tryEmit(Unit)
    }

    fun send() = sendAt(null)

    /** Send later: same checks as Send, then the outbox holds it until [atMillis]. */
    fun schedule(atMillis: Long) = sendAt(atMillis)

    @Suppress("SwallowedException") // closing the security-key prompt is an answer: the message stays unsent
    private fun sendAt(atMillis: Long?) {
        val s = _state.value
        val id = draftId ?: return
        if (s.sending) return
        when (val check = drafts.check(s.to, s.cc, s.bcc)) {
            SendCheck.NoRecipients -> _state.update { it.copy(error = ComposeError.NoRecipients) }
            is SendCheck.InvalidAddresses -> _state.update { it.copy(error = ComposeError.InvalidAddresses(check.addresses)) }
            SendCheck.Ok -> viewModelScope.launch {
                if (s.encrypt) {
                    if (EmailAddress.parseList(s.bcc).isNotEmpty()) {
                        _state.update { it.copy(error = ComposeError.EncryptedBcc) }
                        return@launch
                    }
                    val everyone = (EmailAddress.parseList(s.to) + EmailAddress.parseList(s.cc) + EmailAddress.parseList(s.bcc)).map { it.address }
                    val from = s.from
                    if (from == null || crypto.methodFor(from.value, everyone) == null) {
                        _state.update { it.copy(error = ComposeError.NoKeys(crypto.missing(everyone))) }
                        return@launch
                    }
                }
                _state.update { it.copy(sending = true) }
                if (!attached()) {
                    _state.update { it.copy(sending = false, error = ComposeError.AttachFailed) }
                    return@launch
                }
                save()
                // An account whose key is on a security key seals and signs now, while the key is at hand.
                try {
                    drafts.sealWithSecurityKey(id)
                } catch (e: SecurityKeyCancelledException) {
                    _state.update { it.copy(sending = false) }
                    return@launch
                } catch (e: MissingPgpKeyException) {
                    _state.update { it.copy(sending = false, error = ComposeError.NoKeys(e.addresses)) }
                    return@launch
                }
                if (atMillis == null) drafts.send(id) else drafts.schedule(id, atMillis)
                _events.send(ComposeEvent.Sent)
            }
        }
    }

    /** Back or ✕: keep anything worth keeping as a draft, discard an untouched one. */
    fun close() {
        viewModelScope.launch {
            val id = draftId
            if (id != null) {
                attached()
                if (isEmpty()) drafts.delete(id) else save()
            }
            _events.send(ComposeEvent.Closed)
        }
    }

    fun discard() {
        viewModelScope.launch {
            draftId?.let { drafts.delete(it) }
            _events.send(ComposeEvent.Closed)
        }
    }

    /** Untouched since opening (new messages and replies only), or an existing draft emptied by the user. */
    private fun isEmpty(): Boolean {
        val now = _state.value
        val start = initial
        if (start != null) {
            return now.to == start.to && now.cc == start.cc && now.bcc == start.bcc &&
                now.subject == start.subject && now.body == start.body && now.attachments == start.attachments
        }
        return now.to.isBlank() && now.cc.isBlank() && now.bcc.isBlank() && now.subject.isBlank() &&
            now.body.isBlank() && now.attachments.isEmpty()
    }

    private suspend fun save() {
        val id = draftId ?: return
        val s = _state.value
        val from = s.from ?: return
        // Plain messages stay plain: the HTML is kept only when it carries formatting.
        val html = s.bodyHtml?.takeIf(ComposeHtml::hasFormatting)
        // An encrypted message is kept encrypted (to yourself) while it is a draft. That is also what tells the
        // rest of the app to keep it off the server's Drafts folder and to encrypt it when it is sent.
        val sealed = if (s.encrypt) crypto.sealDraft(from.value, s.body, html) else null
        drafts.save(
            id, from,
            DraftRepository.Fields(
                s.to, s.cc, s.bcc, s.subject, sealed ?: s.body, s.fromAlias,
                // Encrypted, the formatting is inside with the text.
                bodyHtml = html.takeIf { sealed == null },
                followUpAtMillis = s.followUpAt,
            ),
        )
    }

    private suspend fun refreshAttachments() {
        val id = draftId ?: return
        val draft = drafts.get(id) ?: return
        _state.update { it.copy(attachments = draft.attachments) }
    }

    private fun ComposeMode.toReplyMode() = when (this) {
        ComposeMode.REPLY_ALL -> ReplyMode.REPLY_ALL
        ComposeMode.FORWARD -> ReplyMode.FORWARD
        else -> ReplyMode.REPLY
    }

    companion object {
        const val ARG_DRAFT_ID = "draftId"
        const val ARG_MODE = "mode"
        const val ARG_MESSAGE_ID = "messageId"
        const val ARG_ACCOUNT_ID = "accountId"
        const val ARG_TO = "to"
        const val ARG_BODY = "body"
        private const val KEY_OPENED = "opened"
        private const val AUTOSAVE_MS = 600L
        private const val TAG = "Compose"
        private const val ARMOR_START = "-----BEGIN PGP MESSAGE-----"
        private const val ARMOR_END = "-----END PGP MESSAGE-----"
    }
}
