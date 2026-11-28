package io.github.gprot42.trupost.core.data

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** One message of a conversation, reduced to what a reply model needs. */
data class ChatTurn(val text: String, val fromMe: Boolean, val atMillis: Long, val sender: String)

/**
 * Suggests short replies, on the phone; nothing is sent anywhere. The only implementation uses Google's ML Kit,
 * which is closed source, so it is in the Play build only (proprietary/google). Without it, the setting is hidden.
 */
fun interface SmartReplySource {
    suspend fun suggest(turns: List<ChatTurn>): List<String>
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SmartReplySourceModule {
    @BindsOptionalOf
    abstract fun source(): SmartReplySource
}
