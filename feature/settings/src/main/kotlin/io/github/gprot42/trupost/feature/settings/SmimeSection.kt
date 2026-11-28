package io.github.gprot42.trupost.feature.settings

import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.SmimeCert
import io.github.gprot42.trupost.core.crypto.SmimeException
import io.github.gprot42.trupost.core.data.SmimeRepository
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Date
import javax.inject.Inject

enum class SmimeImportError { WRONG_PASSWORD, NOT_A_CERTIFICATE }

data class SmimeUiState(val own: SmimeCert? = null, val working: Boolean = false, val error: SmimeImportError? = null)

@HiltViewModel
class SmimeSettingsViewModel @Inject constructor(private val smime: SmimeRepository) : ViewModel() {
    private val _state = MutableStateFlow(SmimeUiState())
    val state: StateFlow<SmimeUiState> = _state.asStateFlow()

    fun load(account: Account) = viewModelScope.launch { _state.update { it.copy(own = smime.ownCertificate(account.id.value)) } }

    fun import(account: Account, file: ByteArray, password: String, onDone: () -> Unit) = viewModelScope.launch {
        _state.update { it.copy(working = true, error = null) }
        val error = try {
            smime.importIdentity(account, file, password.toCharArray())
            null
        } catch (e: SmimeException.WrongPassword) {
            MailLog.i(TAG, "import: ${e.message}")
            SmimeImportError.WRONG_PASSWORD
        } catch (e: SmimeException) {
            MailLog.i(TAG, "import: ${e.message}")
            SmimeImportError.NOT_A_CERTIFICATE
        }
        _state.update { it.copy(own = smime.ownCertificate(account.id.value), working = false, error = error) }
        if (error == null) onDone()
    }

    fun clearError() = _state.update { it.copy(error = null) }

    fun remove(account: Account) = viewModelScope.launch {
        smime.removeOwn(account.id.value)
        _state.update { it.copy(own = null) }
    }

    private companion object {
        const val TAG = "SmimeSettings"
    }
}

/** One account's S/MIME certificate: add it from a .p12 file, see what it is, or remove it. */
@Composable
internal fun SmimeSection(account: Account, viewModel: SmimeSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(account.id) { viewModel.load(account) }
    val context = LocalContext.current
    var file by remember { mutableStateOf<ByteArray?>(null) }
    var removing by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            file = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().take(MaxCertificateFileBytes).toByteArray() } }.getOrNull()
        }
    }
    val own = state.own

    SettingsGroup(stringResource(R.string.smime_title), footer = stringResource(R.string.smime_footer)) {
        if (own == null) {
            row {
                SettingRow(
                    title = stringResource(R.string.smime_add),
                    subtitle = stringResource(R.string.smime_add_detail),
                    onClick = { pick.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*")) },
                )
            }
        } else {
            val expires = DateFormat.getMediumDateFormat(context).format(Date(own.info.notAfterMillis))
            val forOther = account.email.lowercase() !in own.info.emails
            row {
                SettingRow(
                    title = own.info.emails.firstOrNull() ?: own.info.subject,
                    subtitle = stringResource(R.string.smime_details, own.info.issuer, expires) +
                        if (forOther) "\n" + stringResource(R.string.smime_other_address, account.email) else "",
                )
            }
            row {
                SettingRow(
                    title = stringResource(R.string.smime_remove),
                    subtitle = stringResource(R.string.smime_remove_detail),
                    onClick = { removing = true },
                )
            }
        }
    }

    file?.let { bytes ->
        PasswordDialog(
            error = state.error,
            working = state.working,
            onUse = { password -> viewModel.import(account, bytes, password) { file = null } },
            onDismiss = {
                file = null
                viewModel.clearError()
            },
        )
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.smime_remove)) },
            text = { Text(stringResource(R.string.smime_remove_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    viewModel.remove(account)
                }) { Text(stringResource(R.string.settings_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

@Composable
private fun PasswordDialog(error: SmimeImportError?, working: Boolean, onUse: (String) -> Unit, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.smime_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.smime_password_help))
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, label = { Text(stringResource(R.string.smime_password)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        stringResource(if (it == SmimeImportError.WRONG_PASSWORD) R.string.smime_wrong_password else R.string.smime_not_certificate),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onUse(password) }, enabled = !working) { Text(stringResource(R.string.smime_use)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

private const val MaxCertificateFileBytes = 1_000_000
