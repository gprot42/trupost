package io.github.gprot42.trupost.feature.settings

import android.app.Activity
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.AccountRepository
import io.github.gprot42.trupost.core.data.ServerBlockResult
import io.github.gprot42.trupost.core.data.ServerBlockStatus
import io.github.gprot42.trupost.core.data.ServerBlocklist
import io.github.gprot42.trupost.core.model.Account
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ServerBlocksViewModel @Inject constructor(
    private val blocklist: ServerBlocklist,
    accounts: AccountRepository,
) : ViewModel() {
    /** The accounts whose server was asked to block, with how that went. */
    val rows: StateFlow<List<Pair<Account, ServerBlockStatus>>> = combine(accounts.accounts, blocklist.status) { all, status ->
        // Accounts whose server can't block aren't listed: the note under the group says which kinds those are.
        all.mapNotNull { a -> status[a.id.value]?.takeIf { it != ServerBlockStatus.UNSUPPORTED }?.let { a to it } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Gmail's "allow this app to change filters" screen, to launch. */
    private val _consent = Channel<Pair<Account, IntentSender>>(Channel.CONFLATED)
    val consent = _consent.receiveAsFlow()

    fun tryNow(account: Account) = viewModelScope.launch {
        val result = blocklist.syncNow(account)
        if (result is ServerBlockResult.NeedsPermission) (result.resolution as? IntentSender)?.let { _consent.send(account to it) }
    }
}

/**
 * Under Blocked senders: where they are blocked on the server too, so other apps and the web keep them out, and a
 * way to give Gmail the permission it needs for that.
 */
@Composable
internal fun ServerBlocksGroup(anyBlocked: Boolean, viewModel: ServerBlocksViewModel = hiltViewModel()) {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf<Account?>(null) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val account = asking
        asking = null
        if (result.resultCode == Activity.RESULT_OK && account != null) viewModel.tryNow(account)
    }
    LaunchedEffect(Unit) {
        viewModel.consent.collect { (account, sender) ->
            asking = account
            consent.launch(IntentSenderRequest.Builder(sender).build())
        }
    }
    if (!anyBlocked && rows.none { it.second == ServerBlockStatus.ON }) return
    val allow = stringResource(R.string.server_blocks_allow)
    val retry = stringResource(R.string.server_blocks_retry)
    val labels = mapOf(
        ServerBlockStatus.ON to stringResource(R.string.server_blocks_on),
        ServerBlockStatus.NEEDS_PERMISSION to stringResource(R.string.server_blocks_permission),
        ServerBlockStatus.SIGN_IN_AGAIN to stringResource(R.string.server_blocks_sign_in),
        ServerBlockStatus.FAILED to stringResource(R.string.server_blocks_failed),
        ServerBlockStatus.UNSUPPORTED to "",
    )
    SettingsGroup(stringResource(R.string.server_blocks_title), footer = stringResource(R.string.server_blocks_footer)) {
        rows.forEach { (account, status) ->
            row {
                SettingRow(
                    title = account.email,
                    subtitle = labels.getValue(status),
                    trailing = when (status) {
                        ServerBlockStatus.NEEDS_PERMISSION -> ({ TextButton(onClick = { viewModel.tryNow(account) }) { Text(allow) } })
                        ServerBlockStatus.FAILED -> ({ TextButton(onClick = { viewModel.tryNow(account) }) { Text(retry) } })
                        else -> null
                    },
                )
            }
        }
    }
}
