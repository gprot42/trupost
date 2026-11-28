package io.github.gprot42.trupost.feature.settings

import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.data.SubscriptionInfo
import io.github.gprot42.trupost.core.data.SubscriptionsRepository
import io.github.gprot42.trupost.core.data.UnsubscribeOptions
import io.github.gprot42.trupost.core.data.Unsubscriber
import io.github.gprot42.trupost.core.designsystem.component.EmptyState
import io.github.gprot42.trupost.core.designsystem.component.InitialBadge
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.ListDivider
import io.github.gprot42.trupost.core.designsystem.component.ListRow
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SubscriptionsViewModel @Inject constructor(
    repo: SubscriptionsRepository,
    private val unsubscriber: Unsubscriber,
) : ViewModel() {
    val subscriptions = repo.subscriptions.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun unsubscribe(s: SubscriptionInfo, onResult: (Unsubscriber.Outcome) -> Unit) {
        viewModelScope.launch { onResult(unsubscriber.unsubscribe(s.address, s.accountId, s.options)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionsRoute(onBack: () -> Unit, onOpenSettings: (() -> Unit)? = null, viewModel: SubscriptionsViewModel = hiltViewModel()) {
    val subs by viewModel.subscriptions.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var page by remember { mutableStateOf<Pair<String, String>?>(null) }
    val doneText = stringResource(R.string.subs_done, "%s")
    val failedText = stringResource(R.string.subs_failed, "%s")

    Scaffold(
        containerColor = MailTheme.colors.paper,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.settings_back)) } },
                actions = { SettingsButton(onOpenSettings) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { LargeTitle(stringResource(R.string.subs_title), subtitle = stringResource(R.string.subs_subtitle)) }
            val list = subs
            if (list != null && list.isEmpty()) {
                item { EmptyState(MailIcons.Envelope, stringResource(R.string.subs_empty_title), stringResource(R.string.subs_empty_body)) }
            }
            items(list.orEmpty(), key = { it.address }) { s ->
                ListRow(
                    title = s.name,
                    subtitle = stringResource(R.string.subs_count, s.messageCount) + " · " + s.address,
                    leading = { InitialBadge(s.name.firstOrNull()?.uppercase() ?: "?") },
                    trailing = {
                        OutlinedButton(onClick = {
                            viewModel.unsubscribe(s) { outcome ->
                                when (outcome) {
                                    Unsubscriber.Outcome.Done -> scope.launch { snackbar.showSnackbar(doneText.replace("%s", s.name)) }
                                    Unsubscriber.Outcome.Failed -> scope.launch { snackbar.showSnackbar(failedText.replace("%s", s.name)) }
                                    is Unsubscriber.Outcome.OpenPage -> page = s.name to outcome.url
                                }
                            }
                        }) { Text(stringResource(R.string.subs_unsubscribe)) }
                    },
                )
                ListDivider()
            }
        }
    }

    page?.let { (name, url) ->
        AlertDialog(
            onDismissRequest = { page = null },
            text = { Text(stringResource(R.string.subs_page, name, UnsubscribeOptions.host(url))) },
            confirmButton = {
                TextButton(onClick = {
                    page = null
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }) { Text(stringResource(R.string.subs_open)) }
            },
            dismissButton = { TextButton(onClick = { page = null }) { Text(stringResource(R.string.subs_cancel)) } },
        )
    }
}
