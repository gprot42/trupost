package com.example.mail.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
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
import com.example.mail.core.ai.AiConfig
import com.example.mail.core.ai.AiException
import com.example.mail.core.ai.AiProvider
import com.example.mail.core.ai.AiRepository
import com.example.mail.core.ai.GrokEffort
import com.example.mail.core.ai.MailAi
import com.example.mail.core.ai.aiMessage
import com.example.mail.core.ai.nameRes
import com.example.mail.core.common.MailLog
import com.example.mail.core.designsystem.icon.MailIcons
import com.example.mail.core.designsystem.theme.Space
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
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
)

@HiltViewModel
class AiSettingsViewModel @Inject constructor(
    private val repo: AiRepository,
    private val ai: MailAi,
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

    fun setModel(provider: AiProvider, model: String) = viewModelScope.launch {
        repo.setModel(provider, model)
        extra.update { it.copy(test = null) }
    }

    fun setEffort(effort: GrokEffort) = viewModelScope.launch { repo.setEffort(effort) }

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
    }
}

private enum class AiDialog { KEY, MODEL, EFFORT }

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
                val detail = stringResource(if (p in config.withKey) R.string.ai_key_saved else R.string.ai_key_needed)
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
                subtitle = stringResource(if (hasKey) R.string.ai_key_saved_detail else R.string.ai_key_missing_detail),
                icon = MailIcons.Lock,
                onClick = { dialog = AiDialog.KEY },
            )
        }
        if (hasKey) {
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
            row { TestRow(state, onTest = { viewModel.test(provider) }) }
        }
    }
    GroupNote(stringResource(R.string.ai_what_is_sent, provider.company))

    when (dialog) {
        null -> Unit
        AiDialog.KEY -> KeyDialog(provider, hasKey, onSave = { viewModel.setKey(provider, it); dialog = null }, onDismiss = { dialog = null })
        AiDialog.MODEL -> ModelDialog(state, provider, onPick = { viewModel.setModel(provider, it); dialog = null }, onDismiss = { dialog = null })
        AiDialog.EFFORT -> ChoiceDialog(
            title = stringResource(R.string.ai_effort),
            options = GrokEffort.entries.map { it to stringResource(it.labelRes()) + "\n" + stringResource(it.detailRes()) },
            selected = config.effort,
            onSelect = { viewModel.setEffort(it); dialog = null },
            onDismiss = { dialog = null },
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
