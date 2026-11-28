package io.github.gprot42.trupost.feature.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.SearchFilters

/**
 * The filters under the search box: who it is from, attachments, unread, starred, how far back, and which
 * account when there is more than one. A chip is filled while its filter is on; tapping it again turns it off.
 */
@Composable
internal fun SearchFilterRow(
    state: SearchUiState,
    onFilters: (SearchFilters.() -> SearchFilters) -> Unit,
    onPeriod: (SearchPeriod) -> Unit,
) {
    val filters = state.filters
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        SenderChip(filters.from) { onFilters { copy(from = it) } }
        Toggle(stringResource(R.string.search_filter_attachments), filters.hasAttachments) {
            onFilters { copy(hasAttachments = !hasAttachments) }
        }
        Toggle(stringResource(R.string.search_filter_unread), filters.unread) { onFilters { copy(unread = !unread) } }
        Toggle(stringResource(R.string.search_filter_starred), filters.starred) { onFilters { copy(starred = !starred) } }
        PeriodChip(state.period, onPeriod)
        if (state.accounts.size > 1) {
            AccountChip(state, filters.account) { onFilters { copy(account = it) } }
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = on,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (on) ({ Icon(MailIcons.Check, null, Modifier.size(16.dp)) }) else null,
    )
}

/** "From…" opens a box to type part of a name or address; once set, tapping the chip clears it. */
@Composable
private fun SenderChip(sender: String, onSender: (String) -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val label = if (sender.isBlank()) stringResource(R.string.search_filter_from) else stringResource(R.string.search_filter_from_set, sender)
    Toggle(label, sender.isNotBlank()) { if (sender.isBlank()) asking = true else onSender("") }
    if (asking) {
        var text by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.search_filter_from_title)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_filter_from_hint)) },
                )
            },
            confirmButton = {
                TextButton(onClick = { asking = false; onSender(text.trim()) }, enabled = text.isNotBlank()) {
                    Text(stringResource(R.string.search_filter_apply))
                }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.search_filter_cancel)) } },
        )
    }
}

@Composable
private fun PeriodChip(period: SearchPeriod, onPeriod: (SearchPeriod) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Toggle(stringResource(period.labelRes()), period != SearchPeriod.ANY) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SearchPeriod.entries.forEach { choice ->
                DropdownMenuItem(text = { Text(stringResource(choice.labelRes())) }, onClick = { open = false; onPeriod(choice) })
            }
        }
    }
}

@Composable
private fun AccountChip(state: SearchUiState, chosen: AccountId?, onAccount: (AccountId?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val all = stringResource(R.string.search_filter_all_accounts)
    Box {
        Toggle(state.accounts.firstOrNull { it.id == chosen }?.email ?: all, chosen != null) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(all) }, onClick = { open = false; onAccount(null) })
            state.accounts.forEach { account ->
                DropdownMenuItem(text = { Text(account.email) }, onClick = { open = false; onAccount(account.id) })
            }
        }
    }
}

private fun SearchPeriod.labelRes() = when (this) {
    SearchPeriod.ANY -> R.string.search_period_any
    SearchPeriod.WEEK -> R.string.search_period_week
    SearchPeriod.MONTH -> R.string.search_period_month
    SearchPeriod.YEAR -> R.string.search_period_year
}
