package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.database.entity.toSummary
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.SearchFilters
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
        // Split at punctuation as the index does: "follow-up" is stored as two words, so it is looked for as two.
        val terms = input.split(Regex("""[\s"*^():\-]+"""))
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
    val accounts: Flow<List<Account>> = accountDao.observeAll().map { rows -> rows.map { it.toModel() } }

    /** Mail on the phone matching the words and the filters; filters alone are a search too. */
    suspend fun local(query: String, filters: SearchFilters = SearchFilters()): List<MessageId> {
        val match = SearchQuery.toFts(query)
        val since = filters.since?.toEpochMilli() ?: 0
        val account = filters.account?.value
        val rows = when {
            match != null ->
                messageDao.searchLocal(match, filters.from.trim(), filters.hasAttachments, filters.unread, filters.starred, since, account)
            !filters.isEmpty ->
                messageDao.filterLocal(filters.from.trim(), filters.hasAttachments, filters.unread, filters.starred, since, account)
            else -> emptyList()
        }
        return rows.map { MessageId(it.id) }
    }

    /**
     * Runs every account's server search in parallel; one failing account doesn't hide the others. Servers
     * apply only the filters they understand, so what they find is checked against the filters again here.
     */
    suspend fun remote(query: String, filters: SearchFilters = SearchFilters()): List<MessageId> = coroutineScope {
        if (query.isBlank() && filters.isEmpty) return@coroutineScope emptyList()
        val found = accountDao.getAll().map { it.toModel() }
            .filter { !it.needsReauth && (filters.account == null || it.id == filters.account) }
            .map { account ->
                async {
                    runCatching { engines.forAccount(account).search(account, query, filters) }
                        .onFailure { MailLog.w(TAG, "server search failed", it) }
                        .getOrDefault(emptyList())
                }
            }.awaitAll().flatten()
        if (filters.isEmpty) return@coroutineScope found
        found.chunked(SQL_CHUNK).flatMap { ids ->
            messageDao.idsPassing(
                ids.map { it.value }, filters.from.trim(), filters.hasAttachments, filters.unread, filters.starred,
                filters.since?.toEpochMilli() ?: 0, filters.account?.value,
            )
        }.map { MessageId(it) }
    }

    fun observe(ids: List<MessageId>): Flow<List<MessageSummary>> =
        messageDao.observeMessages(ids.map { it.value }.distinct().take(MAX_RESULTS)).map { rows -> rows.map { it.toSummary() } }

    private companion object {
        const val TAG = "Search"
        const val MAX_RESULTS = 500
        const val SQL_CHUNK = 400
    }
}
