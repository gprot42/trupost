package io.github.gprot42.trupost.feature.inbox

import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import io.github.gprot42.trupost.core.assistant.Kind
import io.github.gprot42.trupost.core.data.AssistantCard
import io.github.gprot42.trupost.core.designsystem.component.ExplainSheet
import io.github.gprot42.trupost.core.designsystem.component.TodayItem
import io.github.gprot42.trupost.core.designsystem.component.TodayKind
import io.github.gprot42.trupost.core.designsystem.component.TodayStrip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.gprot42.trupost.core.data.currentTimePresets
import io.github.gprot42.trupost.core.designsystem.component.TimeChoiceSheet
import io.github.gprot42.trupost.core.designsystem.component.TimeOption
import io.github.gprot42.trupost.core.designsystem.component.UnreadGutter
import io.github.gprot42.trupost.core.designsystem.component.timeCancelLabel
import io.github.gprot42.trupost.core.designsystem.component.timeOkLabel
import io.github.gprot42.trupost.core.designsystem.component.timePickLabel
import io.github.gprot42.trupost.core.designsystem.component.timePresetLabel
import io.github.gprot42.trupost.core.designsystem.rememberLongDate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import io.github.gprot42.trupost.core.designsystem.component.CompassRefreshIndicator
import io.github.gprot42.trupost.core.designsystem.component.EasyPullThreshold
import io.github.gprot42.trupost.core.designsystem.component.CompassSpinner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gprot42.trupost.core.designsystem.component.BottomDock
import io.github.gprot42.trupost.core.designsystem.component.EmptyState
import io.github.gprot42.trupost.core.designsystem.component.InitialBadge
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.ListDivider
import io.github.gprot42.trupost.core.designsystem.component.ListRow
import io.github.gprot42.trupost.core.designsystem.component.MessageRow
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.component.SwipeRow
import io.github.gprot42.trupost.core.designsystem.component.SwipeSpec
import io.github.gprot42.trupost.core.designsystem.theme.Tint
import io.github.gprot42.trupost.core.data.SwipeAction
import io.github.gprot42.trupost.core.data.UndoKind
import io.github.gprot42.trupost.core.data.UndoableAction
import io.github.gprot42.trupost.core.model.DraftStatus
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.rememberShortDate
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.data.ListDensity
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.designsystem.component.PickerOption
import io.github.gprot42.trupost.core.designsystem.component.PickerDialog
import io.github.gprot42.trupost.core.model.MailFolder
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.model.ThreadSummary
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberUpdatedState

@Composable
fun InboxRoute(
    onAddAccount: () -> Unit,
    onOpenThread: (ThreadId) -> Unit,
    /** A row that is one message on its own ("group into conversations" off). */
    onOpenMessage: (ThreadId, MessageId) -> Unit = { thread, _ -> onOpenThread(thread) },
    onCompose: (AccountId?) -> Unit,
    onOpenDraft: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onSearch: () -> Unit,
    onOpenSubscriptions: () -> Unit,
    onOpenPeople: () -> Unit = {},
    onOpenAttachments: () -> Unit = {},
    onFixImapAccount: (AccountId) -> Unit = {},
    selectedThread: ThreadId? = null,
    viewModel: InboxViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Re-check after the permission dialog or a trip to system settings.
    LifecycleResumeEffect(Unit) {
        viewModel.recheckNotifications()
        onPauseOrDispose { }
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.recheckNotifications() }
    val enableNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }
    }
    InboxScreen(
        state = state,
        selectedThread = selectedThread,
        actions = InboxActions(
            onAddAccount = onAddAccount,
            onFixImapAccount = onFixImapAccount,
            onOpenThread = onOpenThread,
            onOpenMessage = onOpenMessage,
            onRefresh = viewModel::refresh,
            offline = viewModel::offline,
            onSelectAccount = viewModel::selectAccount,
            onSelectMailbox = viewModel::selectMailbox,
            onSelectFolder = viewModel::selectFolder,
            onMove = viewModel::moveTo,
            onSearch = onSearch,
            onLoadDemo = viewModel::loadDemo,
            onCompose = { onCompose(state.selectedAccount) },
            onOpenDraft = onOpenDraft,
            onOpenSettings = onOpenSettings,
            onSwipe = viewModel::onSwipe,
            onBulk = viewModel::onBulk,
            onUndo = viewModel::undo,
            onDismissUndo = viewModel::dismissUndo,
            onUndoSend = { id, tooLate -> viewModel.undoSend(id, onUndone = onOpenDraft, onTooLate = tooLate) },
            onSnooze = viewModel::snooze,
            onUnsnooze = viewModel::unsnooze,
            onAllow = viewModel::allowSender,
            onBlock = viewModel::blockSender,
            onCancelScheduled = { id -> viewModel.cancelScheduled(id, onOpenDraft) },
            onEnableNotifications = enableNotifications,
            onOpenSubscriptions = onOpenSubscriptions,
            onOpenPeople = onOpenPeople,
            onOpenAttachments = onOpenAttachments,
            onFilter = viewModel::setFilter,
            onHideCard = viewModel::hideCard,
            onCardNotCorrect = viewModel::cardNotCorrect,
        ),
    )
}

data class InboxActions(
    val onAddAccount: () -> Unit = {},
    val onFixImapAccount: (AccountId) -> Unit = {},
    val onOpenThread: (ThreadId) -> Unit = {},
    val onOpenMessage: (ThreadId, MessageId) -> Unit = { _, _ -> },
    val onRefresh: () -> Unit = {},
    /** True when there is no network at all, so a check isn't started. */
    val offline: () -> Boolean = { false },
    val onSelectAccount: (AccountId?) -> Unit = {},
    val onSelectMailbox: (Mailbox) -> Unit = {},
    val onSelectFolder: (MailFolder) -> Unit = {},
    val onMove: (List<ThreadSummary>, String) -> Unit = { _, _ -> },
    val onSearch: () -> Unit = {},
    val onLoadDemo: () -> Unit = {},
    val onCompose: () -> Unit = {},
    val onOpenDraft: (String) -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onSwipe: (ThreadSummary, SwipeAction) -> Unit = { _, _ -> },
    val onBulk: (List<ThreadSummary>, BulkAction) -> Unit = { _, _ -> },
    val onUndo: (UndoableAction) -> Unit = {},
    val onDismissUndo: (Long) -> Unit = {},
    /** Second argument is called if it's too late to undo. */
    val onUndoSend: (String, () -> Unit) -> Unit = { _, _ -> },
    val onSnooze: (ThreadSummary, Long) -> Unit = { _, _ -> },
    val onUnsnooze: (ThreadSummary) -> Unit = {},
    val onAllow: (String) -> Unit = {},
    val onBlock: (String) -> Unit = {},
    val onCancelScheduled: (String) -> Unit = {},
    val onEnableNotifications: () -> Unit = {},
    val onOpenSubscriptions: () -> Unit = {},
    val onOpenPeople: () -> Unit = {},
    val onOpenAttachments: () -> Unit = {},
    val onFilter: (InboxFilter) -> Unit = {},
    val onHideCard: (AssistantCard) -> Unit = {},
    val onCardNotCorrect: (AssistantCard) -> Unit = {},
)

/**
 * Drafts, Sent, a folder or the People and Updates tabs are views of the inbox screen, so Android's back gesture
 * would leave the app from them. Back goes to the inbox (or the All tab) first; only from there does it leave.
 */
@Composable
private fun BackToInbox(state: InboxUiState, actions: InboxActions, enabled: Boolean) {
    val away = state.mailbox != Mailbox.INBOX || state.filter != InboxFilter.ALL
    BackHandler(enabled = enabled && away) {
        if (state.mailbox != Mailbox.INBOX) actions.onSelectMailbox(Mailbox.INBOX) else actions.onFilter(InboxFilter.ALL)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(state: InboxUiState, actions: InboxActions, selectedThread: ThreadId? = null) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showAccounts by rememberSaveable { mutableStateOf(false) }
    var snoozing by remember { mutableStateOf<ThreadSummary?>(null) }
    var deleting by remember { mutableStateOf<ThreadSummary?>(null) }
    val selection = rememberInboxSelection(state, actions)
    BackToInbox(state, actions, enabled = !selection.active)
    var moving by remember { mutableStateOf(false) }
    var explaining by remember { mutableStateOf<AssistantCard?>(null) }
    val tooLate = stringResource(R.string.inbox_send_too_late)
    val undoLabel = stringResource(R.string.inbox_undo)
    val undoText = state.undo?.let { undoMessage(it) }

    // One snackbar per undoable action, whichever screen triggered it.
    LaunchedEffect(state.undo?.id) {
        val action = state.undo ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(undoText.orEmpty(), actionLabel = undoLabel, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) actions.onUndo(action) else actions.onDismissUndo(action.id)
    }
    val pullState = rememberPullToRefreshState()
    val refresh = rememberRefresh(state, actions, snackbar, pullState)
    val undoSend: (String) -> Unit = { id -> actions.onUndoSend(id) { scope.launch { snackbar.showSnackbar(tooLate) } } }

    Scaffold(
        containerColor = MailTheme.colors.paper,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { InboxBottomBar(state, selection, actions, onMoveTo = { moving = true }, onAccount = { showAccounts = true }) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> CompassSpinner(Modifier.align(Alignment.Center), size = 112.dp)
                !state.hasAccounts -> {
                    Welcome(actions, Modifier.align(Alignment.Center))
                    Box(Modifier.align(Alignment.TopEnd).padding(Space.xs)) { SettingsButton(actions.onOpenSettings) }
                }
                // PullToRefreshBox with a shorter pull: its own distance can't be changed.
                else -> Box(
                    Modifier.fillMaxSize().pullToRefresh(
                        isRefreshing = state.refreshing,
                        state = pullState,
                        threshold = EasyPullThreshold,
                        onRefresh = refresh,
                    ),
                ) {
                    InboxList(
                        state,
                        actions.copy(
                            onSwipe = routeSwipe(state.settings.confirmDelete, actions.onSwipe, onSnooze = { snoozing = it }, onAskDelete = { deleting = it }),
                        ),
                        undoSend,
                        onWhy = { explaining = it },
                        selectedThread = selectedThread,
                        selection = selection.ids,
                        onSelect = selection::toggle,
                    )
                    CompassRefreshIndicator(pullState, state.refreshing, Modifier.align(Alignment.Center))
                }
            }
        }
    }

    explaining?.let { card ->
        ExplainSheet(
            title = stringResource(R.string.inbox_why_title),
            reason = card.reason,
            detail = stringResource(if (card.fromStructuredData) R.string.inbox_why_structured else R.string.inbox_why_pattern),
            primaryLabel = stringResource(R.string.inbox_why_hide),
            onPrimary = { actions.onHideCard(card); explaining = null },
            secondaryLabel = stringResource(R.string.inbox_why_wrong),
            onSecondary = { actions.onCardNotCorrect(card); explaining = null },
            onDismiss = { explaining = null },
        )
    }

    BulkDeleteDialog(selection)
    if (moving) MoveSelectionDialog(state, selection, onDone = { moving = false })

    deleting?.let { thread ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.inbox_delete_confirm_title)) },
            text = { Text(thread.latest.subject.ifBlank { stringResource(R.string.inbox_no_subject) }) },
            confirmButton = {
                TextButton(onClick = { actions.onSwipe(thread, SwipeAction.DELETE); deleting = null }) {
                    Text(stringResource(R.string.inbox_action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.inbox_cancel)) } },
        )
    }

    snoozing?.let { thread ->
        TimeChoiceSheet(
            title = stringResource(R.string.inbox_snooze_until),
            options = currentTimePresets().map { (key, at) -> TimeOption(timePresetLabel(key), at) },
            customLabel = timePickLabel(),
            confirmLabel = timeOkLabel(),
            cancelLabel = timeCancelLabel(),
            onPick = { at ->
                actions.onSnooze(thread, at)
                snoozing = null
            },
            onDismiss = { snoozing = null },
        )
    }

    if (showAccounts) {
        ModalBottomSheet(onDismissRequest = { showAccounts = false }) {
            AccountSheet(
                state = state,
                onSelect = {
                    actions.onSelectAccount(it)
                    showAccounts = false
                },
                onSelectMailbox = {
                    actions.onSelectMailbox(it)
                    showAccounts = false
                },
                onSelectFolder = {
                    actions.onSelectFolder(it)
                    showAccounts = false
                },
                onAddAccount = {
                    showAccounts = false
                    actions.onAddAccount()
                },
                onLoadDemo = {
                    showAccounts = false
                    actions.onLoadDemo()
                },
                onOpenSettings = {
                    showAccounts = false
                    actions.onOpenSettings()
                },
                onOpenSubscriptions = {
                    showAccounts = false
                    actions.onOpenSubscriptions()
                },
                onOpenPeople = {
                    showAccounts = false
                    actions.onOpenPeople()
                },
                onOpenAttachments = {
                    showAccounts = false
                    actions.onOpenAttachments()
                },
            )
        }
    }
}

@Composable
private fun InboxList(
    state: InboxUiState,
    actions: InboxActions,
    onUndoSend: (String) -> Unit,
    onWhy: (AssistantCard) -> Unit,
    selectedThread: ThreadId? = null,
    /** Multi-select: while anything is selected, a tap selects instead of opening. */
    selection: Set<String> = emptySet(),
    onSelect: (ThreadSummary) -> Unit = {},
) {
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "title") {
            val unread = if (state.unreadThreads > 0) {
                pluralStringResource(R.plurals.inbox_unread, state.unreadThreads, state.unreadThreads)
            } else {
                stringResource(R.string.inbox_all_read)
            }
            val scope = if (state.selected == null && state.accounts.size > 1) {
                " · " + stringResource(R.string.inbox_all_accounts, state.accounts.size)
            } else {
                ""
            }
            val scopeName = state.selected?.email ?: if (state.accounts.size > 1) stringResource(R.string.inbox_title_all) else null
            val title = when (state.mailbox) {
                Mailbox.INBOX -> state.selected?.email ?: stringResource(R.string.inbox_title)
                Mailbox.FOLDER -> state.folder?.name.orEmpty()
                else -> stringResource(state.mailbox.titleRes())
            }
            LargeTitle(
                title = title,
                subtitle = if (state.mailbox == Mailbox.INBOX) unread + scope else scopeName.orEmpty(),
                trailing = { SettingsButton(actions.onOpenSettings) },
            )
        }
        if (state.mailbox == Mailbox.INBOX && state.today.isNotEmpty()) {
            item(key = "today") {
                TodayStrip(
                    items = state.today.map { it.toTodayItem() },
                    onClick = { item -> state.today.firstOrNull { it.id == item.key }?.let { actions.onOpenThread(it.threadId) } },
                    onLongClick = { item -> state.today.firstOrNull { it.id == item.key }?.let(onWhy) },
                    whyLabel = stringResource(R.string.inbox_why_title),
                    modifier = Modifier.padding(bottom = Space.s),
                )
            }
        }
        if (state.mailbox.assistantKinds != null) {
            if (state.cards.isEmpty()) {
                item(key = "cards-empty") {
                    EmptyState(state.mailbox.icon(), stringResource(state.mailbox.titleRes()), stringResource(R.string.inbox_assistant_empty))
                }
            }
            items(state.cards, key = { "card-${it.id}" }) { card ->
                AssistantRow(card, onOpen = { actions.onOpenThread(card.threadId) }, onWhy = { onWhy(card) })
                ListDivider()
            }
        }
        if (state.notificationsBlocked && state.mailbox == Mailbox.INBOX) {
            item(key = "notify") {
                Notice(
                    text = stringResource(R.string.inbox_notifications_off),
                    tone = NoticeTone.Info,
                    actionLabel = stringResource(R.string.inbox_turn_on),
                    onAction = actions.onEnableNotifications,
                )
            }
        }
        if (state.mailbox == Mailbox.INBOX && state.screenerWaiting > 0) {
            item(key = "screener-hint") {
                Notice(
                    text = pluralStringResource(R.plurals.inbox_screener_waiting, state.screenerWaiting, state.screenerWaiting),
                    tone = NoticeTone.Info,
                )
            }
        }
        if (state.mailbox == Mailbox.SCREENER) {
            item(key = "screener-intro") {
                Text(
                    stringResource(R.string.inbox_screener_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.s),
                )
            }
        }
        items(state.scheduled, key = { "sched-${it.id}" }) { draft ->
            Notice(
                text = stringResource(
                    R.string.inbox_scheduled,
                    draft.subject.ifBlank { stringResource(R.string.inbox_no_subject) },
                    rememberLongDate(java.time.Instant.ofEpochMilli(draft.sendAtMillis ?: 0)),
                ),
                tone = NoticeTone.Info,
                actionLabel = stringResource(R.string.inbox_edit),
                onAction = { actions.onCancelScheduled(draft.id) },
            )
        }
        items(state.reauthAccounts, key = { "reauth-${it.email}" }) { account ->
            Notice(
                text = stringResource(R.string.inbox_reauth, account.email),
                tone = NoticeTone.Warning,
                actionLabel = stringResource(R.string.inbox_sign_in),
                // IMAP and POP3: re-enter the password in the account's settings. OAuth: sign in again through the provider.
                onAction = { if (account.provider in PASSWORD_ACCOUNTS) actions.onFixImapAccount(account.id) else actions.onAddAccount() },
            )
        }
        items(state.outgoing, key = { "out-${it.id}" }) { draft ->
            Notice(
                text = stringResource(R.string.inbox_sending, draft.subject.ifBlank { stringResource(R.string.inbox_no_subject) }),
                tone = NoticeTone.Info,
                actionLabel = if (draft.status == DraftStatus.QUEUED) stringResource(R.string.inbox_undo) else null,
                onAction = { onUndoSend(draft.id) },
            )
        }
        items(state.failed, key = { "failed-${it.id}" }) { draft ->
            Notice(
                text = stringResource(R.string.inbox_send_failed, draft.subject.ifBlank { stringResource(R.string.inbox_no_subject) }),
                tone = NoticeTone.Warning,
                actionLabel = stringResource(R.string.inbox_open),
                onAction = { actions.onOpenDraft(draft.id) },
            )
        }
        // The inbox just links to drafts; the Drafts mailbox lists them.
        if (state.mailbox == Mailbox.INBOX && state.savedDrafts.isNotEmpty()) {
            item(key = "drafts-link") {
                ListRow(
                    title = pluralStringResource(R.plurals.inbox_drafts_count, state.savedDrafts.size, state.savedDrafts.size),
                    leading = { Icon(MailIcons.Draft, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = { actions.onSelectMailbox(Mailbox.DRAFTS) },
                )
                ListDivider()
            }
        }
        if (state.mailbox == Mailbox.DRAFTS && state.savedDrafts.isEmpty()) {
            item(key = "drafts-empty") {
                EmptyState(MailIcons.Draft, stringResource(R.string.inbox_box_drafts), stringResource(R.string.inbox_drafts_empty))
            }
        }
        if (state.mailbox == Mailbox.DRAFTS && state.savedDrafts.isNotEmpty()) {
            item(key = "drafts-label") {
                Text(
                    stringResource(R.string.inbox_drafts),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = Space.gutter, top = Space.s, bottom = Space.xs),
                )
            }
            items(state.savedDrafts, key = { "draft-${it.id}" }) { draft ->
                ListRow(
                    title = draft.subject.ifBlank { stringResource(R.string.inbox_no_subject) },
                    subtitle = draft.to.ifBlank { stringResource(R.string.inbox_no_recipients) },
                    leading = { Icon(MailIcons.Compose, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = { actions.onOpenDraft(draft.id) },
                )
            }
            item(key = "drafts-divider") { ListDivider() }
        }
        if (state.mailbox == Mailbox.INBOX && state.threads.isNotEmpty()) {
            item(key = "filters") {
                // Scrolls sideways when large text makes the tabs wider than the screen, rather than breaking words.
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.gutter),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                ) {
                    InboxFilter.entries.forEach { f ->
                        FilterChip(
                            selected = state.filter == f,
                            onClick = { actions.onFilter(f) },
                            label = { Text(stringResource(f.labelRes()), maxLines = 1, softWrap = false) },
                        )
                    }
                }
            }
        }
        if (state.visibleThreads.isEmpty() && state.mailbox.assistantKinds == null && state.mailbox != Mailbox.DRAFTS) {
            item(key = "empty") {
                val inbox = state.mailbox == Mailbox.INBOX
                EmptyState(
                    icon = if (inbox) MailIcons.Check else state.mailbox.icon(),
                    title = stringResource(
                        when {
                            state.refreshing -> R.string.inbox_syncing
                            inbox -> R.string.inbox_zero_title
                            else -> R.string.inbox_box_empty
                        },
                    ),
                    body = if (inbox) stringResource(R.string.inbox_zero_body) else "",
                )
            }
        }
        val compact = state.settings.density == ListDensity.COMPACT
        // Every conversation row has the same shape, so a row scrolled off is reused for the next one coming in.
        items(state.visibleThreads, key = { it.rowId }, contentType = { "thread" }) { thread ->
            // Swipe actions are inbox gestures; other mailboxes keep their rows still.
            val swipes = state.mailbox == Mailbox.INBOX && selection.isEmpty()
            SwipeRow(
                startToEnd = if (swipes) swipeSpec(state.settings.swipeRight, thread, state.settings.confirmDelete) { actions.onSwipe(thread, it) } else null,
                endToStart = if (swipes) swipeSpec(state.settings.swipeLeft, thread, state.settings.confirmDelete) { actions.onSwipe(thread, it) } else null,
                modifier = Modifier.animateItem(),
            ) {
                // In two-pane mode, the open conversation stays highlighted in the list.
                val selected = thread.threadId == selectedThread
                Column(Modifier.background(if (selected) MaterialTheme.colorScheme.primaryContainer else MailTheme.colors.paper)) {
                    ThreadItem(
                        thread,
                        state.ownAddresses,
                        onClick = { if (selection.isEmpty()) actions.open(thread) else onSelect(thread) },
                        onLongClick = { onSelect(thread) },
                        selected = thread.rowId in selection,
                        compact = compact,
                        picture = state.settings.senderPictures,
                    )
                    if (state.mailbox == Mailbox.SCREENER) ScreenerButtons(thread, actions)
                    if (state.mailbox == Mailbox.SNOOZED) {
                        TextButton(onClick = { actions.onUnsnooze(thread) }, modifier = Modifier.padding(start = UnreadGutter)) {
                            Text(stringResource(R.string.inbox_unsnooze))
                        }
                    }
                }
            }
            ListDivider()
        }
        item(key = "bottom-space") { Box(Modifier.size(Space.l)) }
    }
}

/** A conversation opens whole; a row that is a single message opens just that message. */
private fun InboxActions.open(row: ThreadSummary) = row.onlyMessage?.let { onOpenMessage(row.threadId, it) } ?: onOpenThread(row.threadId)

/** Snooze needs a time, and delete may need a yes, before the swipe does anything. */
private fun routeSwipe(
    confirmDelete: Boolean,
    perform: (ThreadSummary, SwipeAction) -> Unit,
    onSnooze: (ThreadSummary) -> Unit,
    onAskDelete: (ThreadSummary) -> Unit,
): (ThreadSummary, SwipeAction) -> Unit = { thread, action ->
    when {
        action == SwipeAction.SNOOZE -> onSnooze(thread)
        action == SwipeAction.DELETE && confirmDelete -> onAskDelete(thread)
        else -> perform(thread, action)
    }
}

@Composable
private fun swipeSpec(action: SwipeAction, thread: ThreadSummary, confirmDelete: Boolean, onSwipe: (SwipeAction) -> Unit): SwipeSpec? {
    val colors = MailTheme.colors
    return when (action) {
        SwipeAction.ARCHIVE -> SwipeSpec(
            stringResource(R.string.inbox_action_archive), MailIcons.Archive,
            Tint(MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer),
            dismisses = true,
        ) { onSwipe(action) }
        SwipeAction.DELETE -> SwipeSpec(
            stringResource(R.string.inbox_action_delete), MailIcons.Trash,
            Tint(MaterialTheme.colorScheme.onErrorContainer, MaterialTheme.colorScheme.errorContainer),
            // When asking first, the row springs back and stays until you confirm.
            dismisses = !confirmDelete,
        ) { onSwipe(action) }
        SwipeAction.READ_TOGGLE -> SwipeSpec(
            stringResource(if (thread.isUnread) R.string.inbox_action_read else R.string.inbox_action_unread),
            if (thread.isUnread) MailIcons.EnvelopeOpen else MailIcons.Envelope,
            colors.travel,
            dismisses = false,
        ) { onSwipe(action) }
        SwipeAction.SNOOZE -> SwipeSpec(
            stringResource(R.string.inbox_action_snooze), MailIcons.Clock, colors.packages,
            dismisses = false,
        ) { onSwipe(action) }
        SwipeAction.NONE -> null
    }
}

@Composable
private fun ScreenerButtons(thread: ThreadSummary, actions: InboxActions) {
    val sender = thread.firstSender.address
    Row(Modifier.padding(start = UnreadGutter, bottom = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Button(onClick = { actions.onAllow(sender) }) { Text(stringResource(R.string.inbox_screener_allow)) }
        OutlinedButton(onClick = { actions.onBlock(sender) }) { Text(stringResource(R.string.inbox_screener_block)) }
    }
}

@Composable
private fun AssistantRow(card: AssistantCard, onOpen: () -> Unit, onWhy: () -> Unit) {
    val tint = card.kind.tint()
    ListRow(
        title = card.title,
        subtitle = listOfNotNull(card.detail.ifBlank { null }, card.reference?.takeIf { it !in card.detail }).joinToString(" · "),
        leading = {
            Box(Modifier.size(40.dp).background(tint.container, CircleShape), contentAlignment = Alignment.Center) {
                Icon(card.kind.icon(), null, tint = tint.content, modifier = Modifier.size(20.dp))
            }
        },
        trailing = { TextButton(onClick = onWhy) { Text(stringResource(R.string.inbox_why_short)) } },
        onClick = onOpen,
    )
}

@Composable
private fun Kind.tint(): Tint = when (this) {
    Kind.PACKAGE -> MailTheme.colors.packages
    Kind.FLIGHT, Kind.HOTEL -> MailTheme.colors.travel
    Kind.BILL, Kind.RECEIPT -> MailTheme.colors.bills
}

private fun Kind.icon() = when (this) {
    Kind.PACKAGE -> MailIcons.Package
    Kind.FLIGHT, Kind.HOTEL -> MailIcons.Plane
    Kind.BILL, Kind.RECEIPT -> MailIcons.Receipt
}

private fun AssistantCard.toTodayItem() = TodayItem(
    kind = when (kind) {
        Kind.PACKAGE -> TodayKind.Package
        Kind.FLIGHT, Kind.HOTEL -> TodayKind.Travel
        Kind.BILL, Kind.RECEIPT -> TodayKind.Bill
    },
    title = title,
    detail = detail,
    key = id,
)

private fun InboxFilter.labelRes() = when (this) {
    InboxFilter.ALL -> R.string.inbox_filter_all
    InboxFilter.PEOPLE -> R.string.inbox_filter_people
    InboxFilter.UPDATES -> R.string.inbox_filter_updates
}

private fun Mailbox.titleRes() = when (this) {
    Mailbox.INBOX -> R.string.inbox_title
    Mailbox.PACKAGES -> R.string.inbox_box_packages
    Mailbox.TRAVEL -> R.string.inbox_box_travel
    Mailbox.RECEIPTS -> R.string.inbox_box_receipts
    Mailbox.SCREENER -> R.string.inbox_box_screener
    Mailbox.SNOOZED -> R.string.inbox_box_snoozed
    Mailbox.STARRED -> R.string.inbox_box_starred
    Mailbox.SENT -> R.string.inbox_box_sent
    Mailbox.TRASH -> R.string.inbox_box_trash
    Mailbox.DRAFTS -> R.string.inbox_box_drafts
    Mailbox.ARCHIVE -> R.string.inbox_box_archive
    Mailbox.SPAM -> R.string.inbox_box_spam
    Mailbox.FOLDER -> R.string.inbox_box_folders
}

private fun Mailbox.icon() = when (this) {
    Mailbox.INBOX -> MailIcons.Inbox
    Mailbox.PACKAGES -> MailIcons.Package
    Mailbox.TRAVEL -> MailIcons.Plane
    Mailbox.RECEIPTS -> MailIcons.Receipt
    Mailbox.SCREENER -> MailIcons.Screener
    Mailbox.SNOOZED -> MailIcons.Clock
    Mailbox.STARRED -> MailIcons.StarOutline
    Mailbox.SENT -> MailIcons.Send
    Mailbox.TRASH -> MailIcons.Trash
    Mailbox.DRAFTS -> MailIcons.Draft
    Mailbox.ARCHIVE -> MailIcons.Archive
    Mailbox.SPAM -> MailIcons.Spam
    Mailbox.FOLDER -> MailIcons.Folder
}

@Composable
private fun undoMessage(action: UndoableAction): String = when (action.kind) {
    UndoKind.ARCHIVED -> pluralStringResource(R.plurals.inbox_archived, action.threadCount, action.threadCount)
    UndoKind.DELETED -> pluralStringResource(R.plurals.inbox_deleted, action.threadCount, action.threadCount)
    UndoKind.SNOOZED -> stringResource(R.string.inbox_undo_snoozed)
    UndoKind.MUTED -> stringResource(R.string.inbox_undo_muted)
    UndoKind.BLOCKED -> stringResource(R.string.inbox_undo_blocked)
    UndoKind.MOVED -> pluralStringResource(R.plurals.inbox_moved, action.threadCount, action.threadCount)
    UndoKind.SPAM -> pluralStringResource(R.plurals.inbox_reported_spam, action.threadCount, action.threadCount)
    UndoKind.NOT_SPAM -> pluralStringResource(R.plurals.inbox_not_spam, action.threadCount, action.threadCount)
}

@Composable
private fun ThreadItem(
    thread: ThreadSummary,
    ownAddresses: Set<String>,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
    compact: Boolean = false,
    picture: Boolean = false,
) {
    val msg = thread.latest
    MessageRow(
        sender = thread.senderLabel(ownAddresses, stringResource(R.string.inbox_me))
            .ifEmpty { stringResource(R.string.inbox_unknown_sender) },
        subject = msg.subject.ifEmpty { stringResource(R.string.inbox_no_subject) },
        snippet = msg.snippet,
        date = rememberShortDate(msg.receivedAt),
        unread = thread.isUnread,
        messageCount = thread.messageCount,
        starred = msg.isStarred,
        hasAttachments = msg.hasAttachments,
        unreadLabel = stringResource(R.string.inbox_unread_state),
        starredLabel = stringResource(R.string.inbox_starred),
        attachmentLabel = stringResource(R.string.inbox_has_attachments),
        onClick = onClick,
        onLongClick = onLongClick,
        selectLabel = stringResource(R.string.inbox_select),
        selected = selected,
        compact = compact,
        picture = picture,
    )
}

@Composable
private fun Welcome(actions: InboxActions, modifier: Modifier = Modifier) {
    EmptyState(
        icon = MailIcons.ShieldCheck,
        title = stringResource(R.string.inbox_welcome_title),
        body = stringResource(R.string.inbox_welcome_body),
        modifier = modifier,
        action = {
            // First run offers real accounts only. Debug builds keep the sample mailbox in the account switcher.
            Button(onClick = actions.onAddAccount) { Text(stringResource(R.string.inbox_add_account)) }
        },
    )
}

/** The search/compose/account dock, or the selection actions while conversations are selected. */
@Composable
private fun InboxBottomBar(state: InboxUiState, selection: InboxSelection, actions: InboxActions, onMoveTo: () -> Unit, onAccount: () -> Unit) {
    if (selection.active) {
        SelectionDock(selection, onMoveTo = onMoveTo, modifier = Modifier.navigationBarsPadding())
    } else if (state.hasAccounts) {
        BottomDock(
            searchLabel = stringResource(R.string.inbox_search),
            composeLabel = stringResource(R.string.inbox_compose),
            accountLabel = stringResource(R.string.inbox_switch_account),
            accountInitial = state.accountInitial,
            accountNeedsAttention = state.reauthEmails.isNotEmpty(),
            onSearch = actions.onSearch,
            onCompose = actions.onCompose,
            onAccount = onAccount,
            modifier = Modifier.navigationBarsPadding(),
        )
    }
}

@Composable
private fun MoveSelectionDialog(state: InboxUiState, selection: InboxSelection, onDone: () -> Unit) {
    PickerDialog(
        title = stringResource(R.string.inbox_move_title),
        options = moveOptions(state, selection.threads.map { it.latest.accountId }.toSet()),
        cancelLabel = stringResource(R.string.inbox_cancel),
        onPick = { selection.move(it.key); onDone() },
        onDismiss = onDone,
    )
}

/**
 * Where conversations can go: Inbox, Archive and Spam (whichever they're not already in), then your folders and
 * labels when they all belong to one account (folders don't span accounts).
 */
@Composable
private fun moveOptions(state: InboxUiState, accounts: Set<AccountId>): List<PickerOption> {
    val here = if (state.mailbox == Mailbox.FOLDER) state.folder?.labelId else state.mailbox.label
    val system = listOf(
        PickerOption(SystemLabels.INBOX, stringResource(R.string.inbox_title), MailIcons.Inbox),
        PickerOption(SystemLabels.ARCHIVE, stringResource(R.string.inbox_box_archive), MailIcons.Archive),
        PickerOption(SystemLabels.SPAM, stringResource(R.string.inbox_box_spam), MailIcons.Spam),
    ).filter { it.key != here }
    val own = accounts.singleOrNull()?.let { only -> state.folders.filter { it.accountId == only && it.labelId != here } }.orEmpty()
    return system + own.map { PickerOption(it.labelId, it.name, if (it.isLabel) MailIcons.Label else MailIcons.Folder) }
}

/** Your folders and labels: the selected account's, or every account's (named) in the combined view. */
@Composable
private fun FolderSection(state: InboxUiState, check: @Composable () -> Unit, onSelectFolder: (MailFolder) -> Unit) {
    val shown = state.folders.filter { f -> state.selectedAccount == null || f.accountId == state.selectedAccount }
    if (shown.isEmpty()) return
    Text(
        stringResource(R.string.inbox_box_folders),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = Space.s),
    )
    val named = state.selectedAccount == null && state.accounts.size > 1
    shown.forEach { f ->
        ListRow(
            title = f.name,
            subtitle = if (named) state.accounts.firstOrNull { it.id == f.accountId }?.email else null,
            leading = {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(if (f.isLabel) MailIcons.Label else MailIcons.Folder, null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            trailing = if (state.mailbox == Mailbox.FOLDER && state.folder == f) check else null,
            onClick = { onSelectFolder(f) },
        )
    }
}

@Composable
private fun AccountSheet(
    state: InboxUiState,
    onSelect: (AccountId?) -> Unit,
    onSelectMailbox: (Mailbox) -> Unit,
    onSelectFolder: (MailFolder) -> Unit,
    onAddAccount: () -> Unit,
    onLoadDemo: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSubscriptions: () -> Unit,
    onOpenPeople: () -> Unit = {},
    onOpenAttachments: () -> Unit = {},
) {
    val check: @Composable () -> Unit = {
        Icon(MailIcons.Check, stringResource(R.string.inbox_selected), tint = MaterialTheme.colorScheme.primary)
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Space.xl)) {
        Text(
            stringResource(R.string.inbox_mailboxes),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.s),
        )
        listedMailboxes(state.settings.screenerEnabled, state.settings.todayCards).forEach { box ->
            ListRow(
                title = stringResource(box.titleRes()),
                leading = {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(box.icon(), null, tint = MaterialTheme.colorScheme.primary)
                    }
                },
                subtitle = if (box == Mailbox.SCREENER && state.screenerWaiting > 0) {
                    pluralStringResource(R.plurals.inbox_screener_waiting, state.screenerWaiting, state.screenerWaiting)
                } else {
                    null
                },
                trailing = if (state.mailbox == box) check else null,
                onClick = { onSelectMailbox(box) },
            )
        }
        FolderSection(state, check, onSelectFolder)
        Text(
            stringResource(R.string.inbox_accounts),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = Space.s),
        )
        ListRow(
            title = stringResource(R.string.inbox_title_all),
            leading = {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(MailIcons.Inbox, null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            trailing = if (state.selectedAccount == null) check else null,
            onClick = { onSelect(null) },
        )
        state.accounts.forEach { account ->
            ListRow(
                title = account.email,
                subtitle = if (account.needsReauth) stringResource(R.string.inbox_needs_sign_in) else null,
                leading = { InitialBadge(account.email.first().uppercase()) },
                trailing = if (state.selectedAccount == account.id) check else null,
                onClick = { onSelect(account.id) },
            )
        }
        ListRow(
            title = stringResource(R.string.inbox_add_account),
            leading = {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(MailIcons.Plus, null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            onClick = onAddAccount,
        )
        ListRow(
            title = stringResource(R.string.inbox_subscriptions),
            leading = {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(MailIcons.Envelope, null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            onClick = onOpenSubscriptions,
        )
        ListRow(
            title = stringResource(R.string.inbox_people),
            leading = {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(MailIcons.Person, null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            onClick = onOpenPeople,
        )
        ListRow(
            title = stringResource(R.string.inbox_attachments),
            leading = {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(MailIcons.Paperclip, null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            onClick = onOpenAttachments,
        )
        ListRow(
            title = stringResource(R.string.inbox_settings),
            leading = {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(MailIcons.Settings, null, tint = MaterialTheme.colorScheme.primary)
                }
            },
            onClick = onOpenSettings,
        )
        if (state.demoAvailable) {
            ListRow(
                title = stringResource(R.string.inbox_try_demo),
                subtitle = stringResource(R.string.inbox_demo_subtitle),
                onClick = onLoadDemo,
            )
        }
    }
}

@Preview
@Composable
private fun WelcomePreview() {
    MailTheme { InboxScreen(InboxUiState(loading = false, demoAvailable = true), InboxActions()) }
}

/** Accounts that sign in with a password the user typed, which they fix in the server settings. */
private val PASSWORD_ACCOUNTS = setOf(Provider.IMAP, Provider.POP3)

/**
 * What pulling down does: checks for mail, or, with no network at all, says so and offers to try again instead of
 * leaving the compass turning. The compass is also put away if a check never gets going.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun rememberRefresh(
    state: InboxUiState,
    actions: InboxActions,
    snackbar: SnackbarHostState,
    pullState: androidx.compose.material3.pulltorefresh.PullToRefreshState,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val offlineText = stringResource(R.string.inbox_offline)
    val retry = stringResource(R.string.inbox_retry)
    val refreshing by rememberUpdatedState(state.refreshing)
    val current by rememberUpdatedState(actions)
    return remember(snackbar, pullState) {
        lateinit var refresh: () -> Unit
        refresh = {
            scope.launch {
                if (current.offline()) {
                    pullState.animateToHidden()
                    val answer = snackbar.showSnackbar(offlineText, actionLabel = retry, duration = SnackbarDuration.Long)
                    if (answer == SnackbarResult.ActionPerformed) refresh()
                } else {
                    current.onRefresh()
                    delay(SettleMs)
                    if (!refreshing) pullState.animateToHidden()
                }
            }
        }
        refresh
    }
}

/** How long a check gets to show it has started before the pulled-down compass is put away. */
private const val SettleMs = 1_500L
