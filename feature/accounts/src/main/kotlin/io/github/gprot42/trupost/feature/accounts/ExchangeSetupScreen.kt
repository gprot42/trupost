package io.github.gprot42.trupost.feature.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.SyncScheduler
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.providers.ews.EwsAccountSetup
import io.github.gprot42.trupost.providers.ews.EwsSetupResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ExchangeSetupState(
    val email: String = "",
    val username: String = "",
    val password: String = "",
    val server: String = "",
    val working: Boolean = false,
    val error: Error? = null,
    val detail: String = "",
) {
    enum class Error { MISSING, WRONG_PASSWORD, CANNOT_REACH, SECURE_CONNECTION, OTHER }
}

@HiltViewModel
class ExchangeSetupViewModel @Inject constructor(
    private val setup: EwsAccountSetup,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    private val _state = MutableStateFlow(ExchangeSetupState())
    val state = _state.asStateFlow()
    private val _done = Channel<Unit>(Channel.BUFFERED)
    val done = _done.receiveAsFlow()

    fun update(change: ExchangeSetupState.() -> ExchangeSetupState) = _state.update { it.change().copy(error = null) }

    fun submit() {
        val s = _state.value
        if (!s.email.contains('@') || s.password.isBlank() || s.server.isBlank()) {
            _state.update { it.copy(error = ExchangeSetupState.Error.MISSING) }
            return
        }
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            val error = when (val r = setup.verifyAndAdd(s.email, s.username, s.password, s.server)) {
                is EwsSetupResult.Added -> {
                    scheduler.syncNow()
                    _done.send(Unit)
                    return@launch
                }
                EwsSetupResult.WrongPassword -> ExchangeSetupState.Error.WRONG_PASSWORD
                EwsSetupResult.CannotReachServer -> ExchangeSetupState.Error.CANNOT_REACH
                EwsSetupResult.SecureConnectionFailed -> ExchangeSetupState.Error.SECURE_CONNECTION
                is EwsSetupResult.Failed -> {
                    _state.update { it.copy(detail = r.reason) }
                    ExchangeSetupState.Error.OTHER
                }
            }
            _state.update { it.copy(working = false, error = error) }
        }
    }
}

/** Adding an on-premises Exchange account: the address, the server, and the Windows sign-in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExchangeSetupRoute(onBack: () -> Unit, onDone: () -> Unit, viewModel: ExchangeSetupViewModel = hiltViewModel()) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.done.collect { onDone() } }
    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.accounts_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())) {
            LargeTitle(stringResource(R.string.exchange_title), subtitle = stringResource(R.string.imap_subtitle))
            Notice(stringResource(R.string.exchange_help))
            s.error?.let { e ->
                val text = when (e) {
                    ExchangeSetupState.Error.MISSING -> stringResource(R.string.exchange_error_missing)
                    ExchangeSetupState.Error.WRONG_PASSWORD -> stringResource(R.string.exchange_error_password)
                    ExchangeSetupState.Error.CANNOT_REACH -> stringResource(R.string.exchange_error_reach)
                    ExchangeSetupState.Error.SECURE_CONNECTION -> stringResource(R.string.exchange_error_tls)
                    ExchangeSetupState.Error.OTHER -> stringResource(R.string.exchange_error_other, s.detail)
                }
                Notice(text, tone = NoticeTone.Warning)
            }
            ExchangeFields(s, viewModel)
        }
    }
}

@Composable
private fun ExchangeFields(s: ExchangeSetupState, viewModel: ExchangeSetupViewModel) {
    Column(Modifier.padding(horizontal = Space.gutter), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        OutlinedTextField(
            value = s.email, onValueChange = { v -> viewModel.update { copy(email = v.trim()) } },
            label = { Text(stringResource(R.string.imap_email)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.server, onValueChange = { v -> viewModel.update { copy(server = v.trim()) } },
            label = { Text(stringResource(R.string.exchange_server)) },
            supportingText = { Text(stringResource(R.string.exchange_server_help)) },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.username, onValueChange = { v -> viewModel.update { copy(username = v.trim()) } },
            label = { Text(stringResource(R.string.exchange_username)) },
            supportingText = { Text(stringResource(R.string.exchange_username_help)) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.password, onValueChange = { v -> viewModel.update { copy(password = v) } },
            label = { Text(stringResource(R.string.imap_password)) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = viewModel::submit,
            enabled = !s.working,
            modifier = Modifier.fillMaxWidth().padding(vertical = Space.l).heightIn(min = 52.dp),
        ) {
            if (s.working) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            } else {
                Text(stringResource(R.string.imap_sign_in))
            }
        }
    }
}
