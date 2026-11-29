package io.github.gprot42.trupost.feature.settings

import android.app.Activity
import android.content.IntentSender
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.AutoReplies
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.ListRow
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.MorePermissionNeededException
import io.github.gprot42.trupost.core.sync.OtherFiltersException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Date
import java.util.TimeZone
import javax.inject.Inject

enum class AutoReplyError { NOT_SUPPORTED, SIGN_IN_AGAIN, OTHER_FILTERS, FAILED }

data class AutoReplyState(
    val loading: Boolean = true,
    val reply: AutoReply = AutoReply(enabled = false, subject = "", message = "", endsAtMillis = null),
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: AutoReplyError? = null,
    /** With [AutoReplyError.OTHER_FILTERS]: the name of the filters the server already runs. */
    val otherFilters: String? = null,
)

@HiltViewModel
class AutoReplyViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val autoReplies: AutoReplies,
) : ViewModel() {
    private val accountId =
        AccountId(checkNotNull(savedStateHandle.get<String>(AccountSettingsViewModel.ARG_ACCOUNT_ID)))
    private val _state = MutableStateFlow(AutoReplyState())
    val state = _state.asStateFlow()

    /** Gmail's "allow this app to change settings" screen, to launch. */
    private val _consent = Channel<IntentSender>(Channel.CONFLATED)
    val consent = _consent.receiveAsFlow()

    // Provider failures vary (network, HTTP, Play services) and all mean "try again"; each is logged.
    @Suppress("TooGenericExceptionCaught")
    private fun load() {
        viewModelScope.launch {
            _state.value = try {
                autoReplies.get(accountId)?.let { AutoReplyState(loading = false, reply = it) }
                    ?: AutoReplyState(loading = false, error = AutoReplyError.NOT_SUPPORTED)
            } catch (e: ReauthRequiredException) {
                MailLog.w(TAG, "out-of-office needs sign-in", e)
                AutoReplyState(loading = false, error = AutoReplyError.SIGN_IN_AGAIN)
            } catch (e: Exception) {
                MailLog.w(TAG, "could not read out-of-office", e)
                AutoReplyState(loading = false, error = AutoReplyError.FAILED)
            }
        }
    }

    init {
        load()
    }

    fun edit(change: AutoReply.() -> AutoReply) = _state.update { it.copy(reply = it.reply.change(), saved = false, error = null) }

    @Suppress("TooGenericExceptionCaught") // as in load()
    fun save() {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val error = try {
                autoReplies.set(accountId, _state.value.reply)
                null
            } catch (e: MorePermissionNeededException) {
                MailLog.i(TAG, "asking for permission to change Gmail settings")
                (e.resolution as? IntentSender)?.let { _consent.send(it) }
                _state.update { it.copy(saving = false) }
                return@launch
            } catch (e: ReauthRequiredException) {
                MailLog.w(TAG, "out-of-office needs sign-in", e)
                AutoReplyError.SIGN_IN_AGAIN
            } catch (e: OtherFiltersException) {
                MailLog.i(TAG, "server already runs other filters")
                _state.update { it.copy(saving = false, error = AutoReplyError.OTHER_FILTERS, otherFilters = e.name) }
                return@launch
            } catch (e: Exception) {
                MailLog.w(TAG, "could not save out-of-office", e)
                AutoReplyError.FAILED
            }
            _state.update { it.copy(saving = false, saved = error == null, error = error) }
        }
    }

    /** Back from Gmail's permission screen: try again if they allowed it. */
    fun onConsent(resultCode: Int) {
        if (resultCode == Activity.RESULT_OK) save()
    }

    private companion object {
        const val TAG = "AutoReply"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoReplyRoute(onBack: () -> Unit, viewModel: AutoReplyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.onConsent(it.resultCode)
    }
    LaunchedEffect(Unit) { viewModel.consent.collect { consent.launch(IntentSenderRequest.Builder(it).build()) } }
    var pickingDate by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.settings_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())) {
            LargeTitle(stringResource(R.string.autoreply_title), subtitle = stringResource(R.string.autoreply_subtitle))
            when {
                state.loading -> CircularProgressIndicator(Modifier.padding(Space.gutter))
                state.error == AutoReplyError.NOT_SUPPORTED -> Notice(stringResource(R.string.autoreply_not_supported))
                else -> AutoReplyForm(state, viewModel, onPickDate = { pickingDate = true })
            }
        }
    }
    if (pickingDate) {
        EndDateDialog(
            current = state.reply.endsAtMillis,
            onPick = { viewModel.edit { copy(endsAtMillis = it) }; pickingDate = false },
            onDismiss = { pickingDate = false },
        )
    }
}

@Composable
private fun AutoReplyForm(state: AutoReplyState, viewModel: AutoReplyViewModel, onPickDate: () -> Unit) {
    val context = LocalContext.current
    val reply = state.reply
    state.error?.let { error ->
        Notice(
            text = when (error) {
                AutoReplyError.SIGN_IN_AGAIN -> stringResource(R.string.autoreply_sign_in_again)
                AutoReplyError.OTHER_FILTERS -> stringResource(R.string.autoreply_other_filters, state.otherFilters.orEmpty())
                else -> stringResource(R.string.autoreply_failed)
            },
            tone = NoticeTone.Warning,
        )
    }
    if (state.saved) Notice(stringResource(if (reply.enabled) R.string.autoreply_saved_on else R.string.autoreply_saved_off))
    SwitchRow(
        title = stringResource(R.string.autoreply_toggle),
        subtitle = null,
        checked = reply.enabled,
        onChange = { on -> viewModel.edit { copy(enabled = on) } },
    )
    OutlinedTextField(
        value = reply.subject,
        onValueChange = { v -> viewModel.edit { copy(subject = v) } },
        label = { Text(stringResource(R.string.autoreply_subject)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.xs),
    )
    OutlinedTextField(
        value = reply.message,
        onValueChange = { v -> viewModel.edit { copy(message = v) } },
        label = { Text(stringResource(R.string.autoreply_message)) },
        minLines = 4,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.xs),
    )
    ListRow(
        title = stringResource(R.string.autoreply_until),
        subtitle = reply.endsAtMillis?.let { DateFormat.getLongDateFormat(context).format(Date(it)) } ?: stringResource(R.string.autoreply_until_off),
        trailing = if (reply.endsAtMillis != null) {
            { TextButton(onClick = { viewModel.edit { copy(endsAtMillis = null) } }) { Text(stringResource(R.string.autoreply_clear)) } }
        } else {
            null
        },
        onClick = onPickDate,
    )
    Button(
        onClick = viewModel::save,
        enabled = !state.saving && (!reply.enabled || reply.message.isNotBlank()),
        modifier = Modifier.fillMaxWidth().padding(Space.gutter),
    ) { Text(stringResource(if (state.saving) R.string.autoreply_saving else R.string.autoreply_save)) }
}

/** The reply stops at the end of the chosen day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EndDateDialog(current: Long?, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = current,
        selectableDates = object : androidx.compose.material3.SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= System.currentTimeMillis() - MillisPerDay
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { utcMidnight ->
                    // The picker gives UTC midnight of the chosen day; end of that day in the phone's time zone.
                    val local = utcMidnight - TimeZone.getDefault().getOffset(utcMidnight)
                    onPick(local + MillisPerDay - 1)
                }
            }) { Text(stringResource(R.string.settings_done)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    ) { DatePicker(state = picker) }
}

private const val MillisPerDay = 24 * 60 * 60 * 1000L
