package com.example.mail.core.data

import com.example.mail.core.assistant.Assistant
import com.example.mail.core.assistant.AssistantInput
import com.example.mail.core.assistant.Kind
import com.example.mail.core.database.dao.AssistantDao
import com.example.mail.core.database.entity.AssistantItemEntity
import com.example.mail.core.database.entity.AssistantProcessedEntity
import com.example.mail.core.database.entity.AssistantSuppressionEntity
import com.example.mail.core.model.ThreadId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** A card the UI can show. */
data class AssistantCard(
    val id: String,
    val kind: Kind,
    val title: String,
    val detail: String,
    val eventAt: Instant?,
    val reference: String?,
    val url: String?,
    val reason: String,
    val fromStructuredData: Boolean,
    val threadId: ThreadId,
    val fromAddress: String,
)

/**
 * Runs the on-device extractors over cached message bodies (once per message) and serves the
 * results. Nothing leaves the phone: no server, no model download, no third-party API.
 */
@Singleton
class AssistantRepository @Inject constructor(private val dao: AssistantDao) {

    /** Analyses every cached body not seen before. Returns how many items were found. */
    suspend fun processPending(): Int = withContext(Dispatchers.Default) {
        var found = 0
        val suppressed = dao.suppressions().toSet()
        while (true) {
            val batch = dao.pending(BATCH)
            if (batch.isEmpty()) break
            val items = batch.flatMap { row ->
                val m = row.message
                val input = AssistantInput(m.subject, m.fromAddress, m.fromName, Instant.ofEpochMilli(m.receivedAtMillis), row.html, row.plainText)
                runCatching { Assistant.analyze(input) }.getOrDefault(emptyList())
                    .filter { "${m.fromAddress.lowercase()}|${it.kind.name}" !in suppressed }
                    .map { f ->
                        AssistantItemEntity(
                            id = "${m.id}|${f.kind}|${f.reference ?: f.title}",
                            messageId = m.id, threadId = m.threadId, accountId = m.accountId,
                            fromAddress = m.fromAddress.lowercase(), kind = f.kind.name, title = f.title, detail = f.detail,
                            eventAtMillis = f.eventAt?.toEpochMilli(), reference = f.reference, amount = f.amount, url = f.url,
                            source = f.source.name, reason = f.reason, createdAtMillis = m.receivedAtMillis,
                        )
                    }
            }
            val now = System.currentTimeMillis()
            dao.saveResults(items, batch.map { AssistantProcessedEntity(it.message.id, now) })
            found += items.size
            if (batch.size < BATCH) break
        }
        found
    }

    fun observeToday(now: Long = System.currentTimeMillis()): Flow<List<AssistantCard>> =
        dao.observeToday(now, TODAY_HORIZON_MS).map { rows -> rows.map { it.toCard() } }

    fun observe(kinds: Set<Kind>): Flow<List<AssistantCard>> =
        dao.observeKinds(kinds.map { it.name }).map { rows -> rows.map { it.toCard() } }

    fun observeThread(threadId: ThreadId): Flow<List<AssistantCard>> =
        dao.observeThread(threadId.value).map { rows -> rows.map { it.toCard() } }

    /** Hide one card. */
    suspend fun hide(card: AssistantCard) = dao.dismiss(card.id)

    /** "Not correct": hide it, and stop finding this kind of item in mail from this sender. */
    suspend fun notCorrect(card: AssistantCard) {
        dao.suppress(AssistantSuppressionEntity(card.fromAddress, card.kind.name))
        dao.dismissAllFrom(card.fromAddress, card.kind.name)
    }

    private fun AssistantItemEntity.toCard() = AssistantCard(
        id = id,
        kind = runCatching { Kind.valueOf(kind) }.getOrDefault(Kind.RECEIPT),
        title = title,
        detail = detail,
        eventAt = eventAtMillis?.let(Instant::ofEpochMilli),
        reference = reference,
        url = url,
        reason = reason,
        fromStructuredData = source == "SCHEMA_ORG",
        threadId = ThreadId(threadId),
        fromAddress = fromAddress,
    )

    companion object {
        private const val BATCH = 100
        /** Two weeks ahead: next week's flight matters, next year's doesn't (yet). */
        const val TODAY_HORIZON_MS = 14L * 24 * 60 * 60 * 1000
    }
}
