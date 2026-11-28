package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.assistant.Assistant
import io.github.gprot42.trupost.core.assistant.AssistantInput
import io.github.gprot42.trupost.core.assistant.Kind
import io.github.gprot42.trupost.core.database.dao.AssistantDao
import io.github.gprot42.trupost.core.database.entity.AssistantItemEntity
import io.github.gprot42.trupost.core.database.entity.AssistantProcessedEntity
import io.github.gprot42.trupost.core.database.entity.AssistantSuppressionEntity
import io.github.gprot42.trupost.core.model.ThreadId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
class AssistantRepository(
    private val dao: AssistantDao,
    /** The "Today cards" setting. While off, nothing is picked out of mail and nothing is shown. */
    private val enabled: Flow<Boolean> = flowOf(true),
) {
    @Inject constructor(dao: AssistantDao, settings: SettingsRepository) :
        this(dao, settings.settings.map { it.todayCards }.distinctUntilChanged())

    /** Whatever [source] would show while the feature is on; nothing while it is off. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> whenEnabled(source: () -> Flow<List<T>>): Flow<List<T>> =
        enabled.flatMapLatest { on -> if (on) source() else flowOf(emptyList()) }

    /**
     * Switching the feature off also throws away what was found so far, so nothing picked out of mail stays on
     * the phone. Mail is looked at again from scratch if it is switched back on.
     */
    suspend fun forgetEverything() = dao.forgetEverything()

    /** Analyses every cached body not seen before. Returns how many items were found. */
    suspend fun processPending(): Int = withContext(Dispatchers.Default) {
        if (!enabled.first()) {
            // Also covers phones where it ran before it became optional: nothing found earlier is kept.
            dao.forgetEverything()
            return@withContext 0
        }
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
        whenEnabled { dao.observeToday(now, TODAY_HORIZON_MS).map { rows -> rows.map { it.toCard() } } }

    fun observe(kinds: Set<Kind>): Flow<List<AssistantCard>> =
        whenEnabled { dao.observeKinds(kinds.map { it.name }).map { rows -> rows.map { it.toCard() } } }

    fun observeThread(threadId: ThreadId): Flow<List<AssistantCard>> =
        whenEnabled { dao.observeThread(threadId.value).map { rows -> rows.map { it.toCard() } } }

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
