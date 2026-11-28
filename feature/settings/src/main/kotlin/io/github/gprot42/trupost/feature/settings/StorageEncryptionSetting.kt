package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.AttachmentStore
import io.github.gprot42.trupost.core.data.LocalEncryption
import io.github.gprot42.trupost.core.data.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import io.github.gprot42.trupost.core.designsystem.theme.Space
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class StorageEncryptionViewModel @Inject constructor(private val encryption: LocalEncryption) : ViewModel() {
    val isOn: Boolean = encryption.isOn()

    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    fun switch(on: Boolean) = viewModelScope.launch {
        _working.value = true
        encryption.switchAndRestart(on)
    }
}

@HiltViewModel
class AttachmentEncryptionViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val store: AttachmentStore,
) : ViewModel() {
    val isOn: StateFlow<Boolean> = settings.settings.map { it.encryptAttachments }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    /** How many files the last switch converted; shown once, then cleared. */
    private val _converted = MutableStateFlow<Int?>(null)
    val converted: StateFlow<Int?> = _converted.asStateFlow()

    /** New downloads follow the setting at once; files already on the phone are rewritten meanwhile. */
    fun switch(on: Boolean) = viewModelScope.launch {
        _working.value = true
        settings.setEncryptAttachments(on)
        _converted.value = store.convertAll(encrypt = on)
        _working.value = false
    }

    fun doneShowing() {
        _converted.value = null
    }
}

/**
 * "Encrypt downloaded attachments": off by default. Switching asks first, saying what happens to the files already
 * on the phone (converted, and plain copies left behind deleted when turning it on), waits while it happens, and
 * says how many files were converted.
 */
@Composable
internal fun AttachmentEncryptionRow(viewModel: AttachmentEncryptionViewModel = hiltViewModel()) {
    val on by viewModel.isOn.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    val converted by viewModel.converted.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf<Boolean?>(null) }
    SwitchRow(
        title = stringResource(R.string.enc_attachments_title),
        subtitle = stringResource(if (on) R.string.enc_attachments_on else R.string.enc_attachments_off),
        checked = on,
        enabled = !working,
        onChange = { asking = it },
    )
    val target = asking
    when {
        working && target != null -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.enc_attachments_title)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text(stringResource(R.string.enc_attachments_working), Modifier.padding(start = Space.m))
                }
            },
            confirmButton = {},
        )
        converted != null && target != null -> AlertDialog(
            onDismissRequest = { asking = null; viewModel.doneShowing() },
            title = { Text(stringResource(if (target) R.string.enc_attachments_done_on else R.string.enc_attachments_done_off)) },
            text = { Text(pluralStringResource(R.plurals.enc_attachments_converted, converted ?: 0, converted ?: 0)) },
            confirmButton = { TextButton(onClick = { asking = null; viewModel.doneShowing() }) { Text(stringResource(R.string.enc_attachments_ok)) } },
        )
        target != null -> AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(if (target) R.string.enc_attachments_confirm_on_title else R.string.enc_attachments_confirm_off_title)) },
            text = { Text(stringResource(if (target) R.string.enc_attachments_confirm_on else R.string.enc_attachments_confirm_off)) },
            confirmButton = {
                TextButton(onClick = { viewModel.switch(target) }) {
                    Text(stringResource(if (target) R.string.enc_attachments_confirm_on_button else R.string.enc_attachments_confirm_off_button))
                }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.enc_cancel)) } },
        )
    }
}

/** The switch for encrypting stored mail, with a confirmation that says what happens, and a wait while it does. */
@Composable
internal fun StorageEncryptionRow(viewModel: StorageEncryptionViewModel = hiltViewModel()) {
    val working by viewModel.working.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf<Boolean?>(null) }
    SwitchRow(
        title = stringResource(R.string.enc_title),
        subtitle = stringResource(if (viewModel.isOn) R.string.enc_on_detail else R.string.enc_off_detail),
        checked = viewModel.isOn,
        onChange = { asking = it },
    )
    asking?.let { on ->
        if (working) {
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text(stringResource(if (on) R.string.enc_working_on else R.string.enc_working_off)) },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text(stringResource(R.string.enc_working_detail), Modifier.padding(start = Space.m))
                    }
                },
                confirmButton = {},
            )
        } else {
            AlertDialog(
                onDismissRequest = { asking = null },
                title = { Text(stringResource(if (on) R.string.enc_confirm_on_title else R.string.enc_confirm_off_title)) },
                text = { Text(stringResource(if (on) R.string.enc_confirm_on else R.string.enc_confirm_off)) },
                confirmButton = {
                    TextButton(onClick = { viewModel.switch(on) }) {
                        Text(stringResource(if (on) R.string.enc_confirm_on_button else R.string.enc_confirm_off_button))
                    }
                },
                dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.enc_cancel)) } },
            )
        }
    }
}
