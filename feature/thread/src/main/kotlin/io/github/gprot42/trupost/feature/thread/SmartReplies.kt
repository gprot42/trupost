package io.github.gprot42.trupost.feature.thread

import android.content.Context
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import com.google.mlkit.common.sdkinternal.MlKitContext
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.ThreadSummary
import com.google.mlkit.nl.smartreply.SmartReply
import com.google.mlkit.nl.smartreply.SmartReplySuggestionResult
import com.google.mlkit.nl.smartreply.TextMessage
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** One message of a conversation, reduced to what a reply model needs. */
data class ChatTurn(val text: String, val fromMe: Boolean, val atMillis: Long, val sender: String)

/** Suggests short replies. Runs on the phone; nothing is sent anywhere. */
fun interface SmartReplySource {
    suspend fun suggest(turns: List<ChatTurn>): List<String>
}

@Singleton
class MlKitSmartReplies @Inject constructor(@ApplicationContext private val context: Context) : SmartReplySource {
    // ML Kit's auto-start provider is removed from the manifest, so it's initialised here, on first use only.
    private val client by lazy {
        MlKitContext.initializeIfNeeded(context)
        SmartReply.getClient()
    }

    override suspend fun suggest(turns: List<ChatTurn>): List<String> {
        val history = turns.map {
            if (it.fromMe) TextMessage.createForLocalUser(it.text, it.atMillis)
            else TextMessage.createForRemoteUser(it.text, it.atMillis, it.sender)
        }
        return suspendCancellableCoroutine { cont ->
            client.suggestReplies(history)
                .addOnSuccessListener { r ->
                    cont.resume(if (r.status == SmartReplySuggestionResult.STATUS_SUCCESS) r.suggestions.map { it.text } else emptyList())
                }
                .addOnFailureListener { cont.resume(emptyList()) }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SmartReplyModule {
    @Binds abstract fun source(impl: MlKitSmartReplies): SmartReplySource
}

object SmartReplyInput {
    private const val MAX_TURNS = 5
    private const val MAX_CHARS = 400

    /**
     * The conversation to suggest replies for, or null when suggestions don't fit: the newest message is
     * yours, from a newsletter or automated sender, or has no readable text yet.
     */
    fun turns(messages: List<MessageDetail>, ownAddresses: Set<String>): List<ChatTurn>? {
        val latest = messages.lastOrNull() ?: return null
        val from = latest.summary.from.address.lowercase()
        if (from in ownAddresses) return null
        if (latest.summary.listUnsubscribe != null || ThreadSummary.isAutomated(from)) return null
        val turns = messages.takeLast(MAX_TURNS).mapNotNull { m ->
            val text = newText(m)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ChatTurn(text, m.summary.from.address.lowercase() in ownAddresses, m.summary.receivedAt.toEpochMilli(), m.summary.from.address.lowercase())
        }
        return turns.takeIf { it.lastOrNull()?.fromMe == false }
    }

    /** The part of a message its author wrote: no quoted history, no signature, kept short. */
    internal fun newText(m: MessageDetail): String? {
        val body = m.body ?: return null
        val full = body.plainText?.takeIf { it.isNotBlank() } ?: body.html?.let(HtmlSanitizer::toPlainText) ?: return null
        val kept = mutableListOf<String>()
        for (line in full.lines()) {
            val t = line.trim()
            if (t == "--" || t == "-- " || t.startsWith(">")) break
            if (QUOTE_HEADER.containsMatchIn(t)) break
            kept += t
        }
        return kept.joinToString(" ").replace(Regex("\\s+"), " ").trim().take(MAX_CHARS)
    }

    private val QUOTE_HEADER = Regex("""^(On .+ wrote:|-+ ?Original Message ?-+|From: .+)$""", RegexOption.IGNORE_CASE)
}
