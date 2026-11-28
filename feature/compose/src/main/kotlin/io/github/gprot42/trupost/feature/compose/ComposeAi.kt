package io.github.gprot42.trupost.feature.compose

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.ai.AiProvider
import io.github.gprot42.trupost.core.ai.AiRepository
import io.github.gprot42.trupost.core.ai.DraftText
import io.github.gprot42.trupost.core.ai.MailAi
import io.github.gprot42.trupost.core.ai.RewriteStyle
import io.github.gprot42.trupost.core.ai.aiMessage
import io.github.gprot42.trupost.core.ai.nameRes
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.designsystem.component.ConfirmDialog
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import io.github.gprot42.trupost.core.ai.R as AiR

/** What the writing sheet can be asked to do with the draft. */
sealed interface WriteAsk {
    /** Write the message from a short instruction ("say yes, suggest Tuesday"). */
    data class Draft(val instruction: String) : WriteAsk
    data class Rewrite(val style: RewriteStyle) : WriteAsk
}

data class ComposeAiState(
    /** Set once a provider is chosen and has a key; the "Write with AI" entry is hidden otherwise. */
    val provider: AiProvider? = null,
    val busy: Boolean = false,
    /** The model's text, shown for approval. Nothing enters the draft until "Use this". */
    val proposal: String? = null,
    val error: String? = null,
    val awaitingConsent: Boolean = false,
)

@HiltViewModel
class ComposeAiViewModel @Inject constructor(
    private val ai: MailAi,
    private val repo: AiRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val local = MutableStateFlow(ComposeAiState())
    private var running: Job? = null
    private var pending: (suspend () -> String)? = null

    val state = combine(ai.config, local) { config, s -> s.copy(provider = config.provider.takeIf { config.ready }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ComposeAiState())

    /** [body] is the whole draft; only the user's own part is rewritten, and a quoted message is context for a reply. */
    fun ask(what: WriteAsk, body: String, senderName: String?) {
        val work: suspend () -> String = {
            when (what) {
                is WriteAsk.Draft -> ai.draft(what.instruction, body, senderName)
                is WriteAsk.Rewrite -> ai.rewrite(DraftText.own(body), what.style)
            }
        }
        viewModelScope.launch {
            val config = repo.current()
            val provider = config.provider ?: return@launch
            if (provider in config.consented) {
                run(work)
            } else {
                pending = work
                local.update { it.copy(awaitingConsent = true) }
            }
        }
    }

    fun consent(agreed: Boolean) {
        val work = pending
        pending = null
        local.update { it.copy(awaitingConsent = false) }
        if (!agreed || work == null) return
        viewModelScope.launch {
            repo.current().provider?.let { repo.setConsented(it) }
            run(work)
        }
    }

    /** Closing the sheet, using the text or discarding it. */
    fun reset() {
        running?.cancel()
        local.value = ComposeAiState()
    }

    @Suppress("TooGenericExceptionCaught") // every failure is shown in the sheet with what to do
    private fun run(work: suspend () -> String) {
        running?.cancel()
        local.update { it.copy(busy = true, proposal = null, error = null) }
        running = viewModelScope.launch {
            try {
                val text = work()
                local.update { it.copy(busy = false, proposal = text) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MailLog.w(TAG, "AI writing failed", e)
                local.update { it.copy(busy = false, error = e.aiMessage(context.resources)) }
            }
        }
    }

    private companion object {
        const val TAG = "ComposeAi"
    }
}

/**
 * Write with AI: describe the message, or rewrite what's already written. The result is shown first;
 * "Use this" puts it in the draft above the signature and any quoted text. Nothing is ever sent from here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposeAiSheet(
    state: ComposeAiState,
    hasOwnText: Boolean,
    onAsk: (WriteAsk) -> Unit,
    onConsent: (Boolean) -> Unit,
    onUse: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val provider = state.provider ?: return
    var instruction by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(MailIcons.Sparkle, null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.compose_ai_title, stringResource(provider.nameRes)),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = Space.s),
                )
            }
            OutlinedTextField(
                value = instruction,
                onValueChange = { instruction = it },
                label = { Text(stringResource(R.string.compose_ai_instruction)) },
                placeholder = { Text(stringResource(R.string.compose_ai_instruction_hint)) },
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().padding(top = Space.m),
            )
            Button(
                onClick = { onAsk(WriteAsk.Draft(instruction)) },
                enabled = instruction.isNotBlank() && !state.busy,
                modifier = Modifier.padding(top = Space.s),
            ) { Text(stringResource(R.string.compose_ai_draft)) }

            if (hasOwnText) RewriteChips(enabled = !state.busy, onAsk = onAsk)
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Space.m))
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Space.m))
            }
            state.proposal?.let { text -> Proposal(text, onUse = { onUse(text) }, onDiscard = onDismiss) }
        }
    }
    if (state.awaitingConsent) {
        ConfirmDialog(
            title = stringResource(AiR.string.ai_consent_title, provider.company),
            body = stringResource(AiR.string.ai_consent_body, provider.company),
            confirmLabel = stringResource(AiR.string.ai_consent_ok),
            cancelLabel = stringResource(AiR.string.ai_consent_cancel),
            onResult = onConsent,
        )
    }
}

@Composable
private fun RewriteChips(enabled: Boolean, onAsk: (WriteAsk) -> Unit) {
    Text(
        stringResource(R.string.compose_ai_rewrite),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Space.l),
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        RewriteStyle.entries.forEach { style ->
            AssistChip(onClick = { onAsk(WriteAsk.Rewrite(style)) }, enabled = enabled, label = { Text(stringResource(style.labelRes())) })
        }
    }
}

@Composable
private fun Proposal(text: String, onUse: () -> Unit, onDiscard: () -> Unit) {
    Column(Modifier.padding(top = Space.m)) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        )
        Row(Modifier.fillMaxWidth().padding(top = Space.s), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.compose_ai_check),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.compose_ai_discard)) }
            Button(onClick = onUse) { Text(stringResource(R.string.compose_ai_use)) }
        }
    }
}

private fun RewriteStyle.labelRes() = when (this) {
    RewriteStyle.SHORTER -> R.string.compose_ai_shorter
    RewriteStyle.FRIENDLIER -> R.string.compose_ai_friendlier
    RewriteStyle.MORE_FORMAL -> R.string.compose_ai_formal
    RewriteStyle.FIX_GRAMMAR -> R.string.compose_ai_grammar
}
