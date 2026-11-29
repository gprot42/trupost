package io.github.gprot42.trupost.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.providers.masked.AddMaskedResult
import io.github.gprot42.trupost.providers.masked.Masked
import io.github.gprot42.trupost.providers.masked.MaskedAddresses
import io.github.gprot42.trupost.providers.masked.MaskedKind
import io.github.gprot42.trupost.providers.masked.MaskedServiceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

data class MaskedUiState(
    val working: Boolean = false,
    /** Set while a "connect a service" attempt has an answer to show. */
    val addResult: AddMaskedResult? = null,
    /** An address just made, shown so it can be copied. */
    val made: Masked? = null,
    /** Something the service refused, in its own words. */
    val failure: String? = null,
)

@HiltViewModel
class MaskedAddressesViewModel @Inject constructor(private val masked: MaskedAddresses) : ViewModel() {
    val services: StateFlow<List<MaskedServiceInfo>> = masked.services.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val addresses: StateFlow<List<Masked>> = masked.addresses.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _state = MutableStateFlow(MaskedUiState())
    val state: StateFlow<MaskedUiState> = _state.asStateFlow()

    private val _fastmail = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val fastmailAccounts: StateFlow<List<Pair<String, String>>> = _fastmail.asStateFlow()

    init {
        viewModelScope.launch {
            _fastmail.value = masked.fastmailAccounts()
            runCatching { masked.refresh() }
        }
    }

    fun connect(kind: MaskedKind, key: String, server: String, fastmailAccount: String?, onDone: () -> Unit) = work {
        val result = if (kind == MaskedKind.FASTMAIL) masked.addFastmail(checkNotNull(fastmailAccount)) else masked.addWithKey(kind, key, server)
        _state.update { it.copy(addResult = result) }
        if (result == AddMaskedResult.Added) onDone()
    }

    fun create(serviceId: String, note: String, website: String, onDone: () -> Unit) = work {
        val made = masked.create(serviceId, note, website)
        _state.update { it.copy(made = made) }
        onDone()
    }

    fun setEnabled(address: Masked, enabled: Boolean) = work { masked.setEnabled(address, enabled) }

    fun delete(address: Masked) = work { masked.delete(address) }

    fun removeService(id: String) = viewModelScope.launch { masked.remove(id) }

    fun setKey(id: String, key: String) = work { masked.setKey(id, key) }

    fun clear() = _state.update { it.copy(addResult = null, made = null, failure = null) }

    /** Runs a call to a service; what it refused is shown in words, nothing is lost. */
    private fun work(block: suspend () -> Unit) = viewModelScope.launch {
        _state.update { it.copy(working = true, failure = null) }
        try {
            block()
        } catch (e: IOException) {
            MailLog.w(TAG, "masked-address service call failed", e)
            _state.update { it.copy(failure = e.message.orEmpty()) }
        } finally {
            _state.update { it.copy(working = false) }
        }
    }

    private companion object {
        const val TAG = "MaskedPage"
    }
}

/**
 * Masked addresses: a separate forwarding address for each website or newsletter, from Fastmail, SimpleLogin or
 * addy.io. Make one, copy it, and switch it off when it starts getting spam.
 */
@Composable
internal fun MaskedAddressesPage(viewModel: MaskedAddressesViewModel = hiltViewModel()) {
    val services by viewModel.services.collectAsStateWithLifecycle()
    val addresses by viewModel.addresses.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val fastmail by viewModel.fastmailAccounts.collectAsStateWithLifecycle()
    var connecting by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Masked?>(null) }
    var acting by remember { mutableStateOf<Masked?>(null) }
    var askingKey by remember { mutableStateOf<MaskedServiceInfo?>(null) }
    var query by remember { mutableStateOf("") }
    val context = LocalContext.current

    if (services.isNotEmpty()) {
        SettingsGroup {
            row {
                SettingRow(
                    title = stringResource(R.string.masked_new),
                    subtitle = stringResource(R.string.masked_new_detail),
                    enabled = !state.working,
                    onClick = { creating = true },
                )
            }
        }
    }
    state.failure?.let {
        Text(stringResource(R.string.masked_failed, it), Modifier.padding(horizontal = Space.gutter), color = MaterialTheme.colorScheme.error)
    }
    if (addresses.isNotEmpty()) {
        val hint = stringResource(R.string.masked_search)
        SearchField(query, { query = it }, hint, stringResource(R.string.settings_cancel), Modifier.padding(horizontal = Space.gutter))
    }
    val shown = addresses.filter { query.isBlank() || it.email.contains(query, true) || it.note.orEmpty().contains(query, true) }
    SettingsGroup(stringResource(R.string.masked_addresses_title)) {
        shown.forEach { a ->
            row {
                SettingRow(
                    title = a.email,
                    subtitle = addressDetail(a),
                    trailing = { Switch(checked = a.enabled, onCheckedChange = { on -> viewModel.setEnabled(a, on) }, enabled = !state.working) },
                    onClick = { acting = a },
                )
            }
        }
    }
    ServicesGroup(services, onRemove = viewModel::removeService, onAskKey = { askingKey = it }, onConnect = { connecting = true })
    askingKey?.let { s ->
        KeyDialog(s.label, onSave = { viewModel.setKey(s.id, it); askingKey = null }, onDismiss = { askingKey = null })
    }
    acting?.let { a ->
        AlertDialog(
            onDismissRequest = { acting = null },
            title = { Text(a.email) },
            text = { Text(addressDetail(a)) },
            confirmButton = { TextButton(onClick = { copy(context, a.email); acting = null }) { Text(stringResource(R.string.masked_copy)) } },
            dismissButton = { TextButton(onClick = { deleting = a; acting = null }) { Text(stringResource(R.string.masked_delete)) } },
        )
    }

    if (connecting) {
        ConnectDialog(fastmail, state, onConnect = { kind, key, server, account ->
            viewModel.connect(kind, key, server, account) { connecting = false }
        }, onDismiss = { connecting = false; viewModel.clear() })
    }
    if (creating) {
        CreateDialog(
            services,
            state.working,
            onCreate = { service, note, website -> viewModel.create(service, note, website) { creating = false } },
            onDismiss = { creating = false },
        )
    }
    state.made?.let { made ->
        LaunchedEffect(made.email) { copy(context, made.email) }
        AlertDialog(
            onDismissRequest = viewModel::clear,
            title = { Text(stringResource(R.string.masked_made_title)) },
            text = { Text(stringResource(R.string.masked_made, made.email)) },
            confirmButton = { TextButton(onClick = viewModel::clear) { Text(stringResource(R.string.masked_ok)) } },
        )
    }
    deleting?.let { a ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.masked_delete_title)) },
            text = { Text(stringResource(R.string.masked_delete_confirm, a.email)) },
            confirmButton = { TextButton(onClick = { viewModel.delete(a); deleting = null }) { Text(stringResource(R.string.masked_delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** The connected services, each with Remove, and connecting another. */
@Composable
private fun ServicesGroup(services: List<MaskedServiceInfo>, onRemove: (String) -> Unit, onAskKey: (MaskedServiceInfo) -> Unit, onConnect: () -> Unit) {
    SettingsGroup(stringResource(R.string.masked_services), footer = stringResource(R.string.masked_footer)) {
        services.forEach { s ->
            row {
                SettingRow(
                    title = s.label,
                    subtitle = serviceStatus(s),
                    trailing = { TextButton(onClick = { onRemove(s.id) }) { Text(stringResource(R.string.settings_remove)) } },
                    // A refused key, or one a restored backup didn't carry, is fixed by giving it again.
                    onClick = { if (s.lastError == MaskedAddresses.WRONG_KEY && s.kind != MaskedKind.FASTMAIL) onAskKey(s) },
                )
            }
        }
        row {
            SettingRow(
                title = stringResource(R.string.masked_connect),
                subtitle = stringResource(R.string.masked_connect_detail),
                onClick = onConnect,
            )
        }
    }
}

@Composable
private fun KeyDialog(label: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            OutlinedTextField(
                value = key, onValueChange = { key = it }, label = { Text(stringResource(R.string.masked_key)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(key) }, enabled = key.isNotBlank()) { Text(stringResource(R.string.masked_save_key)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun addressDetail(a: Masked): String {
    val parts = listOfNotNull(
        a.note,
        a.forwarded?.let { pluralStringResource(R.plurals.masked_forwarded, it, it) },
        if (a.enabled) null else stringResource(R.string.masked_off),
        a.serviceLabel,
    )
    return parts.joinToString(" · ")
}

@Composable
private fun serviceStatus(s: MaskedServiceInfo): String? = when (s.lastError) {
    null -> null
    MaskedAddresses.WRONG_KEY -> stringResource(R.string.masked_needs_key)
    else -> stringResource(R.string.masked_failed, s.lastError.orEmpty())
}

private fun copy(context: Context, email: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("masked address", email))
    // Android 13 and later show their own confirmation of what was copied.
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, context.getString(R.string.masked_copied, email), Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun ConnectDialog(
    fastmail: List<Pair<String, String>>,
    state: MaskedUiState,
    onConnect: (MaskedKind, String, String, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var kind by remember { mutableStateOf(if (fastmail.isNotEmpty()) MaskedKind.FASTMAIL else MaskedKind.SIMPLELOGIN) }
    var key by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var account by remember { mutableStateOf(fastmail.firstOrNull()?.first) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.masked_connect)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                MaskedKind.entries.filter { it != MaskedKind.FASTMAIL || fastmail.isNotEmpty() }.forEach { k ->
                    FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(stringResource(k.label())) })
                }
                if (kind == MaskedKind.FASTMAIL) {
                    fastmail.forEach { (id, email) -> FilterChip(selected = account == id, onClick = { account = id }, label = { Text(email) }) }
                    Text(stringResource(R.string.masked_fastmail_help), style = MaterialTheme.typography.bodySmall)
                } else {
                    val help = if (kind == MaskedKind.ADDY) R.string.masked_addy_help else R.string.masked_simplelogin_help
                    Text(stringResource(help), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = key, onValueChange = { key = it }, label = { Text(stringResource(R.string.masked_key)) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = server, onValueChange = { server = it }, label = { Text(stringResource(R.string.masked_server)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                    )
                }
                connectResult(state.addResult)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val ready = if (kind == MaskedKind.FASTMAIL) account != null else key.isNotBlank()
            TextButton(onClick = { onConnect(kind, key, server, account) }, enabled = ready && !state.working) {
                Text(stringResource(if (state.working) R.string.masked_connecting else R.string.masked_connect_button))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun connectResult(result: AddMaskedResult?): String? = when (result) {
    AddMaskedResult.WrongKey -> stringResource(R.string.masked_wrong_key)
    AddMaskedResult.NotOffered -> stringResource(R.string.masked_not_offered)
    is AddMaskedResult.Failed -> stringResource(R.string.masked_failed, result.reason)
    AddMaskedResult.Added, null -> null
}

@Composable
private fun CreateDialog(services: List<MaskedServiceInfo>, working: Boolean, onCreate: (String, String, String) -> Unit, onDismiss: () -> Unit) {
    var note by remember { mutableStateOf("") }
    var website by remember { mutableStateOf("") }
    var service by remember { mutableStateOf(services.first().id) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.masked_new)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                OutlinedTextField(
                    value = note, onValueChange = { note = it }, label = { Text(stringResource(R.string.masked_note)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = website, onValueChange = { website = it }, label = { Text(stringResource(R.string.masked_website)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
                if (services.size > 1) {
                    services.forEach { s -> FilterChip(selected = service == s.id, onClick = { service = s.id }, label = { Text(s.label) }) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(service, note, website) }, enabled = note.isNotBlank() && !working) {
                Text(stringResource(if (working) R.string.masked_making else R.string.masked_make))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

private fun MaskedKind.label() = when (this) {
    MaskedKind.FASTMAIL -> R.string.masked_kind_fastmail
    MaskedKind.SIMPLELOGIN -> R.string.masked_kind_simplelogin
    MaskedKind.ADDY -> R.string.masked_kind_addy
}
