package io.github.gprot42.trupost.feature.accounts

import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gprot42.trupost.core.designsystem.component.InitialBadge
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.ListRow
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space

@Composable
fun AddAccountRoute(
    onBack: () -> Unit,
    onDone: () -> Unit,
    onImap: (preset: String) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    viewModel: AddAccountViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onConsentResult(result.resultCode, result.data)
    }
    val microsoft = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onMicrosoftResult(result.resultCode, result.data)
    }
    val googleBrowser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onGoogleBrowserResult(result.resultCode, result.data)
    }
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is AddAccountEvent.LaunchConsent -> consent.launch(IntentSenderRequest.Builder(event.intentSender).build())
                is AddAccountEvent.LaunchMicrosoft -> microsoft.launch(event.intent)
                is AddAccountEvent.LaunchGoogleBrowser -> googleBrowser.launch(event.intent)
                AddAccountEvent.Done -> onDone()
            }
        }
    }
    AddAccountScreen(
        state, onBack,
        onGoogle = viewModel::addGmail,
        onGoogleBrowser = { viewModel.addGmailInBrowser() },
        onMicrosoft = viewModel::addMicrosoft,
        onImap = onImap,
        onOpenSettings = onOpenSettings,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountScreen(
    state: AddAccountUiState,
    onBack: () -> Unit,
    onGoogle: () -> Unit,
    onMicrosoft: () -> Unit = {},
    onGoogleBrowser: () -> Unit = {},
    onImap: (String) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
) {
    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(MailIcons.Back, contentDescription = stringResource(R.string.accounts_back))
                    }
                },
                actions = { SettingsButton(onOpenSettings) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            LargeTitle(
                title = stringResource(R.string.accounts_add_title),
                subtitle = stringResource(R.string.accounts_add_subtitle),
            )
            Notice(text = stringResource(R.string.accounts_privacy_body), tone = NoticeTone.Info)

            state.error?.let { error ->
                val message = stringResource(error.messageRes())
                val detail = state.detail
                Notice(
                    text = if (detail.isNullOrBlank()) message else stringResource(R.string.accounts_error_detail, message, detail),
                    tone = NoticeTone.Warning,
                )
            }

            SectionLabel(stringResource(R.string.accounts_available))
            ListRow(
                title = stringResource(R.string.accounts_gmail),
                subtitle = stringResource(
                    when {
                        state.googleAvailable -> R.string.accounts_gmail_subtitle
                        state.googleInBrowser -> R.string.accounts_gmail_browser_subtitle
                        else -> R.string.accounts_gmail_no_play_subtitle
                    },
                ),
                leading = { InitialBadge("G") },
                trailing = if (state.working) {
                    { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp) }
                } else {
                    null
                },
                enabled = !state.working,
                onClick = onGoogle,
            )
            // With Play services the first row is the one-tap route; this one is the same sign-in in the browser.
            if (state.googleInBrowser && state.googleAvailable) {
                ListRow(
                    title = stringResource(R.string.accounts_gmail_browser),
                    subtitle = stringResource(R.string.accounts_gmail_browser_subtitle),
                    leading = { InitialBadge("G") },
                    enabled = !state.working,
                    onClick = onGoogleBrowser,
                )
            }
            ListRow(
                title = stringResource(R.string.accounts_gmail_password),
                subtitle = stringResource(R.string.accounts_gmail_password_subtitle),
                leading = { InitialBadge("G") },
                enabled = !state.working,
                onClick = { onImap("gmail") },
            )
            ListRow(
                title = stringResource(R.string.accounts_outlook),
                subtitle = stringResource(if (state.microsoftAvailable) R.string.accounts_outlook_subtitle else R.string.accounts_outlook_unavailable),
                leading = { InitialBadge("O") },
                enabled = !state.working && state.microsoftAvailable,
                onClick = onMicrosoft,
            )
            listOf(
                Triple(R.string.accounts_yahoo, "Y", "yahoo"),
                Triple(R.string.accounts_aol, "A", "aol"),
                Triple(R.string.accounts_icloud, "i", "icloud"),
            ).forEach { (label, initial, preset) ->
                ListRow(
                    title = stringResource(label),
                    subtitle = stringResource(R.string.accounts_app_password_subtitle),
                    leading = { InitialBadge(initial) },
                    enabled = !state.working,
                    onClick = { onImap(preset) },
                )
            }
            ListRow(
                title = stringResource(R.string.accounts_imap),
                subtitle = stringResource(R.string.accounts_imap_subtitle),
                leading = { InitialBadge("@", color = MaterialTheme.colorScheme.surfaceVariant) },
                enabled = !state.working,
                onClick = { onImap("other") },
            )
            ListRow(
                title = stringResource(R.string.accounts_jmap),
                subtitle = stringResource(R.string.accounts_jmap_subtitle),
                leading = { InitialBadge("J", color = MaterialTheme.colorScheme.surfaceVariant) },
                enabled = !state.working,
                onClick = { onImap("jmap") },
            )
            ListRow(
                title = stringResource(R.string.accounts_exchange),
                subtitle = stringResource(R.string.accounts_exchange_subtitle),
                leading = { InitialBadge("E", color = MaterialTheme.colorScheme.surfaceVariant) },
                enabled = !state.working,
                onClick = { onImap("exchange") },
            )
            ListRow(
                title = stringResource(R.string.accounts_pop3),
                subtitle = stringResource(R.string.accounts_pop3_subtitle),
                leading = { InitialBadge("@", color = MaterialTheme.colorScheme.surfaceVariant) },
                enabled = !state.working,
                onClick = { onImap("pop3") },
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.xl, bottom = Space.xs),
    )
}

private fun AddAccountError.messageRes(): Int = when (this) {
    AddAccountError.NO_PLAY_SERVICES -> R.string.accounts_error_no_play
    AddAccountError.OAUTH_NOT_CONFIGURED -> R.string.accounts_error_oauth
    AddAccountError.MICROSOFT_NOT_CONFIGURED -> R.string.accounts_error_microsoft
    AddAccountError.GMAIL_API_DISABLED -> R.string.accounts_error_api_disabled
    AddAccountError.NETWORK -> R.string.accounts_error_network
    AddAccountError.UNKNOWN -> R.string.accounts_error_unknown
}
