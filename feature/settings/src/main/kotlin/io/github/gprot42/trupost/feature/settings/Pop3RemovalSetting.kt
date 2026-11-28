package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.SyncScheduler
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.providers.imap.Pop3Removal
import io.github.gprot42.trupost.providers.imap.Pop3Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class Pop3RemovalViewModel @Inject constructor(
    private val settings: Pop3Settings,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    private val _removal = MutableStateFlow(Pop3Removal.KEEP)
    val removal: StateFlow<Pop3Removal> = _removal.asStateFlow()

    fun load(accountId: String) = viewModelScope.launch { _removal.value = settings.removal(accountId) }

    /** Takes effect at the next check for mail, which starts now. */
    fun set(accountId: String, removal: Pop3Removal) = viewModelScope.launch {
        settings.setRemoval(accountId, removal)
        _removal.value = removal
        scheduler.syncNow()
    }
}

/** POP3 only: whether mail is deleted from the server once it is on the phone. */
@Composable
internal fun Pop3RemovalRow(account: Account, viewModel: Pop3RemovalViewModel = hiltViewModel()) {
    LaunchedEffect(account.id) { viewModel.load(account.id.value) }
    val removal by viewModel.removal.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    SettingRow(
        title = stringResource(R.string.pop3_removal),
        subtitle = stringResource(removal.label()),
        onClick = { choosing = true },
    )
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(R.string.pop3_removal)) },
            text = {
                Column {
                    Text(stringResource(R.string.pop3_removal_help), style = MaterialTheme.typography.bodyMedium)
                    Pop3Removal.entries.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(selected = option == removal, role = Role.RadioButton) {
                                    viewModel.set(account.id.value, option)
                                    choosing = false
                                }
                                .padding(vertical = Space.s),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == removal, onClick = null)
                            Text(stringResource(option.label()), Modifier.padding(start = Space.s))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

private fun Pop3Removal.label() = when (this) {
    Pop3Removal.KEEP -> R.string.pop3_removal_keep
    Pop3Removal.AFTER_DOWNLOAD -> R.string.pop3_removal_after_download
    Pop3Removal.WHEN_DELETED -> R.string.pop3_removal_when_deleted
}
