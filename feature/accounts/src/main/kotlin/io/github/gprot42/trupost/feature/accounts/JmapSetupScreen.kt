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
import io.github.gprot42.trupost.providers.jmap.JmapAccountSetup
import io.github.gprot42.trupost.providers.jmap.JmapSetupResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class JmapSetupState(
    val email: String = "",
    val secret: String = "",
    val server: String = "",
    val working: Boolean = false,
    val error: Error? = null,
    val detail: String = "",
) {
    enum class Error { MISSING, WRONG_SECRET, OTHER }
}

@HiltViewModel
class JmapSetupViewModel @Inject constructor(
    private val setup: JmapAccountSetup,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    private val _state = MutableStateFlow(JmapSetupState())
    val state = _state.asStateFlow()
    private val _done = Channel<Unit>(Channel.BUFFERED)
    val done = _done.receiveAsFlow()

    fun update(change: JmapSetupState.() -> JmapSetupState) = _state.update { it.change().copy(error = null) }

    fun submit() {
        val s = _state.value
        if (!s.email.contains('@') || s.secret.isBlank()) {
            _state.update { it.copy(error = JmapSetupState.Error.MISSING) }
            return
        }
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            when (val r = setup.verifyAndAdd(s.email, s.secret, s.server)) {
                is JmapSetupResult.Added -> {
                    scheduler.syncNow()
                    _done.send(Unit)
                }
                JmapSetupResult.WrongSecret -> _state.update { it.copy(working = false, error = JmapSetupState.Error.WRONG_SECRET) }
                is JmapSetupResult.Failed -> _state.update { it.copy(working = false, error = JmapSetupState.Error.OTHER, detail = r.reason) }
            }
        }
    }
}

/** Adding a Fastmail (or other JMAP) account: the address, an API token or password, and the server if unusual. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JmapSetupRoute(onBack: () -> Unit, onDone: () -> Unit, viewModel: JmapSetupViewModel = hiltViewModel()) {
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
            LargeTitle(stringResource(R.string.jmap_title), subtitle = stringResource(R.string.imap_subtitle))
            Notice(stringResource(R.string.jmap_help))
            s.error?.let { e ->
                val text = when (e) {
                    JmapSetupState.Error.MISSING -> stringResource(R.string.imap_error_missing)
                    JmapSetupState.Error.WRONG_SECRET -> stringResource(R.string.jmap_error_secret)
                    JmapSetupState.Error.OTHER -> stringResource(R.string.jmap_error_other, s.detail)
                }
                Notice(text, tone = NoticeTone.Warning)
            }
            Column(Modifier.padding(horizontal = Space.gutter), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                OutlinedTextField(
                    value = s.email, onValueChange = { v -> viewModel.update { copy(email = v.trim()) } },
                    label = { Text(stringResource(R.string.imap_email)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = s.secret, onValueChange = { v -> viewModel.update { copy(secret = v) } },
                    label = { Text(stringResource(R.string.jmap_secret)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = s.server, onValueChange = { v -> viewModel.update { copy(server = v.trim()) } },
                    label = { Text(stringResource(R.string.jmap_server)) },
                    supportingText = { Text(stringResource(R.string.jmap_server_help)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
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
    }
}
