package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.SortRuleDao
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.SortRuleDoneEntity
import io.github.gprot42.trupost.core.database.entity.SortRuleEntity
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.SystemLabels
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** What a sorting rule does to the mail it matches. */
enum class SortAction(val needsTarget: Boolean) {
    MOVE(needsTarget = true),
    LABEL(needsTarget = true),
    ARCHIVE(needsTarget = false),
    READ(needsTarget = false),
    STAR(needsTarget = false),
    TRASH(needsTarget = false),
}

/** A sorting rule. Blank conditions are ignored; at least one must be filled in. */
data class SortRule(
    val id: String = "",
    val accountId: AccountId? = null,
    val fromContains: String = "",
    val subjectContains: String = "",
    val toContains: String = "",
    val action: SortAction = SortAction.MOVE,
    /** The folder or label for [SortAction.MOVE] and [SortAction.LABEL]. */
    val target: String? = null,
    val targetName: String? = null,
    val enabled: Boolean = true,
    val createdAtMillis: Long = 0,
) {
    val hasCondition: Boolean get() = listOf(fromContains, subjectContains, toContains).any { it.isNotBlank() }

    /** Complete enough to save: a condition, and a folder when the action needs one (which needs an account). */
    val isValid: Boolean get() = hasCondition && (!action.needsTarget || (accountId != null && !target.isNullOrBlank()))

    /** Whether [message] meets every condition that is filled in. Case doesn't matter; parts of words match. */
    fun matches(message: MessageEntity): Boolean {
        if (!hasCondition || (accountId != null && message.accountId != accountId.value)) return false
        fun has(text: String?, part: String) = part.isBlank() || text.orEmpty().contains(part.trim(), ignoreCase = true)
        val from = message.fromAddress + " " + message.fromName.orEmpty()
        val to = message.toLine + " " + message.ccLine
        return has(from, fromContains) && has(message.subject, subjectContains) && has(to, toContains)
    }
}

internal fun SortRuleEntity.toModel() = SortRule(
    id = id,
    accountId = accountId?.let(::AccountId),
    fromContains = fromContains,
    subjectContains = subjectContains,
    toContains = toContains,
    action = SortAction.entries.firstOrNull { it.name == action } ?: SortAction.ARCHIVE,
    target = target,
    targetName = targetName,
    enabled = enabled,
    createdAtMillis = createdAtMillis,
)

/**
 * Your own sorting rules, run on this phone: after each sync on new inbox mail, and on request on mail already
 * in the inbox. Changes go to the server like any other move, so every app sees the result. A message is acted
 * on once; put it back by hand and it stays.
 */
@Singleton
class SortRules @Inject constructor(
    private val dao: SortRuleDao,
    private val messageDao: io.github.gprot42.trupost.core.database.dao.MessageDao,
    private val actions: MailActions,
    /** Accounts whose server runs the rules get the new set after every change. */
    private val serverRules: ServerRules,
) {
    val rules: Flow<List<SortRule>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }

    /** Saves [rule] (new when its id is blank) and returns it as saved. */
    suspend fun save(rule: SortRule): SortRule {
        require(rule.isValid) { "incomplete rule" }
        val existing = rule.id.takeIf { it.isNotBlank() }?.let { id -> dao.all().firstOrNull { it.id == id } }
        val entity = SortRuleEntity(
            id = existing?.id ?: UUID.randomUUID().toString(),
            accountId = rule.accountId?.value,
            fromContains = rule.fromContains.trim(),
            subjectContains = rule.subjectContains.trim(),
            toContains = rule.toContains.trim(),
            action = rule.action.name,
            target = rule.target.takeIf { rule.action.needsTarget },
            targetName = rule.targetName.takeIf { rule.action.needsTarget },
            enabled = rule.enabled,
            position = existing?.position ?: dao.nextPosition(),
            createdAtMillis = existing?.createdAtMillis ?: System.currentTimeMillis(),
        )
        dao.upsert(entity)
        serverRules.rulesChanged()
        return entity.toModel()
    }

    suspend fun delete(id: String) {
        dao.delete(id)
        serverRules.rulesChanged()
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        dao.setEnabled(id, enabled)
        serverRules.rulesChanged()
    }

    /** Runs one rule on everything already in the inbox. Returns how many messages it changed. */
    suspend fun runOnInbox(rule: SortRule): Int {
        val pending = notDone(dao.inbox().filter(rule::matches))
        apply(rule, pending)
        return pending.size
    }

    /** After a sync: each enabled rule on new inbox mail that arrived after the rule was made. */
    suspend fun afterSync(now: Long = System.currentTimeMillis()) {
        val rules = dao.all().filter { it.enabled }.map { it.toModel() }.filter { it.isValid }
        if (rules.isEmpty()) return
        val fresh = notDone(messageDao.inboxAfter(now - RECENT_WINDOW_MS))
        // The first rule that matches a message decides; later rules don't get it as well.
        val claimed = mutableSetOf<String>()
        for (rule in rules) {
            val mine = fresh.filter { it.id !in claimed && it.receivedAtMillis >= rule.createdAtMillis && rule.matches(it) }
            if (mine.isEmpty()) continue
            claimed += mine.map { it.id }
            runCatching { apply(rule, mine) }.onFailure { MailLog.w(TAG, "a sorting rule failed", it) }
        }
        dao.forgetDoneBefore(now - DONE_KEPT_MS)
    }

    private suspend fun notDone(messages: List<MessageEntity>): List<MessageEntity> {
        val done = messages.map { it.id }.chunked(SQL_CHUNK).flatMap { dao.done(it) }.toSet()
        return messages.filter { it.id !in done }
    }

    private suspend fun apply(rule: SortRule, messages: List<MessageEntity>) {
        if (messages.isEmpty()) return
        when (rule.action) {
            SortAction.MOVE -> actions.moveMessagesQuietly(messages, checkNotNull(rule.target))
            SortAction.LABEL -> actions.changeMessagesQuietly(messages, add = setOf(checkNotNull(rule.target)))
            SortAction.ARCHIVE -> actions.moveMessagesQuietly(messages, SystemLabels.ARCHIVE)
            SortAction.READ -> actions.changeMessagesQuietly(messages.filterNot { it.isRead }, remove = setOf(SystemLabels.UNREAD))
            SortAction.STAR -> actions.changeMessagesQuietly(messages.filterNot { it.isStarred }, add = setOf(SystemLabels.STARRED))
            SortAction.TRASH -> actions.trashMessagesQuietly(messages)
        }
        val now = System.currentTimeMillis()
        dao.markDone(messages.map { SortRuleDoneEntity(it.id, now) })
    }

    private companion object {
        const val TAG = "SortRules"
        const val SQL_CHUNK = 400
        const val RECENT_WINDOW_MS = 31L * 24 * 60 * 60 * 1000
        const val DONE_KEPT_MS = 62L * 24 * 60 * 60 * 1000
    }
}
