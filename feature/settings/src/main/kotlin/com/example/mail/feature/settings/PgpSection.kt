package com.example.mail.feature.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.mail.core.common.MailLog
import com.example.mail.core.crypto.Pgp
import com.example.mail.core.crypto.PgpException
import com.example.mail.core.crypto.PgpPublicKey
import com.example.mail.core.data.PgpRepository
import com.example.mail.core.designsystem.theme.Space
import com.example.mail.core.model.Account
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PgpUiState(
    /** Each account's own key, by account ID. */
    val own: Map<String, PgpPublicKey> = emptyMap(),
    /** Keys of other people. */
    val others: List<PgpPublicKey> = emptyList(),
    val working: Boolean = false,
    val importError: PgpImportError? = null,
)

enum class PgpImportError { WRONG_PASSPHRASE, NOT_A_KEY }

@HiltViewModel
class PgpSettingsViewModel @Inject constructor(private val pgp: PgpRepository) : ViewModel() {
    private val _state = MutableStateFlow(PgpUiState())
    val state: StateFlow<PgpUiState> = _state.asStateFlow()

    fun load(accounts: List<Account>) = viewModelScope.launch { refresh(accounts) }

    private suspend fun refresh(accounts: List<Account>) {
        pgp.refresh()
        val own = accounts.mapNotNull { a -> pgp.ownKey(a.id.value)?.let { a.id.value to it } }.toMap()
        val mine = own.values.map { it.info.fingerprint }.toSet()
        _state.update { it.copy(own = own, others = pgp.knownKeys.value.orEmpty().filter { k -> k.info.fingerprint !in mine }, working = false) }
    }

    fun create(account: Account) = viewModelScope.launch {
        _state.update { it.copy(working = true) }
        runCatching { pgp.generate(account) }.onFailure { MailLog.w(TAG, "key generation failed", it) }
        refresh(listOf(account))
    }

    fun import(account: Account, armored: String, passphrase: String, onDone: () -> Unit) = viewModelScope.launch {
        _state.update { it.copy(working = true, importError = null) }
        val error = try {
            pgp.importSecret(account, armored.trim(), passphrase.takeIf { it.isNotEmpty() }?.toCharArray())
            null
        } catch (e: PgpException.WrongPassphrase) {
            MailLog.i(TAG, "import: ${e.message}")
            PgpImportError.WRONG_PASSPHRASE
        } catch (e: PgpException) {
            MailLog.i(TAG, "import: ${e.message}")
            PgpImportError.NOT_A_KEY
        }
        refresh(listOf(account))
        _state.update { it.copy(importError = error) }
        if (error == null) onDone()
    }

    fun clearImportError() = _state.update { it.copy(importError = null) }

    fun remove(account: Account) = viewModelScope.launch {
        pgp.removeOwn(account.id.value)
        _state.update { it.copy(own = it.own - account.id.value) }
    }

    fun forget(key: PgpPublicKey, accounts: List<Account>) = viewModelScope.launch {
        pgp.forget(key.info.fingerprint)
        refresh(accounts)
    }

    private companion object {
        const val TAG = "PgpSettings"
    }
}

/** One account's OpenPGP key: create or bring one, share its public half, or remove it. */
@Composable
internal fun PgpSection(account: Account, viewModel: PgpSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(account.id) { viewModel.load(listOf(account)) }
    val context = LocalContext.current
    var importing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val key = state.own[account.id.value]

    SettingsGroup(stringResource(R.string.pgp_title), footer = stringResource(R.string.pgp_footer)) {
        if (key == null) {
            row {
                SettingRow(
                    title = stringResource(if (state.working) R.string.pgp_creating else R.string.pgp_create),
                    subtitle = stringResource(R.string.pgp_create_detail),
                    enabled = !state.working,
                    onClick = { viewModel.create(account) },
                )
            }
            row {
                SettingRow(
                    title = stringResource(R.string.pgp_import),
                    subtitle = stringResource(R.string.pgp_import_detail),
                    enabled = !state.working,
                    onClick = { importing = true },
                )
            }
        } else {
            row { SettingRow(title = stringResource(R.string.pgp_your_key), subtitle = Pgp.formatFingerprint(key.info.fingerprint)) }
            row {
                SettingRow(
                    title = stringResource(R.string.pgp_share),
                    subtitle = stringResource(R.string.pgp_share_detail),
                    onClick = { sharePublicKey(context, key) },
                )
            }
            row {
                SettingRow(
                    title = stringResource(R.string.pgp_remove),
                    subtitle = stringResource(R.string.pgp_remove_detail),
                    onClick = { removing = true },
                )
            }
        }
    }

    if (importing) {
        ImportKeyDialog(
            error = state.importError,
            working = state.working,
            onImport = { text, pass -> viewModel.import(account, text, pass) { importing = false } },
            onDismiss = {
                importing = false
                viewModel.clearImportError()
            },
        )
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.pgp_remove)) },
            text = { Text(stringResource(R.string.pgp_remove_confirm)) },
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

/** Other people's keys, with a way to forget one. Shown with the other per-person lists. */
@Composable
internal fun PgpKnownKeys(accounts: List<Account>, viewModel: PgpSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(accounts.map { it.id }) { viewModel.load(accounts) }
    val remove = stringResource(R.string.settings_remove)
    SettingsGroup(stringResource(R.string.pgp_known_keys)) {
        state.others.forEach { key ->
            row {
                PersonRow(key.info.emails.firstOrNull() ?: key.info.userIds.firstOrNull().orEmpty(), remove) { viewModel.forget(key, accounts) }
            }
        }
    }
}

@Composable
private fun ImportKeyDialog(error: PgpImportError?, working: Boolean, onImport: (String, String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pgp_import)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.pgp_import_help))
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, label = { Text(stringResource(R.string.pgp_import_key)) },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp),
                )
                OutlinedTextField(
                    value = passphrase, onValueChange = { passphrase = it }, label = { Text(stringResource(R.string.pgp_import_passphrase)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        stringResource(if (it == PgpImportError.WRONG_PASSPHRASE) R.string.pgp_import_wrong else R.string.pgp_import_not_key),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onImport(text, passphrase) }, enabled = !working && text.isNotBlank()) {
                Text(stringResource(R.string.pgp_import_use))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/** Hands the public key to Android's share sheet: mail it (from this app too), message it, or copy it. */
private fun sharePublicKey(context: Context, key: PgpPublicKey) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.pgp_share_subject))
        .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.pgp_share_text) + "\n\n" + key.armored)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.pgp_share)))
}
