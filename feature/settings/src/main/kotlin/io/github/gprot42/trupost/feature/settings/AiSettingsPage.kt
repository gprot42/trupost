package io.github.gprot42.trupost.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import io.github.gprot42.trupost.core.ai.AiConfig
import io.github.gprot42.trupost.core.ai.AiException
import io.github.gprot42.trupost.core.ai.AiProvider
import io.github.gprot42.trupost.core.ai.AiRepository
import io.github.gprot42.trupost.core.ai.GrokEffort
import io.github.gprot42.trupost.core.ai.MailAi
import io.github.gprot42.trupost.core.ai.TranslateLanguages
import io.github.gprot42.trupost.core.ai.XaiDeviceCode
import io.github.gprot42.trupost.core.ai.XaiPoll
import io.github.gprot42.trupost.core.ai.XaiSignIn
import io.github.gprot42.trupost.core.ai.XaiTokens
import io.github.gprot42.trupost.core.ai.aiMessage
import io.github.gprot42.trupost.core.ai.nameRes
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.TranslationCache
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The result of "Test connection": it worked, or why not. */
data class AiTest(val ok: Boolean, val message: String)

data class AiSettingsState(
    val config: AiConfig = AiConfig(),
    val testing: Boolean = false,
    val test: AiTest? = null,
    /** The provider's model list, once loaded; null until then (the picker still allows typing a name). */
    val models: List<String>? = null,
    val loadingModels: Boolean = false,
    /** A SuperGrok sign-in under way: the code to approve on x.ai. */
    val signIn: SuperGrokSignIn? = null,
    /** "Clear saved translations" was just tapped: the row says so. */
    val translationsCleared: Boolean = false,
)

data class SuperGrokSignIn(val userCode: String = "", val url: String = "", val error: String? = null)

@HiltViewModel
class AiSettingsViewModel @Inject constructor(
    private val repo: AiRepository,
    private val ai: MailAi,
    private val xai: XaiSignIn,
    private val translations: TranslationCache,
    @ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    private val extra = MutableStateFlow(AiSettingsState())
    val state = combine(repo.config, extra) { config, e -> e.copy(config = config) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AiSettingsState())

    fun setProvider(provider: AiProvider?) = viewModelScope.launch {
        repo.setProvider(provider)
        extra.value = AiSettingsState()
    }

    fun setKey(provider: AiProvider, key: String) = viewModelScope.launch {
        repo.setKey(provider, key)
        extra.value = AiSettingsState()
        if (key.isNotBlank()) test(provider)
    }

    private var signInJob: Job? = null

    /**
     * Signs in with a SuperGrok or SuperGrok Heavy subscription: gets a code, then waits while the user approves
     * it on x.ai in their browser. The password never passes through this app.
     */
    @Suppress("TooGenericExceptionCaught") // any failure is shown in the dialog
    fun startSuperGrokSignIn() {
        signInJob?.cancel()
        extra.update { it.copy(signIn = SuperGrokSignIn()) }
        signInJob = viewModelScope.launch {
            try {
                val code = xai.start()
                extra.update { it.copy(signIn = SuperGrokSignIn(code.userCode, code.verificationUrl)) }
                val tokens = awaitApproval(code)
                repo.saveXaiSignIn(tokens)
                extra.value = AiSettingsState()
                test(AiProvider.XAI)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MailLog.w(TAG, "SuperGrok sign-in failed", e)
                val why = (e as? SignInStopped)?.message ?: e.aiMessage(context.resources)
                extra.update { it.copy(signIn = (it.signIn ?: SuperGrokSignIn()).copy(error = why)) }
            }
        }
    }

    private suspend fun awaitApproval(code: XaiDeviceCode): XaiTokens {
        var gap = code.intervalSeconds * MILLIS
        val deadline = System.currentTimeMillis() + code.expiresInSeconds * MILLIS
        while (System.currentTimeMillis() < deadline) {
            delay(gap)
            when (val poll = xai.poll(code.deviceCode)) {
                is XaiPoll.Approved -> return poll.tokens
                is XaiPoll.Waiting -> if (poll.slowDown) gap = (gap + SLOW_DOWN_MS).coerceAtMost(MAX_GAP_MS)
                XaiPoll.Refused -> throw SignInStopped(context.getString(R.string.ai_supergrok_refused))
                XaiPoll.Expired -> break
            }
        }
        throw SignInStopped(context.getString(R.string.ai_supergrok_expired))
    }

    fun cancelSuperGrokSignIn() {
        signInJob?.cancel()
        extra.update { it.copy(signIn = null) }
    }

    fun signOutSuperGrok() = viewModelScope.launch {
        repo.signOutXai()
        extra.value = AiSettingsState()
    }

    fun setModel(provider: AiProvider, model: String) = viewModelScope.launch {
        repo.setModel(provider, model)
        extra.update { it.copy(test = null) }
    }

    fun setEffort(effort: GrokEffort) = viewModelScope.launch { repo.setEffort(effort) }

    fun setTranslateTo(code: String) = viewModelScope.launch { repo.setTranslateTo(code) }

    /** Forgets the translations kept on the phone; the next Translate asks the AI again. */
    fun clearTranslations() = viewModelScope.launch {
        translations.clear()
        extra.update { it.copy(translationsCleared = true) }
    }

    /** One tiny request ("reply OK"): proves the key and model work without sending any mail. */
    @Suppress("TooGenericExceptionCaught") // any failure is shown as the test result
    fun test(provider: AiProvider) {
        if (extra.value.testing) return
        extra.update { it.copy(testing = true, test = null) }
        viewModelScope.launch {
            val result = try {
                ai.test(provider)
                AiTest(ok = true, message = "")
            } catch (e: Exception) {
                MailLog.w(TAG, "AI test failed", e)
                AiTest(ok = false, message = e.aiMessage(context.resources))
            }
            extra.update { it.copy(testing = false, test = result) }
        }
    }

    @Suppress("TooGenericExceptionCaught") // the picker falls back to typing a name
    fun loadModels(provider: AiProvider) {
        extra.update { it.copy(loadingModels = true) }
        viewModelScope.launch {
            val list = try {
                ai.models(provider).sorted()
            } catch (e: AiException.BadKey) {
                extra.update { it.copy(test = AiTest(false, e.aiMessage(context.resources))) }
                emptyList()
            } catch (e: Exception) {
                MailLog.w(TAG, "model list failed", e)
                emptyList()
            }
            extra.update { it.copy(models = list, loadingModels = false) }
        }
    }

    private companion object {
        const val TAG = "AiSettings"
        const val MILLIS = 1000L
        const val SLOW_DOWN_MS = 2000L
        const val MAX_GAP_MS = 15_000L
    }
}

/** The sign-in ended without tokens (refused, or the code ran out); the message is shown as is. */
private class SignInStopped(message: String) : Exception(message)

private enum class AiDialog { KEY, MODEL, EFFORT, SIGN_OUT, TRANSLATE }

/** Settings → AI assistant: choose a provider, add your key, pick a model. Off until you turn it on. */
@Composable
internal fun AiSettingsPage(viewModel: AiSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<AiDialog?>(null) }
    val config = state.config
    val provider = config.provider

    GroupNote(stringResource(R.string.ai_intro))
    SettingsGroup(stringResource(R.string.ai_provider)) {
        row { ProviderRow(stringResource(R.string.ai_off), stringResource(R.string.ai_off_detail), provider == null) { viewModel.setProvider(null) } }
        AiProvider.entries.forEach { p ->
            row {
                val detail = when {
                    p == AiProvider.XAI && config.xaiAccount != null -> stringResource(R.string.ai_supergrok_short)
                    p in config.withKey -> stringResource(R.string.ai_key_saved)
                    else -> stringResource(R.string.ai_key_needed)
                }
                ProviderRow(stringResource(p.nameRes), stringResource(R.string.ai_by, p.company) + " · " + detail, provider == p) {
                    viewModel.setProvider(p)
                }
            }
        }
    }
    if (provider == null) return

    val hasKey = provider in config.withKey
    SettingsGroup(stringResource(provider.nameRes)) {
        row {
            SettingRow(
                title = stringResource(R.string.ai_key),
                subtitle = stringResource(
                    when {
                        hasKey -> R.string.ai_key_saved_detail
                        provider == AiProvider.XAI && config.xaiAccount != null -> R.string.ai_key_not_needed
                        else -> R.string.ai_key_missing_detail
                    },
                ),
                icon = MailIcons.Lock,
                onClick = { dialog = AiDialog.KEY },
            )
        }
        if (provider == AiProvider.XAI) {
            row { SuperGrokRow(config.xaiAccount, onSignIn = viewModel::startSuperGrokSignIn, onSignOut = { dialog = AiDialog.SIGN_OUT }) }
        }
        if (provider in config.usable) {
            row {
                SettingRow(
                    title = stringResource(R.string.ai_model),
                    subtitle = config.model(provider),
                    onClick = { viewModel.loadModels(provider); dialog = AiDialog.MODEL },
                )
            }
            if (provider == AiProvider.XAI) {
                row {
                    SettingRow(
                        title = stringResource(R.string.ai_effort),
                        subtitle = stringResource(config.effort.labelRes()) + ". " + stringResource(config.effort.detailRes()),
                        onClick = { dialog = AiDialog.EFFORT },
                    )
                }
            }
            row {
                SettingRow(
                    title = stringResource(R.string.ai_translate_to),
                    subtitle = TranslateLanguages.displayName(config.translateTo),
                    icon = MailIcons.Globe,
                    onClick = { dialog = AiDialog.TRANSLATE },
                )
            }
            row { ClearTranslationsRow(state.translationsCleared, viewModel::clearTranslations) }
            row { TestRow(state, onTest = { viewModel.test(provider) }) }
        }
    }
    GroupNote(stringResource(R.string.ai_what_is_sent, provider.company))

    AiDialogs(dialog, state, provider, viewModel, onClose = { dialog = null })
}

@Composable
private fun AiDialogs(dialog: AiDialog?, state: AiSettingsState, provider: AiProvider, viewModel: AiSettingsViewModel, onClose: () -> Unit) {
    val config = state.config
    val hasKey = provider in config.withKey
    state.signIn?.let { SuperGrokDialog(it, onCancel = viewModel::cancelSuperGrokSignIn, onRetry = viewModel::startSuperGrokSignIn) }
    when (dialog) {
        null -> Unit
        AiDialog.SIGN_OUT -> SignOutDialog(onSignOut = { viewModel.signOutSuperGrok(); onClose() }, onDismiss = { onClose() })
        AiDialog.KEY -> KeyDialog(provider, hasKey, onSave = { viewModel.setKey(provider, it); onClose() }, onDismiss = { onClose() })
        AiDialog.MODEL -> ModelDialog(state, provider, onPick = { viewModel.setModel(provider, it); onClose() }, onDismiss = { onClose() })
        AiDialog.EFFORT -> ChoiceDialog(
            title = stringResource(R.string.ai_effort),
            options = GrokEffort.entries.map { it to stringResource(it.labelRes()) + "\n" + stringResource(it.detailRes()) },
            selected = config.effort,
            onSelect = { viewModel.setEffort(it); onClose() },
            onDismiss = { onClose() },
        )
        AiDialog.TRANSLATE -> ChoiceDialog(
            title = stringResource(R.string.ai_translate_to),
            options = TranslateLanguages.CODES.map { it to TranslateLanguages.displayName(it) },
            selected = config.translateTo,
            onSelect = { viewModel.setTranslateTo(it); onClose() },
            onDismiss = { onClose() },
        )
    }
}

@Composable
private fun ProviderRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    SettingRow(
        title = title,
        subtitle = subtitle,
        trailing = if (selected) {
            { Icon(MailIcons.Check, stringResource(R.string.ai_selected), tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        onClick = onClick,
    )
}

@Composable
private fun ClearTranslationsRow(cleared: Boolean, onClear: () -> Unit) {
    SettingRow(
        title = stringResource(R.string.ai_translations_clear),
        subtitle = stringResource(if (cleared) R.string.ai_translations_cleared else R.string.ai_translations_clear_detail),
        onClick = onClear,
    )
}

@Composable
private fun TestRow(state: AiSettingsState, onTest: () -> Unit) {
    val test = state.test
    SettingRow(
        title = stringResource(R.string.ai_test),
        subtitle = when {
            state.testing -> stringResource(R.string.ai_testing)
            test == null -> stringResource(R.string.ai_test_detail)
            test.ok -> stringResource(R.string.ai_test_ok)
            else -> test.message
        },
        titleColor = if (test?.ok == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        trailing = when {
            state.testing -> { { CircularProgressIndicator(Modifier.heightIn(max = 20.dp), strokeWidth = 2.dp) } }
            test?.ok == true -> { { Icon(MailIcons.Check, null, tint = MaterialTheme.colorScheme.primary) } }
            else -> null
        },
        enabled = !state.testing,
        onClick = onTest,
    )
}

@Composable
private fun SuperGrokRow(account: String?, onSignIn: () -> Unit, onSignOut: () -> Unit) {
    val active = account != null
    SettingRow(
        // Signed in: the row says so in the accent colour with a tick, so it can't be mistaken for an offer to sign in.
        title = stringResource(if (active) R.string.ai_supergrok_active else R.string.ai_supergrok),
        subtitle = when {
            account == null -> stringResource(R.string.ai_supergrok_detail)
            account.isEmpty() -> stringResource(R.string.ai_supergrok_signed_in)
            else -> stringResource(R.string.ai_supergrok_signed_in_as, account)
        },
        icon = if (active) MailIcons.ShieldCheck else MailIcons.Person,
        titleColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        trailing = if (active) {
            { Icon(MailIcons.Check, null, tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        onClick = if (active) onSignOut else onSignIn,
    )
}

@Composable
private fun SignOutDialog(onSignOut: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_supergrok_sign_out_title)) },
        text = { Text(stringResource(R.string.ai_supergrok_sign_out_body)) },
        confirmButton = { TextButton(onClick = onSignOut) { Text(stringResource(R.string.ai_supergrok_sign_out)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    )
}

/** The code to approve on x.ai, a button that opens the page, and a spinner until xAI says it's approved. */
@Composable
private fun SuperGrokDialog(signIn: SuperGrokSignIn, onCancel: () -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {}, // closing by accident would throw the code away; Cancel is explicit
        title = { Text(stringResource(R.string.ai_supergrok_title)) },
        text = {
            Column {
                when {
                    signIn.error != null -> Text(signIn.error, color = MaterialTheme.colorScheme.error)
                    signIn.userCode.isEmpty() -> CircularProgressIndicator(Modifier.padding(Space.l))
                    else -> {
                        Text(stringResource(R.string.ai_supergrok_steps))
                        SelectionContainer {
                            Text(
                                signIn.userCode,
                                style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.padding(vertical = Space.m),
                            )
                        }
                        TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(signIn.url))) } }) {
                            Text(stringResource(R.string.ai_supergrok_open))
                        }
                        Text(
                            stringResource(R.string.ai_supergrok_waiting),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = Space.s),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (signIn.error != null) TextButton(onClick = onRetry) { Text(stringResource(R.string.ai_supergrok_retry)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.account_cancel)) } },
    )
}

/** Paste a key. The field never shows the saved key; saving an empty field removes it. */
@Composable
private fun KeyDialog(provider: AiProvider, hasKey: Boolean, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf("") }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_key_title, stringResource(provider.nameRes))) },
        text = {
            Column {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(stringResource(R.string.ai_key)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.ai_key_stored),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Space.s),
                )
                TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(provider.keyUrl))) } }) {
                    Text(stringResource(R.string.ai_key_get, provider.keyUrl.removePrefix("https://")))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = key.isNotBlank() || hasKey, onClick = { onSave(key) }) {
                Text(stringResource(if (key.isBlank() && hasKey) R.string.ai_key_remove else R.string.ai_key_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    )
}

/** The provider's own list, filterable, with the option to type a model name it doesn't list. */
@Composable
private fun ModelDialog(state: AiSettingsState, provider: AiProvider, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    val current = state.config.model(provider)
    val shown = state.models.orEmpty().filter { typed.isBlank() || it.contains(typed.trim(), ignoreCase = true) }.take(MaxModelsShown)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_model)) },
        text = {
            Column {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(stringResource(R.string.ai_model_filter)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.loadingModels) CircularProgressIndicator(Modifier.padding(Space.l))
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    shown.forEach { model ->
                        SettingRow(
                            title = model,
                            trailing = if (model == current) {
                                { Icon(MailIcons.Check, null, tint = MaterialTheme.colorScheme.primary) }
                            } else {
                                null
                            },
                            onClick = { onPick(model) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = typed.isNotBlank(), onClick = { onPick(typed) }) { Text(stringResource(R.string.ai_model_use_typed)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    )
}

private fun GrokEffort.labelRes() = when (this) {
    GrokEffort.FAST -> R.string.ai_effort_fast
    GrokEffort.AUTO -> R.string.ai_effort_auto
    GrokEffort.EXPERT -> R.string.ai_effort_expert
    GrokEffort.HEAVY -> R.string.ai_effort_heavy
}

private fun GrokEffort.detailRes() = when (this) {
    GrokEffort.FAST -> R.string.ai_effort_fast_detail
    GrokEffort.AUTO -> R.string.ai_effort_auto_detail
    GrokEffort.EXPERT -> R.string.ai_effort_expert_detail
    GrokEffort.HEAVY -> R.string.ai_effort_heavy_detail
}

private const val MaxModelsShown = 60
