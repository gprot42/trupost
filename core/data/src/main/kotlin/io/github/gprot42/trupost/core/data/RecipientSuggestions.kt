package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.AddressBookDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.model.EmailAddress
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** Someone you could write to: from the mail on this phone and, if you allow it, from the phone's contacts. */
data class Contact(val address: String, val name: String?, val score: Int)

/**
 * Address suggestions while writing: people you write to first, then people who write to you, then your contacts
 * (the phone's, if allowed, and your CardDAV address books).
 */
class RecipientSuggestions @Inject constructor(
    private val messageDao: MessageDao,
    private val accountDao: AccountDao,
    private val phoneContacts: PhoneContacts,
    private val settings: SettingsRepository,
    private val addressBooks: AddressBookDao,
) {
    suspend fun contacts(): List<Contact> = RecipientMatcher.rank(
        received = messageDao.observePeople().first().map { Triple(it.address, it.name, it.messageCount) },
        sentLines = messageDao.sentRecipientLines(SENT_LIMIT),
        own = accountDao.getAll().map { it.email.lowercase() }.toSet(),
        phone = cardContacts() + if (settings.current().phoneContacts) phoneContacts.emails() else emptyList(),
    )

    /** Everyone in the CardDAV address books, one entry per address. */
    private suspend fun cardContacts(): List<Pair<String, String?>> =
        addressBooks.everyone().flatMap { card -> card.emails.lines().filter { it.isNotBlank() }.map { it to card.name } }

    private companion object {
        const val SENT_LIMIT = 1_000
    }
}

object RecipientMatcher {
    private const val SENT_WEIGHT = 5

    /** One entry per address; writing to someone counts far more than hearing from them. */
    fun rank(
        received: List<Triple<String, String?, Int>>,
        sentLines: List<String>,
        own: Set<String>,
        /** Address and name from the phone's contacts. They rank below people you actually mail, but their names win. */
        phone: List<Pair<String, String?>> = emptyList(),
    ): List<Contact> {
        val names = mutableMapOf<String, String?>()
        val scores = mutableMapOf<String, Int>()
        fun add(address: String, name: String?, points: Int, preferThisName: Boolean) {
            val a = address.lowercase()
            scores[a] = (scores[a] ?: 0) + points
            if (preferThisName || names[a] == null) safeName(a, name)?.let { names[a] = it }
        }
        received.forEach { (address, name, count) -> add(address, name, count, preferThisName = true) }
        sentLines.flatMap { EmailAddress.parseList(it) }.forEach { add(it.address, it.name, SENT_WEIGHT, preferThisName = false) }
        // Last, so the name you gave someone in your own contacts replaces whatever their mail called them.
        phone.forEach { (address, name) -> add(address.trim(), name, 0, preferThisName = true) }
        return scores.filterKeys { it !in own && '@' in it && !isNoReply(it) }
            .map { (a, score) -> Contact(a, names[a], score) }
            .sortedByDescending { it.score }
    }

    /** Matches the start of the address, of its domain, or of any word in the name. Best first. */
    fun match(contacts: List<Contact>, query: String, exclude: Set<String>, limit: Int = 5): List<Contact> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return contacts.asSequence()
            .filter { it.address !in exclude }
            .filter { c ->
                c.address.startsWith(q) || c.address.substringAfter('@').startsWith(q) ||
                    c.name.orEmpty().lowercase().split(' ', '.', '-', '_').any { it.startsWith(q) } ||
                    c.name.orEmpty().lowercase().startsWith(q)
            }
            .take(limit)
            .toList()
    }

    /** "Name <address>" when there's a name, so the recipient line reads naturally. */
    fun format(c: Contact): String {
        val name = c.name?.trim()?.takeIf { it.isNotEmpty() } ?: return c.address
        // Commas and angle brackets in a name would split or break the recipient line, so quote it.
        val safe = if (name.any { it in ",;<>\"" }) "\"" + name.replace("\\", "").replace("\"", "") + "\"" else name
        return "$safe <${c.address}>"
    }

    /** Drops a "name" that is itself a different address, a phishing trick ("service@paypal.com" <x@evil.test>). */
    private fun safeName(address: String, name: String?): String? {
        val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return n.takeIf { EmailAddress(address, n).displayName == n }
    }

    private fun isNoReply(address: String): Boolean {
        val local = address.substringBefore('@')
        return local.contains("noreply") || local.contains("no-reply") || local.contains("donotreply") || local.contains("do-not-reply")
    }
}
