package io.github.gprot42.trupost.feature.accounts

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import android.content.pm.ApplicationInfo
import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.data.SyncScheduler
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.providers.imap.ImapAccountSetup
import io.github.gprot42.trupost.providers.imap.ImapConfig
import io.github.gprot42.trupost.providers.imap.ImapPreset
import io.github.gprot42.trupost.providers.imap.ImapPresets
import io.github.gprot42.trupost.providers.imap.ImapSetupResult
import io.github.gprot42.trupost.providers.imap.Incoming
import io.github.gprot42.trupost.providers.imap.Security
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ImapError { MISSING_FIELDS, WRONG_PASSWORD, CANNOT_REACH, SECURE_FAILED, OTHER }

data class ImapSetupState(
    val preset: ImapPreset? = null,
    val email: String = "",
    val password: String = "",
    val showAdvanced: Boolean = false,
    val imapHost: String = "",
    val imapPort: String = "993",
    val imapSecurity: Security = Security.SSL_TLS,
    val smtpHost: String = "",
    val smtpPort: String = "465",
    val smtpSecurity: Security = Security.SSL_TLS,
    val username: String = "",
    val working: Boolean = false,
    val error: ImapError? = null,
    val errorDetail: String? = null,
    /** Changing an existing account's settings: the address is fixed and a blank password keeps the saved one. */
    val editing: Boolean = false,
    /** POP3 instead of IMAP for incoming mail. */
    val pop3: Boolean = false,
)

@HiltViewModel
class ImapSetupViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val setup: ImapAccountSetup,
    private val scheduler: SyncScheduler,
) : ViewModel() {

    private val preset: ImapPreset? = when (savedStateHandle.get<String>(ARG_PRESET)) {
        "gmail" -> ImapPresets.GMAIL
        "yahoo" -> ImapPresets.YAHOO
        "aol" -> ImapPresets.AOL
        "icloud" -> ImapPresets.ICLOUD
        else -> null
    }
    private val editAccountId: String? = savedStateHandle.get<String>(ARG_ACCOUNT_ID)
    private val pop3 = savedStateHandle.get<String>(ARG_PRESET) == "pop3" || editAccountId?.startsWith("pop3:") == true
    private var saved: ImapConfig? = null
    private val _state = MutableStateFlow(
        ImapSetupState(
            preset = preset, showAdvanced = preset == null, editing = editAccountId != null, pop3 = pop3,
            imapPort = if (pop3) POP3_SSL_PORT else "993",
        ),
    )
    val state = _state.asStateFlow()

    init {
        editAccountId?.let { id ->
            viewModelScope.launch {
                val config = setup.savedConfig(id) ?: return@launch
                saved = config
                _state.update {
                    it.copy(
                        email = id.substringAfter(':'),
                        preset = if (pop3) null else ImapPresets.forEmail(id.substringAfter(':')),
                        showAdvanced = true,
                        imapHost = config.imapHost, imapPort = config.imapPort.toString(), imapSecurity = config.imapSecurity,
                        smtpHost = config.smtpHost, smtpPort = config.smtpPort.toString(), smtpSecurity = config.smtpSecurity,
                        username = config.username,
                    )
                }
            }
        }
    }
    private val _done = Channel<Unit>(Channel.BUFFERED)
    val done = _done.receiveAsFlow()

    /** For "Other", suggest imap./smtp. hosts from the domain until the user edits them. */
    fun onEmail(v: String) = _state.update { s ->
        val domain = v.substringAfter('@', "")
        val suggest = preset == null && domain.contains('.')
        s.copy(
            email = v,
            imapHost = if (suggest && (s.imapHost.isBlank() || s.imapHost == "$incomingPrefix.${s.email.substringAfter('@', "")}")) {
                "$incomingPrefix.$domain"
            } else {
                s.imapHost
            },
            smtpHost = if (suggest && (s.smtpHost.isBlank() || s.smtpHost == "smtp.${s.email.substringAfter('@', "")}")) "smtp.$domain" else s.smtpHost,
            username = if (s.username.isBlank() || s.username == s.email) v else s.username,
            error = null,
        )
    }

    fun update(change: ImapSetupState.() -> ImapSetupState) = _state.update { it.change().copy(error = null) }

    fun submit() {
        val s = _state.value
        // Editing may leave the password blank to keep the saved one.
        val passwordMissing = s.password.isBlank() && !s.editing
        if (!s.email.contains('@') || s.email.isBlank() || passwordMissing) {
            _state.update { it.copy(error = ImapError.MISSING_FIELDS) }
            return
        }
        val config = if (preset != null && !s.showAdvanced) {
            preset.config(s.email.trim())
        } else {
            val imapPort = s.imapPort.toIntOrNull()
            val smtpPort = s.smtpPort.toIntOrNull()
            if (s.imapHost.isBlank() || s.smtpHost.isBlank() || imapPort == null || smtpPort == null) {
                _state.update { it.copy(error = ImapError.MISSING_FIELDS) }
                return
            }
            ImapConfig(
                s.imapHost.trim(), imapPort, s.imapSecurity, s.smtpHost.trim(), smtpPort, s.smtpSecurity,
                s.username.trim().ifBlank { s.email.trim() }, appendSentCopy = saved?.appendSentCopy ?: true,
                incoming = if (s.pop3) Incoming.POP3 else Incoming.IMAP,
            )
        }
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            // Google shows its app passwords in groups of four with spaces between; they contain none.
            val password = if (s.preset === ImapPresets.GMAIL) s.password.filterNot(Char::isWhitespace) else s.password
            when (val result = setup.verifyAndAdd(s.email, password, config)) {
                is ImapSetupResult.Added -> {
                    scheduler.syncNow()
                    _done.send(Unit)
                }
                is ImapSetupResult.WrongPassword -> fail(ImapError.WRONG_PASSWORD, result.reason)
                ImapSetupResult.CannotReachServer -> fail(ImapError.CANNOT_REACH)
                ImapSetupResult.SecureConnectionFailed -> fail(ImapError.SECURE_FAILED)
                is ImapSetupResult.Failed -> fail(ImapError.OTHER, result.reason)
            }
        }
    }

    private fun fail(error: ImapError, detail: String? = null) =
        _state.update { it.copy(working = false, error = error, errorDetail = detail) }

    /** The usual name of the incoming server: imap.example.com or pop.example.com. */
    private val incomingPrefix = if (pop3) "pop" else "imap"

    companion object {
        private const val POP3_SSL_PORT = "995"
        const val ARG_PRESET = "preset"
        const val ARG_ACCOUNT_ID = "accountId"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImapSetupRoute(onBack: () -> Unit, onDone: () -> Unit, onOpenSettings: (() -> Unit)? = null, viewModel: ImapSetupViewModel = hiltViewModel()) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.done.collect { onDone() } }
    var showPassword by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.accounts_back)) } },
                actions = { SettingsButton(onOpenSettings) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())) {
            LargeTitle(
                title = if (s.editing) {
                    stringResource(R.string.imap_title_edit)
                } else {
                    s.preset?.let { stringResource(R.string.imap_title_preset, it.name) }
                        ?: stringResource(if (s.pop3) R.string.pop3_title else R.string.imap_title_other)
                },
                subtitle = stringResource(R.string.imap_subtitle),
            )
            s.preset?.let { Notice(stringResource(R.string.imap_app_password_help, it.name, it.appPasswordHelp)) }
            s.preset?.appPasswordUrl?.let { url ->
                val links = LocalUriHandler.current
                TextButton(onClick = { runCatching { links.openUri(url) } }, modifier = Modifier.padding(horizontal = Space.s)) {
                    Text(stringResource(R.string.imap_app_password_open))
                }
            }
            s.error?.let { Notice(errorText(it, s.errorDetail), tone = NoticeTone.Warning) }
            if (s.pop3 && !s.editing) Notice(stringResource(R.string.pop3_note))

            Column(Modifier.padding(horizontal = Space.gutter), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                OutlinedTextField(
                    value = s.email, onValueChange = viewModel::onEmail, label = { Text(stringResource(R.string.imap_email)) },
                    singleLine = true, enabled = !s.editing, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = s.password, onValueChange = { v -> viewModel.update { copy(password = v) } },
                    label = { Text(stringResource(if (s.preset != null) R.string.imap_app_password else R.string.imap_password)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    supportingText = if (s.editing) ({ Text(stringResource(R.string.imap_keep_password)) }) else null,
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) {
                            Text(stringResource(if (showPassword) R.string.imap_hide else R.string.imap_show))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (s.preset != null && !s.editing) {
                    TextButton(onClick = { viewModel.update { copy(showAdvanced = !showAdvanced, imapHost = imapHost.ifBlank { preset!!.config(email).imapHost }, smtpHost = smtpHost.ifBlank { preset!!.config(email).smtpHost }) } }) {
                        Text(stringResource(if (s.showAdvanced) R.string.imap_hide_advanced else R.string.imap_show_advanced))
                    }
                }
                if (s.showAdvanced) {
                    ServerFields(
                        title = stringResource(if (s.pop3) R.string.pop3_incoming else R.string.imap_incoming),
                        host = s.imapHost, port = s.imapPort, security = s.imapSecurity,
                        onHost = { v -> viewModel.update { copy(imapHost = v) } },
                        onPort = { v -> viewModel.update { copy(imapPort = v.filter(Char::isDigit).take(5)) } },
                        onSecurity = { v -> viewModel.update { copy(imapSecurity = v, imapPort = incomingPort(v, pop3)) } },
                    )
                    ServerFields(
                        title = stringResource(R.string.imap_outgoing),
                        host = s.smtpHost, port = s.smtpPort, security = s.smtpSecurity,
                        onHost = { v -> viewModel.update { copy(smtpHost = v) } },
                        onPort = { v -> viewModel.update { copy(smtpPort = v.filter(Char::isDigit).take(5)) } },
                        onSecurity = { v -> viewModel.update { copy(smtpSecurity = v, smtpPort = when (v) { Security.SSL_TLS -> "465"; Security.STARTTLS -> "587"; Security.NONE -> "25" }) } },
                    )
                    OutlinedTextField(
                        value = s.username, onValueChange = { v -> viewModel.update { copy(username = v) } },
                        label = { Text(stringResource(R.string.imap_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    if (s.imapSecurity == Security.NONE || s.smtpSecurity == Security.NONE) {
                        Text(stringResource(R.string.imap_insecure_warning), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }

                Button(
                    onClick = viewModel::submit,
                    enabled = !s.working,
                    modifier = Modifier.fillMaxWidth().padding(vertical = Space.l).heightIn(min = 52.dp),
                ) {
                    if (s.working) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        Text(stringResource(if (s.editing) R.string.imap_save else R.string.imap_sign_in))
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerFields(
    title: String, host: String, port: String, security: Security,
    onHost: (String) -> Unit, onPort: (String) -> Unit, onSecurity: (Security) -> Unit,
) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = Space.m))
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        OutlinedTextField(host, onHost, label = { Text(stringResource(R.string.imap_server)) }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(
            port, onPort, label = { Text(stringResource(R.string.imap_port)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.size(width = 96.dp, height = 64.dp),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        // Unencrypted connections exist only for local test servers in debug builds; release builds always encrypt.
        val debuggable = LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        Security.entries.filter { it != Security.NONE || debuggable }.forEach { option ->
            FilterChip(
                selected = security == option,
                onClick = { onSecurity(option) },
                label = { Text(stringResource(when (option) { Security.SSL_TLS -> R.string.imap_ssl; Security.STARTTLS -> R.string.imap_starttls; Security.NONE -> R.string.imap_none })) },
            )
        }
    }
}

@Composable
private fun errorText(error: ImapError, detail: String?): String = when (error) {
    ImapError.MISSING_FIELDS -> stringResource(R.string.imap_error_missing)
    ImapError.WRONG_PASSWORD -> stringResource(R.string.imap_error_password).let { text ->
        if (detail.isNullOrBlank()) text else stringResource(R.string.accounts_error_detail, text, detail)
    }
    ImapError.CANNOT_REACH -> stringResource(R.string.imap_error_reach)
    ImapError.SECURE_FAILED -> stringResource(R.string.imap_error_secure)
    ImapError.OTHER -> stringResource(R.string.imap_error_other, detail.orEmpty())
}

/** The standard port for incoming mail: IMAP 993 (TLS) or 143, POP3 995 (TLS) or 110. */
private fun incomingPort(security: Security, pop3: Boolean): String = when {
    pop3 && security == Security.SSL_TLS -> "995"
    pop3 -> "110"
    security == Security.SSL_TLS -> "993"
    else -> "143"
}
