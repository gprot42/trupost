package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.database.entity.toSummary
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Turns free text into a safe FTS4 MATCH expression: every word must match, as a prefix. */
object SearchQuery {
    fun toFts(input: String): String? {
        val terms = input.split(Regex("""\s+"""))
            .map { it.replace(Regex("""["*^():\-]"""), "").trim() }
            .filter { it.isNotEmpty() }
            .take(8)
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { "\"$it\"*" }
    }
}

/**
 * Two-stage search: instant local results from the full-text index, then each account's server
 * search (which also finds mail older than the sync window). Server hits are stored locally.
 */
@Singleton
class SearchRepository @Inject constructor(
    private val messageDao: MessageDao,
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
) {
    suspend fun local(query: String): List<MessageId> {
        val match = SearchQuery.toFts(query) ?: return emptyList()
        return messageDao.searchLocal(match).map { MessageId(it.id) }
    }

    /** Runs every account's server search in parallel; one failing account doesn't hide the others. */
    suspend fun remote(query: String): List<MessageId> = coroutineScope {
        if (query.isBlank()) return@coroutineScope emptyList()
        accountDao.getAll().map { it.toModel() }.filterNot { it.needsReauth }.map { account ->
            async {
                runCatching { engines.forAccount(account).search(account, query) }
                    .onFailure { MailLog.w(TAG, "server search failed", it) }
                    .getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }

    fun observe(ids: List<MessageId>): Flow<List<MessageSummary>> =
        messageDao.observeMessages(ids.map { it.value }.distinct().take(MAX_RESULTS)).map { rows -> rows.map { it.toSummary() } }

    private companion object {
        const val TAG = "Search"
        const val MAX_RESULTS = 500
    }
}
