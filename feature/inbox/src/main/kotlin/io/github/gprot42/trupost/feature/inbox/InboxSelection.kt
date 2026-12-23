package io.github.gprot42.trupost.feature.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.ThreadSummary

/** What can be done to several conversations at once. */
enum class BulkAction { ARCHIVE, DELETE, READ, UNREAD }

/**
 * Multi-select in the inbox. Long-press starts it; while anything is selected, a tap selects instead of opening.
 * Selected IDs survive rotation; ones that leave the list (archived elsewhere, new filter) drop out.
 */
@Stable
class InboxSelection internal constructor(
    private val saved: MutableState<List<String>>,
    private val state: InboxUiState,
    private val onBulk: (List<ThreadSummary>, BulkAction) -> Unit,
    private val confirmDelete: MutableState<Boolean>,
    private val onMove: (List<ThreadSummary>, String) -> Unit,
) {
    private val visibleIds: Set<String> get() = state.visibleThreads.map { it.rowId }.toSet()

    val ids: Set<String> get() = saved.value.filter { it in visibleIds }.toSet()
    val active: Boolean get() = ids.isNotEmpty()
    val count: Int get() = ids.size
    val canSelectAll: Boolean get() = count < visibleIds.size

    /** Everything selected is already read, so the action offered is Mark unread. */
    val allRead: Boolean get() = state.visibleThreads.filter { it.rowId in ids }.none { it.isUnread }
    val askingToDelete: Boolean get() = confirmDelete.value

    /** The selected conversations, for "Move to…" (which needs to know their accounts). */
    val threads get() = state.visibleThreads.filter { it.rowId in ids }

    /** In Spam the button offered is Not spam, which puts the mail back in the inbox. */
    val inSpam: Boolean get() = state.mailbox == Mailbox.SPAM

    /** Sent mail, drafts and Trash have nothing to report. */
    val canReportSpam: Boolean get() = state.mailbox !in setOf(Mailbox.SENT, Mailbox.DRAFTS, Mailbox.TRASH)

    fun reportSpam() = move(if (inSpam) SystemLabels.INBOX else SystemLabels.SPAM)

    fun move(target: String) {
        onMove(threads, target)
        clear()
    }

    fun toggle(row: ThreadSummary) {
        saved.value = if (row.rowId in ids) (ids - row.rowId).toList() else (ids + row.rowId).toList()
    }

    fun selectAll() {
        saved.value = visibleIds.toList()
    }

    fun clear() {
        saved.value = emptyList()
        confirmDelete.value = false
    }

    fun perform(action: BulkAction) {
        if (action == BulkAction.DELETE && state.settings.confirmDelete && !confirmDelete.value) {
            confirmDelete.value = true
            return
        }
        onBulk(threads, action)
        clear()
    }

    fun cancelDelete() {
        confirmDelete.value = false
    }
}

@Composable
internal fun rememberInboxSelection(state: InboxUiState, actions: InboxActions): InboxSelection {
    val saved = rememberSaveable { mutableStateOf(listOf<String>()) }
    val confirm = remember { mutableStateOf(false) }
    val selection = InboxSelection(saved, state, actions.onBulk, confirm, actions.onMove)
    // A different mailbox or account is a different list: start again.
    // Remembered with the selection, so turning the phone (which runs this again) keeps it.
    val list = "${state.mailbox.name}|${state.selectedAccount?.value}"
    var selectedIn by rememberSaveable { mutableStateOf(list) }
    LaunchedEffect(list) {
        if (selectedIn != list) saved.value = emptyList()
        selectedIn = list
    }
    BackHandler(enabled = selection.active) { selection.clear() }
    return selection
}

/** Replaces the bottom dock while conversations are selected, so the actions stay under your thumb. */
@Composable
internal fun SelectionDock(selection: InboxSelection, onMoveTo: () -> Unit, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = Space.xs, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = selection::clear) { Icon(MailIcons.Close, stringResource(R.string.inbox_select_clear)) }
            Text(
                pluralStringResource(R.plurals.inbox_selected, selection.count, selection.count),
                style = MaterialTheme.typography.titleSmall,
                // Announced as the count changes.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (selection.canSelectAll) {
                TextButton(onClick = selection::selectAll) { Text(stringResource(R.string.inbox_select_all)) }
            } else {
                Spacer(Modifier.width(Space.s))
            }
            Spacer(Modifier.weight(1f))
            val allRead = selection.allRead
            IconButton(onClick = { selection.perform(if (allRead) BulkAction.UNREAD else BulkAction.READ) }) {
                Icon(
                    if (allRead) MailIcons.Envelope else MailIcons.EnvelopeOpen,
                    stringResource(if (allRead) R.string.inbox_action_unread else R.string.inbox_action_read),
                )
            }
            IconButton(onClick = onMoveTo) { Icon(MailIcons.Folder, stringResource(R.string.inbox_move_to)) }
            if (selection.canReportSpam) {
                IconButton(onClick = selection::reportSpam) {
                    Icon(
                        if (selection.inSpam) MailIcons.Inbox else MailIcons.Spam,
                        stringResource(if (selection.inSpam) R.string.inbox_not_spam_action else R.string.inbox_spam_action),
                    )
                }
            }
            IconButton(onClick = { selection.perform(BulkAction.DELETE) }) { Icon(MailIcons.Trash, stringResource(R.string.inbox_action_delete)) }
            IconButton(onClick = { selection.perform(BulkAction.ARCHIVE) }) { Icon(MailIcons.Archive, stringResource(R.string.inbox_action_archive)) }
        }
    }
}

/** "Ask before deleting" for several conversations at once. */
@Composable
internal fun BulkDeleteDialog(selection: InboxSelection) {
    if (!selection.askingToDelete) return
    AlertDialog(
        onDismissRequest = selection::cancelDelete,
        title = { Text(pluralStringResource(R.plurals.inbox_delete_many_title, selection.count, selection.count)) },
        confirmButton = {
            TextButton(onClick = { selection.perform(BulkAction.DELETE) }) {
                Text(stringResource(R.string.inbox_action_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = selection::cancelDelete) { Text(stringResource(R.string.inbox_cancel)) } },
    )
}
