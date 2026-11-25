package com.example.mail.feature.compose

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.mail.core.common.MailLog
import com.example.mail.core.data.AccountRepository
import com.example.mail.core.data.SettingsRepository
import com.example.mail.core.data.DraftRepository
import com.example.mail.core.data.ReplyMode
import com.example.mail.core.data.SendCheck
import com.example.mail.core.model.Account
import com.example.mail.core.model.AccountId
import com.example.mail.core.model.Draft
import com.example.mail.core.model.DraftAttachment
import com.example.mail.core.model.MessageId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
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

sealed interface ComposeError {
    data object NoRecipients : ComposeError
    data class InvalidAddresses(val addresses: List<String>) : ComposeError
    data object AttachFailed : ComposeError
    data object LoadFailed : ComposeError
}

data class ComposeUiState(
    val loading: Boolean = true,
    val mode: ComposeMode = ComposeMode.NEW,
    val accounts: List<Account> = emptyList(),
    val from: AccountId? = null,
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val subject: String = "",
    val body: String = "",
    /** Where the cursor starts in [body]: after a suggested reply, otherwise at the top. */
    val bodyCursor: Int = 0,
    val showCcBcc: Boolean = false,
    val attachments: List<DraftAttachment> = emptyList(),
    val error: ComposeError? = null,
    val sending: Boolean = false,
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
) : ViewModel() {

    private val _state = MutableStateFlow(ComposeUiState())
    val state: StateFlow<ComposeUiState> = _state.asStateFlow()

    private val _events = Channel<ComposeEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val edits = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var draftId: String? = savedStateHandle[ARG_DRAFT_ID]
    /** The message as first shown (prefilled reply, signature…). Closing without changes discards it. */
    private var initial: ComposeUiState? = null

    init {
        viewModelScope.launch { load() }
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
            draftId = draft.id
            savedStateHandle[ARG_DRAFT_ID] = draft.id // survive process death without creating a second draft
            _state.value = ComposeUiState(
                loading = false,
                mode = if (draftId != null && mode == ComposeMode.DRAFT && draft.isReply) ComposeMode.REPLY else mode,
                accounts = all,
                from = draft.accountId,
                to = draft.to,
                cc = draft.cc,
                bcc = draft.bcc,
                subject = draft.subject,
                body = draft.body,
                bodyCursor = savedStateHandle.get<String>(ARG_BODY)?.takeIf { it.isNotBlank() && mode != ComposeMode.DRAFT }?.length ?: 0,
                showCcBcc = draft.cc.isNotBlank() || draft.bcc.isNotBlank(),
                attachments = draft.attachments,
            )
            if (mode != ComposeMode.DRAFT) initial = _state.value
        } catch (e: Exception) {
            MailLog.w(TAG, "could not open draft", e)
            _state.update { it.copy(loading = false, error = ComposeError.LoadFailed) }
        }
    }

    fun onTo(v: String) = edit { copy(to = v) }
    fun onCc(v: String) = edit { copy(cc = v) }
    fun onBcc(v: String) = edit { copy(bcc = v) }
    fun onSubject(v: String) = edit { copy(subject = v) }
    fun onBody(v: String) = edit { copy(body = v) }
    fun onFrom(id: AccountId) = edit { copy(from = id) }
    fun showCcBcc() = _state.update { it.copy(showCcBcc = true) }
    fun dismissError() = _state.update { it.copy(error = null) }

    private fun edit(change: ComposeUiState.() -> ComposeUiState) {
        _state.update { it.change().copy(error = if (it.error is ComposeError.AttachFailed) null else it.error) }
        edits.tryEmit(Unit)
    }

    fun addAttachments(uris: List<Uri>) {
        val id = draftId ?: return
        viewModelScope.launch {
            uris.forEach { uri ->
                runCatching { drafts.addAttachment(id, uri) }.onFailure {
                    MailLog.w(TAG, "attach failed", it)
                    _state.update { s -> s.copy(error = ComposeError.AttachFailed) }
                }
            }
            refreshAttachments()
        }
    }

    fun removeAttachment(attachment: DraftAttachment) {
        viewModelScope.launch {
            drafts.removeAttachment(attachment.id, attachment.path)
            refreshAttachments()
        }
    }

    fun send() = sendAt(null)

    /** Send later: same checks as Send, then the outbox holds it until [atMillis]. */
    fun schedule(atMillis: Long) = sendAt(atMillis)

    private fun sendAt(atMillis: Long?) {
        val s = _state.value
        val id = draftId ?: return
        when (val check = drafts.check(s.to, s.cc, s.bcc)) {
            SendCheck.NoRecipients -> _state.update { it.copy(error = ComposeError.NoRecipients) }
            is SendCheck.InvalidAddresses -> _state.update { it.copy(error = ComposeError.InvalidAddresses(check.addresses)) }
            SendCheck.Ok -> viewModelScope.launch {
                _state.update { it.copy(sending = true) }
                save()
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
        drafts.save(id, from, s.to, s.cc, s.bcc, s.subject, s.body)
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
        private const val AUTOSAVE_MS = 600L
        private const val TAG = "Compose"
    }
}
