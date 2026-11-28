package io.github.gprot42.trupost.proprietary.google

import android.content.Context
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.google.mlkit.nl.smartreply.SmartReply
import com.google.mlkit.nl.smartreply.SmartReplySuggestionResult
import com.google.mlkit.nl.smartreply.TextMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.data.ChatTurn
import io.github.gprot42.trupost.core.data.SmartReplySource
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Suggested replies with Google's on-device ML Kit model. Nothing is sent anywhere. */
@Singleton
class MlKitSmartReplies @Inject constructor(@ApplicationContext private val context: Context) : SmartReplySource {
    // ML Kit's auto-start provider is removed from the manifest, so it's initialised here, on first use only.
    private val client by lazy {
        MlKitContext.initializeIfNeeded(context)
        SmartReply.getClient()
    }

    override suspend fun suggest(turns: List<ChatTurn>): List<String> {
        val history = turns.map {
            if (it.fromMe) {
                TextMessage.createForLocalUser(it.text, it.atMillis)
            } else {
                TextMessage.createForRemoteUser(it.text, it.atMillis, it.sender)
            }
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
