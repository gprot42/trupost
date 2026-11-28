package com.example.mail.core.data

import com.example.mail.core.database.dao.MessageDao
import com.example.mail.core.database.dao.RulesDao
import com.example.mail.core.database.entity.SenderEntity
import com.example.mail.core.html.Trackers
import com.example.mail.core.model.MessageDetail
import com.example.mail.core.safety.Level
import com.example.mail.core.safety.Safety
import com.example.mail.core.safety.SafetyInput
import com.example.mail.core.safety.SafetyReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Everything the privacy & security report shows for one message. */
data class MessageSecurity(
    val safety: SafetyReport,
    /** Null for plain-text mail (no images, so nothing to track). */
    val trackers: Trackers.Report?,
    val readReceiptRequested: Boolean,
    /** You dismissed this message's warning as safe. */
    val markedSafe: Boolean = false,
    /** You trust this sender, which hides "be careful" notes on their mail. */
    val senderTrusted: Boolean = false,
) {
    /**
     * The warning banner stays away. Trusting a sender never hides "this may be forged": pretending to be someone
     * you trust is exactly what such a message does. Only marking that one message safe does.
     */
    val warningHidden: Boolean get() = markedSafe || (senderTrusted && safety.level != Level.DANGER)

    /** There is a warning and it hasn't been dismissed: show the banner, and ask before opening links. */
    val warns: Boolean get() = safety.level != Level.OK && !warningHidden
}

@Singleton
class SecurityRepository @Inject constructor(
    private val messageDao: MessageDao,
    private val rulesDao: RulesDao,
) {
    suspend fun assess(detail: MessageDetail): MessageSecurity = withContext(Dispatchers.Default) {
        val s = detail.summary
        val address = s.from.address.lowercase()
        // "Known" = you've allowed them (or written to them), or there's earlier mail from them.
        val known = rulesDao.sender(address)?.decision == SenderEntity.ALLOWED || messageDao.countFrom(address) > 1
        val html = detail.body?.html
        MessageSecurity(
            safety = Safety.analyze(
                SafetyInput(
                    fromAddress = s.from.address,
                    fromName = s.from.name,
                    subject = s.subject,
                    html = html,
                    plainText = detail.body?.plainText,
                    authResults = s.authResults,
                    firstContact = !known,
                ),
            ),
            trackers = html?.let(Trackers::scan),
            readReceiptRequested = s.readReceiptRequested,
        )
    }
}
