package io.github.gprot42.trupost.feature.thread

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.ai.AiProvider
import io.github.gprot42.trupost.core.ai.R as AiR
import io.github.gprot42.trupost.core.designsystem.component.ConfirmDialog
import io.github.gprot42.trupost.core.ai.AiRepository
import io.github.gprot42.trupost.core.ai.MailAi
import io.github.gprot42.trupost.core.ai.TranslateLanguages
import io.github.gprot42.trupost.core.ai.aiMessage
import io.github.gprot42.trupost.core.ai.nameRes
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.SyncTiming
import io.github.gprot42.trupost.core.data.TranslationCache
import io.github.gprot42.trupost.core.data.MailRepository
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.ThreadId
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the AI sheet can be asked. */
sealed interface AiAsk {
    data object Summarise : AiAsk
    data object ActionItems : AiAsk

    /** Into the language chosen in Settings; the answer is shown in the AI sheet. */
    data object Translate : AiAsk

    /** The same, with the translation shown in the conversation itself, under the subject. */
    data object TranslateHere : AiAsk
    data class Question(val text: String) : AiAsk
}

data class ThreadAiState(
    /** A provider is chosen and has a key; otherwise the AI entry isn't shown at all. */
    val provider: AiProvider? = null,
    val busy: Boolean = false,
    val answer: String? = null,
    val error: String? = null,
    /** Waiting for "yes, send this conversation to the provider" (asked once per provider). */
    val awaitingConsent: AiAsk? = null,
    /** The language "Translate" turns the conversation into (a code; English unless changed in Settings). */
    val translateTo: String = TranslateLanguages.DEFAULT,
    /** The newest message is in this language (a tag), which isn't [translateTo]: Translate is offered above it. */
    val foreignLanguage: String? = null,
    /** The translation shown in the conversation, once asked for; with [translating] and [translationError]. */
    val translation: String? = null,
    val translating: Boolean = false,
    val translationError: String? = null,
)

@HiltViewModel
class ThreadAiViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val mail: MailRepository,
    private val ai: MailAi,
    private val repo: AiRepository,
    private val translations: TranslationCache,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val threadId = ThreadId(checkNotNull(savedStateHandle.get<String>(ThreadViewModel.ARG_THREAD_ID)))
    private val local = MutableStateFlow(ThreadAiState())
    private var running: Job? = null
    private var translatingJob: Job? = null

    /** Worked out on the phone, and only while the AI is set up: without it there is nothing to translate with. */
    private val foreign = combine(ai.config, mail.observeThread(threadId)) { config, messages ->
        if (!config.ready) return@combine null
        LanguageGuess.detect(context, LanguageGuess.sample(messages))?.takeIf { LanguageGuess.differs(it, config.translateTo) }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    val state = combine(ai.config, local, foreign) { config, s, language ->
        s.copy(provider = config.provider.takeIf { config.ready }, translateTo = config.translateTo, foreignLanguage = language)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThreadAiState())

    fun ask(what: AiAsk) {
        viewModelScope.launch {
            val config = repo.current()
            val provider = config.provider ?: return@launch
            if (provider !in config.consented) {
                local.update { it.copy(awaitingConsent = what) }
            } else {
                run(what)
            }
        }
    }

    fun consent(agreed: Boolean) {
        val pending = local.value.awaitingConsent ?: return
        local.update { it.copy(awaitingConsent = null) }
        if (!agreed) return
        viewModelScope.launch {
            repo.current().provider?.let { repo.setConsented(it) }
            run(pending)
        }
    }

    /** Leaving the sheet stops waiting for an answer. */
    fun cancel() {
        running?.cancel()
        local.update { it.copy(busy = false) }
    }

    fun hideTranslation() {
        translatingJob?.cancel()
        local.update { it.copy(translation = null, translating = false, translationError = null) }
    }

    /** Translates into the conversation itself. Its own job, so closing the AI sheet doesn't stop it. */
    @Suppress("TooGenericExceptionCaught") // every failure is shown under the subject with what to do
    private fun translateHere() {
        translatingJob?.cancel()
        local.update { it.copy(translating = true, translation = null, translationError = null) }
        translatingJob = viewModelScope.launch {
            try {
                runCatching { mail.ensureBodies(threadId) }
                val messages = mail.observeThread(threadId).first()
                val language = repo.current().translateTo
                // Translated before: shown at once, and nothing is sent.
                val text = translations.get(messages, language) ?: translateNow(messages).also { translations.put(messages, language, it) }
                local.update { it.copy(translating = false, translation = text) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                MailLog.w(TAG, "translation failed", e)
                SyncTiming.note("translate failed ${e.javaClass.simpleName}")
                local.update { it.copy(translating = false, translation = null, translationError = e.aiMessage(context.resources)) }
            }
        }
    }

    /** Asks the AI, showing the translation as it is written; logs how long the first words and the whole took. */
    private suspend fun translateNow(messages: List<MessageDetail>): String {
        val start = System.currentTimeMillis()
        var first = 0L
        val job = currentCoroutineContext().job
        val text = ai.translate(messages) { soFar ->
            if (first == 0L) first = System.currentTimeMillis() - start
            // Words still arriving after "Hide" must not bring it back.
            local.update { if (job.isActive) it.copy(translation = soFar) else it }
        }
        SyncTiming.note("translate first=${first}ms total=${System.currentTimeMillis() - start}ms chars=${text.length}")
        return text
    }

    @Suppress("TooGenericExceptionCaught") // every failure is shown in the sheet with what to do
    private fun run(what: AiAsk) {
        if (what == AiAsk.TranslateHere) return translateHere()
        running?.cancel()
        local.update { it.copy(busy = true, answer = null, error = null) }
        running = viewModelScope.launch {
            try {
                runCatching { mail.ensureBodies(threadId) }
                val messages: List<MessageDetail> = mail.observeThread(threadId).first()
                val answer = when (what) {
                    AiAsk.Summarise -> ai.summarise(messages)
                    AiAsk.ActionItems -> ai.actionItems(messages)
                    AiAsk.Translate, AiAsk.TranslateHere -> ai.translate(messages)
                    is AiAsk.Question -> ai.answer(messages, what.text)
                }
                local.update { it.copy(busy = false, answer = answer) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                MailLog.w(TAG, "AI request failed", e)
                local.update { it.copy(busy = false, error = e.aiMessage(context.resources)) }
            }
        }
    }

    private companion object {
        const val TAG = "ThreadAi"
    }
}

/** The AI sheet for a conversation: two one-tap asks, a question box, and the answer (selectable, copyable). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadAiSheet(state: ThreadAiState, onAsk: (AiAsk) -> Unit, onConsent: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val provider = state.provider ?: return
    var question by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(MailIcons.Sparkle, null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.thread_ai_title, stringResource(provider.nameRes)),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = Space.s),
                )
            }
            Row(Modifier.padding(top = Space.m).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                AssistChip(onClick = { onAsk(AiAsk.Summarise) }, enabled = !state.busy, label = { Text(stringResource(R.string.thread_ai_summarise)) })
                AssistChip(onClick = { onAsk(AiAsk.ActionItems) }, enabled = !state.busy, label = { Text(stringResource(R.string.thread_ai_actions)) })
                AssistChip(
                    onClick = { onAsk(AiAsk.Translate) },
                    enabled = !state.busy,
                    label = { Text(stringResource(R.string.thread_ai_translate, TranslateLanguages.displayName(state.translateTo))) },
                )
            }
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text(stringResource(R.string.thread_ai_question)) },
                trailingIcon = {
                    IconButton(enabled = question.isNotBlank() && !state.busy, onClick = { onAsk(AiAsk.Question(question)) }) {
                        Icon(MailIcons.Send, stringResource(R.string.thread_ai_ask))
                    }
                },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().padding(top = Space.s),
            )
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Space.m))
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Space.m))
            }
            state.answer?.let { answer ->
                SelectionContainer(Modifier.padding(top = Space.m).weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text(answer, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.thread_ai_check),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { copy(context, answer) }) { Text(stringResource(R.string.thread_ai_copy)) }
                }
            }
        }
    }
    if (state.awaitingConsent != null) AiConsentDialog(provider, onConsent)
}

/** The once-only "send this to the provider?" question, for an AI action started outside the sheet. */
@Composable
fun ThreadAiConsent(state: ThreadAiState, onConsent: (Boolean) -> Unit) {
    val provider = state.provider ?: return
    if (state.awaitingConsent != null) AiConsentDialog(provider, onConsent)
}

/** Asked once per provider, before the first conversation is sent to it. */
@Composable
private fun AiConsentDialog(provider: AiProvider, onConsent: (Boolean) -> Unit) {
    ConfirmDialog(
        title = stringResource(AiR.string.ai_consent_title, provider.company),
        body = stringResource(AiR.string.ai_consent_body, provider.company),
        confirmLabel = stringResource(AiR.string.ai_consent_ok),
        cancelLabel = stringResource(AiR.string.ai_consent_cancel),
        onResult = onConsent,
    )
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("AI answer", text))
}
