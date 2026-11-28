package io.github.gprot42.trupost.feature.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.FolderRepository
import io.github.gprot42.trupost.core.data.AccountRepository
import io.github.gprot42.trupost.core.data.SortAction
import io.github.gprot42.trupost.core.data.SortRule
import io.github.gprot42.trupost.core.data.SortRules
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.MailFolder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SortRulesUiState(val rules: List<SortRule> = emptyList(), val accounts: List<Account> = emptyList())

@HiltViewModel
class SortRulesViewModel @Inject constructor(
    private val sortRules: SortRules,
    accountRepository: AccountRepository,
    private val folders: FolderRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val state = combine(sortRules.rules, accountRepository.accounts) { r, a -> SortRulesUiState(r, a) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SortRulesUiState())

    /** A rule to start from, when the screen was opened from a message ("Sort mail like this"). */
    val prefill: SortRule? = savedStateHandle.get<String>(ARG_FROM)?.takeIf { it.isNotBlank() }?.let { from ->
        SortRule(accountId = savedStateHandle.get<String>(ARG_ACCOUNT)?.takeIf { it.isNotBlank() }?.let(::AccountId), fromContains = from)
    }

    fun folders(accountId: AccountId?): Flow<List<MailFolder>> = accountId?.let { folders.observe(it) } ?: flowOf(emptyList())

    /** Saves the rule; with [runNow] also on mail already in the inbox. [onDone] gets how many messages that sorted. */
    fun save(rule: SortRule, runNow: Boolean, onDone: (Int?) -> Unit) = viewModelScope.launch {
        val saved = runCatching { sortRules.save(rule) }.onFailure { MailLog.w(TAG, "saving a rule failed", it) }.getOrNull()
            ?: return@launch
        onDone(if (runNow) runCatching { sortRules.runOnInbox(saved) }.getOrNull() else null)
    }

    fun delete(id: String) = viewModelScope.launch { sortRules.delete(id) }

    fun setEnabled(id: String, enabled: Boolean) = viewModelScope.launch { sortRules.setEnabled(id, enabled) }

    companion object {
        const val ARG_FROM = "from"
        const val ARG_ACCOUNT = "account"
        private const val TAG = "SortRules"
    }
}

/** Your sorting rules: a list to turn on and off and edit, and a way to add one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SortRulesRoute(onBack: () -> Unit, viewModel: SortRulesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var prefillUsed by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SortRule?>(null) }
    if (!prefillUsed && viewModel.prefill != null) {
        prefillUsed = true
        editing = viewModel.prefill
    }
    editing?.let { rule ->
        RuleEditor(
            initial = rule,
            accounts = state.accounts,
            folders = viewModel::folders,
            onSave = { saved, runNow ->
                editing = null
                viewModel.save(saved, runNow) { sorted ->
                    if (sorted != null) {
                        val text = context.resources.getQuantityString(R.plurals.rules_sorted, sorted, sorted)
                        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDelete = { editing = null; viewModel.delete(rule.id) },
            onDismiss = { editing = null },
        )
    }
    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.settings_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            LargeTitle(stringResource(R.string.rules_title), subtitle = stringResource(R.string.rules_subtitle))
            RuleList(state, onEdit = { editing = it }, onEnabled = viewModel::setEnabled, onAdd = { editing = SortRule() })
        }
    }
}

@Composable
private fun RuleList(state: SortRulesUiState, onEdit: (SortRule) -> Unit, onEnabled: (String, Boolean) -> Unit, onAdd: () -> Unit) {
    SettingsGroup(footer = stringResource(R.string.rules_footer)) {
        state.rules.forEach { rule ->
            row {
                SettingRow(
                    title = conditionsText(rule),
                    subtitle = actionText(rule) + " · " + accountText(rule.accountId, state.accounts),
                    onClick = { onEdit(rule) },
                    trailing = { Switch(checked = rule.enabled, onCheckedChange = { onEnabled(rule.id, it) }) },
                )
            }
        }
        row { SettingRow(title = stringResource(R.string.rules_add), icon = MailIcons.Plus, onClick = onAdd) }
    }
}

@Composable
private fun conditionsText(rule: SortRule): String = listOfNotNull(
    rule.fromContains.takeIf { it.isNotBlank() }?.let { stringResource(R.string.rules_when_from, it) },
    rule.subjectContains.takeIf { it.isNotBlank() }?.let { stringResource(R.string.rules_when_subject, it) },
    rule.toContains.takeIf { it.isNotBlank() }?.let { stringResource(R.string.rules_when_to, it) },
).joinToString(stringResource(R.string.rules_and))

@Composable
private fun actionText(rule: SortRule): String = when (rule.action) {
    SortAction.MOVE -> stringResource(R.string.rules_do_move_to, rule.targetName.orEmpty())
    SortAction.LABEL -> stringResource(R.string.rules_do_label_as, rule.targetName.orEmpty())
    else -> stringResource(rule.action.labelRes())
}

@Composable
private fun accountText(accountId: AccountId?, accounts: List<Account>): String =
    accounts.firstOrNull { it.id == accountId }?.email ?: stringResource(R.string.rules_all_accounts)

private fun SortAction.labelRes() = when (this) {
    SortAction.MOVE -> R.string.rules_action_move
    SortAction.LABEL -> R.string.rules_action_label
    SortAction.ARCHIVE -> R.string.rules_action_archive
    SortAction.READ -> R.string.rules_action_read
    SortAction.STAR -> R.string.rules_action_star
    SortAction.TRASH -> R.string.rules_action_trash
}

/**
 * Making or changing a rule: which account, what to look for, and what to do. A rule can also be run once on the
 * mail already in the inbox; otherwise it only touches mail that arrives from now on.
 */
@Composable
private fun RuleEditor(
    initial: SortRule,
    accounts: List<Account>,
    folders: (AccountId?) -> Flow<List<MailFolder>>,
    onSave: (SortRule, Boolean) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var rule by remember(initial) { mutableStateOf(initial) }
    var runNow by rememberSaveable { mutableStateOf(false) }
    val isNew = initial.id.isBlank()
    val choices by remember(rule.accountId) { folders(rule.accountId) }.collectAsStateWithLifecycle(emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isNew) R.string.rules_new else R.string.rules_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Picker(
                    label = stringResource(R.string.rules_account),
                    current = accountText(rule.accountId, accounts),
                    options = listOf(null to stringResource(R.string.rules_all_accounts)) + accounts.map { it.id to it.email },
                    onPick = { rule = rule.copy(accountId = it, target = null, targetName = null) },
                )
                GroupLabel(stringResource(R.string.rules_when), Modifier.padding(top = Space.m))
                ConditionField(R.string.rules_from, R.string.rules_from_hint, rule.fromContains) { rule = rule.copy(fromContains = it) }
                ConditionField(R.string.rules_subject, R.string.rules_subject_hint, rule.subjectContains) { rule = rule.copy(subjectContains = it) }
                ConditionField(R.string.rules_to, R.string.rules_to_hint, rule.toContains) { rule = rule.copy(toContains = it) }
                GroupLabel(stringResource(R.string.rules_then), Modifier.padding(top = Space.m))
                val actions = SortAction.entries.filter { it != SortAction.LABEL || choices.any { f -> f.isLabel } }
                Picker(
                    label = stringResource(R.string.rules_action),
                    current = stringResource(rule.action.labelRes()),
                    options = actions.map { it to stringResource(it.labelRes()) },
                    onPick = { rule = rule.copy(action = it, target = null, targetName = null) },
                )
                if (rule.action.needsTarget) TargetPicker(rule, choices) { f -> rule = rule.copy(target = f.labelId, targetName = f.name) }
                RunNowRow(runNow) { runNow = it }
                if (!isNew) {
                    TextButton(onClick = onDelete, modifier = Modifier.padding(top = Space.s)) {
                        Text(stringResource(R.string.rules_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(rule, runNow) }, enabled = rule.isValid) { Text(stringResource(R.string.rules_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.rules_cancel)) } },
    )
}

@Composable
private fun TargetPicker(rule: SortRule, choices: List<MailFolder>, onPick: (MailFolder) -> Unit) {
    val usable = if (rule.action == SortAction.LABEL) choices.filter { it.isLabel } else choices
    when {
        rule.accountId == null -> Note(stringResource(R.string.rules_choose_account_first))
        usable.isEmpty() -> Note(stringResource(R.string.rules_no_folders))
        else -> Picker(
            label = stringResource(if (rule.action == SortAction.LABEL) R.string.rules_label else R.string.rules_folder),
            current = rule.targetName ?: stringResource(R.string.rules_choose),
            options = usable.map { it to it.name },
            onPick = onPick,
        )
    }
}

@Composable
private fun RunNowRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    // The whole line toggles, not just the box.
    Row(
        Modifier.fillMaxWidth().padding(top = Space.m).toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(stringResource(R.string.rules_run_now), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ConditionField(label: Int, hint: Int, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        placeholder = { Text(stringResource(hint)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = Space.xs),
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Space.s),
    )
}

/** A labelled button that opens a list to choose from. */
@Composable
private fun <T> Picker(label: String, current: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = Space.s))
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(current, maxLines = 1) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onPick(value) }) }
        }
    }
}
