package io.github.gprot42.trupost.feature.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.assistant.Kind
import io.github.gprot42.trupost.core.data.AccountRepository
import io.github.gprot42.trupost.core.data.AssistantCard
import io.github.gprot42.trupost.core.data.AssistantRepository
import io.github.gprot42.trupost.core.data.DemoMailbox
import io.github.gprot42.trupost.core.data.DraftRepository
import io.github.gprot42.trupost.core.data.MailActions
import io.github.gprot42.trupost.core.data.MailRepository
import io.github.gprot42.trupost.core.data.MailRules
import io.github.gprot42.trupost.core.data.MailSettings
import io.github.gprot42.trupost.core.data.Notifier
import io.github.gprot42.trupost.core.data.NotifyMode
import io.github.gprot42.trupost.core.data.OpenedFromList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.Flow
import io.github.gprot42.trupost.core.data.MailSelection
import io.github.gprot42.trupost.core.model.MailFolder
import io.github.gprot42.trupost.core.data.FolderRepository
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.data.SwipeAction
import io.github.gprot42.trupost.core.data.SyncScheduler
import io.github.gprot42.trupost.core.data.UndoCenter
import io.github.gprot42.trupost.core.data.UndoableAction
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Draft
import io.github.gprot42.trupost.core.model.DraftStatus
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.ThreadSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Optional
import javax.inject.Inject

/** The unified views shown in the account sheet. Each is a label, across all (or one) accounts. */
enum class Mailbox(val label: String) {
    INBOX(SystemLabels.INBOX),
    /** First-time senders waiting for a decision (only when the screener is on). */
    SCREENER(SystemLabels.INBOX),
    SNOOZED(""),
    PACKAGES(""),
    TRAVEL(""),
    RECEIPTS(""),
    STARRED(SystemLabels.STARRED),

    /** Messages you're writing, on this phone. */
    DRAFTS(""),
    SENT(SystemLabels.SENT),

    /** Everything filed away: Gmail's archived mail, the Archive folder, and your folders. */
    ARCHIVE(SystemLabels.ARCHIVE),
    SPAM(SystemLabels.SPAM),
    TRASH(SystemLabels.TRASH),

    /** One of your folders or labels; which one is [InboxUiState.folder]. Not listed with the others. */
    FOLDER(""),
    ;

    /** Mailboxes whose mail regular sync doesn't fetch, so opening one fetches it. */
    val fetchOnOpen: Boolean get() = this == ARCHIVE || this == SPAM || this == FOLDER
}

/**
 * The mailboxes offered in the list, in order: the everyday ones first. Packages, Travel and Bills come last,
 * and only while Today cards are on, since nothing is ever found for them otherwise.
 */
fun listedMailboxes(screener: Boolean, todayCards: Boolean): List<Mailbox> {
    val everyday = Mailbox.entries.filter { it.assistantKinds == null && it != Mailbox.FOLDER && (screener || it != Mailbox.SCREENER) }
    return if (todayCards) everyday + Mailbox.entries.filter { it.assistantKinds != null } else everyday
}

/** Assistant views list cards, not conversations. */
val Mailbox.assistantKinds: Set<Kind>?
    get() = when (this) {
        Mailbox.PACKAGES -> setOf(Kind.PACKAGE)
        Mailbox.TRAVEL -> setOf(Kind.FLIGHT, Kind.HOTEL)
        Mailbox.RECEIPTS -> setOf(Kind.BILL, Kind.RECEIPT)
        else -> null
    }

enum class InboxFilter { ALL, PEOPLE, UPDATES }

data class InboxUiState(
    val loading: Boolean = true,
    val accounts: List<Account> = emptyList(),
    /** Null means the unified inbox. */
    val selectedAccount: AccountId? = null,
    val mailbox: Mailbox = Mailbox.INBOX,
    val threads: List<ThreadSummary> = emptyList(),
    val refreshing: Boolean = false,
    val demoAvailable: Boolean = false,
    val drafts: List<Draft> = emptyList(),
    val settings: MailSettings = MailSettings(),
    val undo: UndoableAction? = null,
    val screenerWaiting: Int = 0,
    /** Notifications are wanted (setting not Off) but Android isn't allowing them. */
    val notificationsBlocked: Boolean = false,
    val today: List<AssistantCard> = emptyList(),
    val cards: List<AssistantCard> = emptyList(),
    val filter: InboxFilter = InboxFilter.ALL,
    /** Your folders and labels, for the mailbox list and "Move to". */
    val folders: List<MailFolder> = emptyList(),
    /** The folder or label shown when [mailbox] is FOLDER. */
    val folder: MailFolder? = null,
) {
    val visibleThreads: List<ThreadSummary>
        get() = when (filter) {
            InboxFilter.ALL -> threads
            InboxFilter.PEOPLE -> threads.filterNot { it.isUpdate(ownAddresses) }
            InboxFilter.UPDATES -> threads.filter { it.isUpdate(ownAddresses) }
        }

    val scheduled: List<Draft> get() = drafts.filter { it.status == DraftStatus.SCHEDULED }

    val hasAccounts: Boolean get() = accounts.isNotEmpty()
    val reauthAccounts: List<Account> get() = accounts.filter { it.needsReauth }
    val reauthEmails: List<String> get() = reauthAccounts.map { it.email }
    val ownAddresses: Set<String> get() = accounts.map { it.email.lowercase() }.toSet()
    val unreadThreads: Int get() = threads.count { it.isUnread }
    val selected: Account? get() = accounts.firstOrNull { it.id == selectedAccount }

    /** Messages in the undo window or being sent right now. */
    val outgoing: List<Draft> get() = drafts.filter { it.status == DraftStatus.QUEUED || it.status == DraftStatus.SENDING }
    val failed: List<Draft> get() = drafts.filter { it.status == DraftStatus.FAILED }
    val savedDrafts: List<Draft> get() = drafts.filter { it.status == DraftStatus.DRAFT }

    /** Initial shown on the account button: the selected account's, or the first account's. */
    val accountInitial: String
        get() = ((selected ?: accounts.firstOrNull())?.email?.firstOrNull()?.uppercase()) ?: "+"
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class InboxViewModel @Inject constructor(
    accounts: AccountRepository,
    mail: MailRepository,
    private val scheduler: SyncScheduler,
    private val demo: Optional<DemoMailbox>,
    private val actions: MailActions,
    private val drafts: DraftRepository,
    settings: SettingsRepository,
    private val undoCenter: UndoCenter,
    private val rules: MailRules,
    private val notifier: Notifier,
    private val assistant: AssistantRepository,
    private val openedFrom: OpenedFromList,
    private val folders: FolderRepository,
) : ViewModel() {

    private val filter = MutableStateFlow(InboxFilter.ALL)

    private val canNotify = MutableStateFlow(notifier.canPost())

    private val selectedAccount = MutableStateFlow<AccountId?>(null)
    private val mailbox = MutableStateFlow(Mailbox.INBOX)
    private val folder = MutableStateFlow<MailFolder?>(null)
    private val fetching = MutableStateFlow(false)

    private val core = combine(
        accounts.accounts,
        combine(selectedAccount, mailbox, ::Pair),
        combine(
            selectedAccount, mailbox,
            settings.settings.map { it.screenerEnabled to it.groupConversations }.distinctUntilChanged(),
            folder,
        ) { a, b, s, f -> Quad(a, b, s, f) }
            .flatMapLatest { q ->
                val account = q.a
                val box = q.b
                val (screener, grouped) = q.c
                val chosen = q.d
                // Grouped: one row per conversation. Ungrouped: one row per message.
                val list: (AccountId?, String, MailRepository.Screen) -> Flow<List<ThreadSummary>> =
                    if (grouped) mail::observeInbox else mail::observeMessages
                when (box) {
                    Mailbox.SNOOZED -> mail.observeSnoozed(account)
                    Mailbox.PACKAGES, Mailbox.TRAVEL, Mailbox.RECEIPTS, Mailbox.DRAFTS -> flowOf(emptyList())
                    Mailbox.ARCHIVE -> mail.observeArchived(account)
                    Mailbox.FOLDER -> chosen?.let { list(null, it.labelId, MailRepository.Screen.ALL) } ?: flowOf(emptyList())
                    Mailbox.SCREENER -> list(account, SystemLabels.INBOX, MailRepository.Screen.WAITING)
                    Mailbox.INBOX -> list(
                        account, SystemLabels.INBOX,
                        if (screener) MailRepository.Screen.SCREENED_IN else MailRepository.Screen.ALL,
                    )
                    else -> list(account, box.label, MailRepository.Screen.ALL)
                }
            },
        combine(scheduler.isSyncing, fetching) { s, f -> s || f }.transformLatest { busy ->
            emit(busy)
            // A check that hangs (the connection dropped part-way) carries on quietly; the spinner doesn't turn forever.
            if (busy) {
                delay(SpinnerLimitMs)
                emit(false)
            }
        },
        combine(folders.observe(null), folder, ::Pair),
    ) { a, (selected, box), threads, syncing, (allFolders, chosen) ->
        // If the selected account was removed, fall back to the unified inbox.
        val effective = selected?.takeIf { id -> a.any { it.id == id } }
        InboxUiState(
            loading = false,
            accounts = a,
            selectedAccount = effective,
            mailbox = box,
            threads = threads,
            refreshing = syncing,
            demoAvailable = demo.isPresent,
            folders = allFolders,
            folder = chosen,
        )
    }

    private val waiting = settings.settings.map { it.screenerEnabled }.distinctUntilChanged().flatMapLatest { on ->
        if (on) mail.observeInbox(null, SystemLabels.INBOX, MailRepository.Screen.WAITING).map { it.size } else flowOf(0)
    }

    private val assistantState = combine(
        assistant.observeToday(),
        mailbox.flatMapLatest { box -> box.assistantKinds?.let { assistant.observe(it) } ?: flowOf(emptyList()) },
        filter,
        ::Triple,
    )

    val uiState: StateFlow<InboxUiState> =
        combine(core, drafts.drafts, settings.settings, undoCenter.current, combine(waiting, canNotify, assistantState, ::Triple)) { base, d, s, undo, (w, can, a) ->
            base.copy(
                drafts = d, settings = s, undo = undo, screenerWaiting = w,
                notificationsBlocked = base.accounts.any { s.notifyModeFor(it.id.value) != NotifyMode.OFF } && !can &&
                    !notifier.recentlyUpdated(),
                today = a.first, cards = a.second, filter = a.third,
            )
        }.onEach { state ->
            // "Open the next conversation" walks conversations; ungrouped rows just go back to the list.
            openedFrom.threads = state.visibleThreads.filter { it.onlyMessage == null }.map { it.threadId }
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxUiState(demoAvailable = demo.isPresent))

    /** Airplane mode, or no Wi-Fi and no mobile data: checking would only wait and fail. */
    fun offline(): Boolean = scheduler.offline()

    fun refresh() {
        scheduler.syncNow()
        fetchMailbox()
    }

    /** Archive, Spam and folders aren't kept in sync in the background, so fetch their recent mail now. */
    private fun fetchMailbox() {
        val box = mailbox.value
        if (!box.fetchOnOpen) return
        val label = if (box == Mailbox.FOLDER) folder.value?.labelId ?: return else box.label
        val account = if (box == Mailbox.FOLDER) folder.value?.accountId else selectedAccount.value
        viewModelScope.launch {
            fetching.value = true
            try {
                folders.syncMailbox(label, account)
            } finally {
                fetching.value = false
            }
        }
    }

    fun selectFolder(f: MailFolder) {
        folder.value = f
        mailbox.value = Mailbox.FOLDER
        fetchMailbox()
    }

    /** "Move to…" and Report spam / Not spam, for one or several conversations. */
    fun moveTo(rows: List<ThreadSummary>, target: String) {
        if (rows.isEmpty()) return
        viewModelScope.launch { actions.moveTo(rows.selection(), target) }
    }

    /** Rows that stand for one message act on that message; the rest act on their whole conversation. */
    private fun List<ThreadSummary>.selection() = MailSelection(
        threads = filter { it.onlyMessage == null }.map { it.threadId },
        messages = mapNotNull { it.onlyMessage },
    )

    fun setFilter(f: InboxFilter) {
        filter.value = f
    }

    fun hideCard(card: AssistantCard) {
        viewModelScope.launch { assistant.hide(card) }
    }

    fun cardNotCorrect(card: AssistantCard) {
        viewModelScope.launch { assistant.notCorrect(card) }
    }

    /** Call when returning to the screen (e.g. after the permission dialog or system settings). */
    fun recheckNotifications() {
        canNotify.value = notifier.canPost()
    }

    fun snooze(thread: ThreadSummary, atMillis: Long) {
        viewModelScope.launch { rules.snooze(thread.threadId, atMillis) }
    }

    fun unsnooze(thread: ThreadSummary) {
        viewModelScope.launch { rules.unsnooze(thread.threadId) }
    }

    fun allowSender(address: String) {
        viewModelScope.launch { rules.allow(address) }
    }

    fun blockSender(address: String) {
        viewModelScope.launch { rules.block(address) }
    }

    fun cancelScheduled(draftId: String, onCancelled: (String) -> Unit) {
        viewModelScope.launch { if (drafts.cancelSchedule(draftId)) onCancelled(draftId) }
    }

    fun selectAccount(id: AccountId?) {
        selectedAccount.value = id
    }

    fun selectMailbox(box: Mailbox) {
        mailbox.value = box
        if (box != Mailbox.FOLDER) folder.value = null
        fetchMailbox()
    }

    fun loadDemo() {
        val mailbox = demo.orElse(null) ?: return
        viewModelScope.launch {
            mailbox.load()
            selectedAccount.value = null
        }
    }

    fun onSwipe(thread: ThreadSummary, action: SwipeAction) {
        viewModelScope.launch {
            when (action) {
                SwipeAction.ARCHIVE -> actions.archive(listOf(thread).selection())
                SwipeAction.DELETE -> actions.trash(listOf(thread).selection())
                SwipeAction.READ_TOGGLE -> actions.setRead(listOf(thread).selection(), read = thread.isUnread)
                SwipeAction.SNOOZE, SwipeAction.NONE -> Unit // snooze needs a time; the screen asks first
            }
        }
    }

    fun onBulk(rows: List<ThreadSummary>, action: BulkAction) {
        if (rows.isEmpty()) return
        val selection = rows.selection()
        viewModelScope.launch {
            when (action) {
                BulkAction.ARCHIVE -> actions.archive(selection)
                BulkAction.DELETE -> actions.trash(selection)
                BulkAction.READ -> actions.setRead(selection, read = true)
                BulkAction.UNREAD -> actions.setRead(selection, read = false)
            }
        }
    }

    fun undo(action: UndoableAction) {
        undoCenter.dismiss(action.id)
        viewModelScope.launch { action.undo() }
    }

    fun dismissUndo(id: Long) = undoCenter.dismiss(id)

    /** @param onTooLate called if the message had already started sending. */
    fun undoSend(draftId: String, onUndone: (String) -> Unit, onTooLate: () -> Unit) {
        viewModelScope.launch { if (drafts.undoSend(draftId)) onUndone(draftId) else onTooLate() }
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

/** The longest the checking spinner shows for one check. */
private const val SpinnerLimitMs = 30_000L
