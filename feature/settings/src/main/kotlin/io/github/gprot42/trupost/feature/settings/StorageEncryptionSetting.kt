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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.LocalEncryption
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
