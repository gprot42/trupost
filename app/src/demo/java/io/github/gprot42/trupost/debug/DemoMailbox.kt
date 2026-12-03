package io.github.gprot42.trupost.debug

import io.github.gprot42.trupost.core.data.DemoMailbox
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.SyncResult
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Debug-only sample mailbox: realistic, varied mail for design review and manual testing
 * without a Google account. All names and companies are fictional.
 */
class SampleMailbox @Inject constructor(
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
) : DemoMailbox {

    override suspend fun load() {
        accountDao.insertIfAbsent(AccountEntity(ACCOUNT, Provider.DEMO, ME, displayName = "Demo"))
        val now = System.currentTimeMillis()
        val messages = mutableListOf<MessageEntity>()
        val labels = mutableListOf<MessageLabelEntity>()
        val bodies = mutableListOf<MessageBodyEntity>()
        val attachments = mutableListOf<AttachmentEntity>()

        fun add(
            thread: String, id: String, from: String, fromName: String?, subject: String, snippet: String,
            minutesAgo: Long, read: Boolean, starred: Boolean = false, inbox: Boolean = true,
            html: String? = null, text: String? = null, file: Pair<String, Long>? = null, to: String = ME,
            auth: String? = null, readReceipt: Boolean = false, calendar: String? = null,
        ) {
            val localId = "$ACCOUNT|$id"
            messages += MessageEntity(
                id = localId, accountId = ACCOUNT, threadId = "$ACCOUNT|$thread", remoteId = id,
                fromAddress = from, fromName = fromName, toLine = to, subject = subject, snippet = snippet,
                receivedAtMillis = now - minutesAgo * 60_000, isRead = read, isStarred = starred,
                hasAttachments = file != null,
                authResults = auth, readReceiptRequested = readReceipt,
            )
            labels += MessageLabelEntity(localId, if (inbox) "INBOX" else "SENT")
            // Read and starred live in labels too, as with every real provider; label changes recompute the flags.
            if (!read) labels += MessageLabelEntity(localId, SystemLabels.UNREAD)
            if (starred) labels += MessageLabelEntity(localId, SystemLabels.STARRED)
            bodies += MessageBodyEntity(localId, html, text ?: snippet, now, calendar)
            if (file != null) {
                attachments += AttachmentEntity(
                    "$localId|1", localId, "demo", file.first, "text/plain", file.second, isInline = false, contentId = null,
                )
            }
        }

        add("t1", "m1", "alice.chen@example.com", "Alice Chen", "Dinner on Friday?",
            "Are you free Friday at 7? I booked the usual place by the river.", 140, read = true,
            auth = "mx.demo.example; spf=pass smtp.mailfrom=example.com; dkim=pass header.d=example.com; dmarc=pass header.from=example.com",
            text = "Hi!\n\nAre you free Friday at 7? I booked the usual place by the river.\n\nAlice")
        add("t1", "m2", ME, null, "Re: Dinner on Friday?", "Yes! See you there. I'll bring the book I borrowed.", 95,
            read = true, inbox = false, to = "alice.chen@example.com",
            text = "Yes! See you there. I'll bring the book I borrowed.")

        add("t2", "m3", "updates@northwind.example", "Northwind Shipping", "Your order has shipped",
            "Tracking 1Z999AA10123456784 · Arriving Thursday by 8pm", 25, read = false,
            html = SHIPPING_HTML, readReceipt = true)

        // Fictional phishing sample: lookalike domain, fake address in the name, failed DMARC, lying link.
        add("t9", "m12", "service@paypal-security.example", "service@paypal.com", "Your account has been suspended",
            "We noticed unusual activity. Verify your account within 24 hours.", 35, read = false, html = PHISHING_HTML,
            auth = "mx.demo.example; spf=softfail smtp.mailfrom=paypal-security.example; dkim=none; dmarc=fail header.from=paypal-security.example")

        add("t3", "m4", "priya@studio.example", "Priya Natarajan", "Design review notes",
            "Thanks everyone. Notes attached. Main open question is the onboarding copy.", 60 * 5, read = true,
            text = "Thanks everyone. Notes attached.\n\nMain open question is the onboarding copy.", file = "review-notes.txt" to 18_400)
        add("t3", "m5", "sam@studio.example", "Sam Okafor", "Re: Design review notes",
            "I can take the onboarding copy. Draft by Wednesday?", 60 * 4, read = true,
            text = "I can take the onboarding copy. Draft by Wednesday?")
        add("t3", "m6", "priya@studio.example", "Priya Natarajan", "Re: Design review notes",
            "Wednesday works. Let's review it together on Thursday morning.", 50, read = false,
            text = "Wednesday works. Let's review it together on Thursday morning.\n\nP.")

        // A meeting invitation, three days from now, to try Accept, Propose new time and Add to calendar on.
        add("t10", "m13", "priya@studio.example", "Priya Natarajan", "Invitation: Onboarding copy review",
            "You are invited to Onboarding copy review.", 45, read = false,
            text = "You are invited to Onboarding copy review.\n\nWhere: Studio, room 2", calendar = demoInvitation(now))

        add("t4", "m7", "trips@skyways.example", "SkyWays", "Your trip to Lisbon is confirmed",
            "Booking ref KX7Q2P · Fri 12 Dec, 07:40 → 10:15", 60 * 26, read = true, starred = true,
            html = FLIGHT_HTML, file = "itinerary.txt" to 4_200)

        add("t5", "m8", "billing@citypower.example", "City Power", "Your November bill is ready",
            "Amount due €64.20 · Due 2 December", 60 * 30, read = true, html = BILL_HTML)

        add("t6", "m9", "hello@weeklybyte.example", "The Weekly Byte", "Issue #212: Small tools, big ideas",
            "This week: local-first apps, a tiny database that fits in your pocket, and more.", 60 * 50, read = true,
            html = NEWSLETTER_HTML)

        add("t7", "m10", "marco@climbing.example", "Marco Rossi", "Saturday session moved to 10am",
            "Heads up: the wall is closed until 10 for maintenance. Same place otherwise.", 60 * 75, read = true,
            text = "Heads up: the wall is closed until 10 for maintenance. Same place otherwise.\n\n— Marco")

        add("t8", "m11", "a.very.long.sender.address.for.layout.testing@verylongcompanyname.example",
            "Customer Experience Team at A Company With An Extremely Long Name", "A subject line that is long enough to need truncating on any phone screen",
            "And a preview that keeps going and going so that we can check how two lines of snippet text wrap and get cut off neatly.",
            60 * 24 * 9, read = true)

        messageDao.upsertWithLabels(messages, labels)
        bodies.forEach { b -> messageDao.saveBody(b, attachments.filter { it.messageId == b.messageId }) }
    }

    companion object {
        const val ACCOUNT = "demo:you@demo.example"
        const val ME = "you@demo.example"

        private const val SHIPPING_HTML = """
            <h2 style="color:#8A5300;margin:8px 0">Your order is on the way</h2>
            <p>Good news! Your package left our warehouse this morning.</p>
            <img src="https://track.northwind.example/open.gif?u=8f2c" width="1" height="1" alt="">
            <table cellpadding="8" style="background:#f6f3ee;border-radius:8px;width:100%">
              <tr><td><b>Tracking</b></td><td>1Z999AA10123456784</td></tr>
              <tr><td><b>Estimated delivery</b></td><td>Thursday, by 8pm</td></tr>
              <tr><td><b>Items</b></td><td>Wireless headphones × 1</td></tr>
            </table>
            <p><a href="https://northwind.example/track/1Z999AA10123456784">Track your package</a></p>
            <script>document.body.innerHTML = 'If you can read this, scripts ran.'</script>
        """
        private const val PHISHING_HTML = """
            <p>Dear customer,</p>
            <p>We noticed unusual sign-in activity and your account has been suspended.
            Verify your account within 24 hours to avoid permanent closure.</p>
            <p><a href="http://185.22.4.9/login">https://www.paypal.com/verify</a></p>
            <img src="https://track.paypal-security.example/open.gif" width="1" height="1">
        """
        private const val FLIGHT_HTML = """
            <h2 style="margin:8px 0">You're going to Lisbon</h2>
            <p>Booking reference <b>KX7Q2P</b></p>
            <table cellpadding="6" style="width:100%;border-collapse:collapse">
              <tr style="background:#eef0fb"><td><b>SW 214</b></td><td>Fri 12 Dec</td></tr>
              <tr><td>London (LHR) 07:40</td><td>Lisbon (LIS) 10:15</td></tr>
              <tr style="background:#eef0fb"><td><b>SW 219</b></td><td>Mon 15 Dec</td></tr>
              <tr><td>Lisbon (LIS) 18:05</td><td>London (LHR) 20:45</td></tr>
            </table>
            <p>Your itinerary is attached.</p>
        """
        private const val BILL_HTML = """
            <p>Hello,</p>
            <p>Your bill for November is ready.</p>
            <p style="font-size:22px;margin:12px 0"><b>€64.20</b> due 2 December</p>
            <p>It will be paid automatically by direct debit. No action needed.</p>
        """
        private const val NEWSLETTER_HTML = """
            <img src="https://cdn.weeklybyte.example/header.png" alt="The Weekly Byte" style="width:100%">
            <h2>Small tools, big ideas</h2>
            <p>This week we look at local-first apps that keep working offline, and a tiny database that fits in your pocket.</p>
            <img src="https://pixel.weeklybyte.example/o.gif?id=a91" width="1" height="1" alt="">
            <p><a href="https://weeklybyte.example/212">Read online</a> · <a href="https://weeklybyte.example/unsubscribe">Unsubscribe</a></p>
        """
    }
}

/**
 * Engine for demo accounts. Local changes are already applied by MailActions, so apply() has nothing
 * to do; send() files the message into the local database as if the server had accepted it.
 */
@Singleton
class DemoEngine @Inject constructor(private val messageDao: MessageDao) : MailEngine {
    override val provider = Provider.DEMO
    override suspend fun initialSync(account: Account, window: Duration) = Unit
    override suspend fun deltaSync(account: Account, window: java.time.Duration) = SyncResult(changed = 0, removed = 0, cursor = null)
    override suspend fun fetchBody(account: Account, messageId: MessageId) = Unit
    override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray =
        "Sample attachment: ${attachment.filename}\n\nThis file comes from the debug demo mailbox.\n".toByteArray()
    override suspend fun apply(account: Account, op: PendingOp) = Unit

    /** A stand-in for the stored message, so "Show original" can be tried in the demo mailbox. */
    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? {
        val m = messageDao.get(messageId.value) ?: return null
        val headers = listOfNotNull(
            "Return-Path: <${m.fromAddress}>",
            m.authResults?.let { "Authentication-Results: $it" },
            "From: ${m.fromName.orEmpty()} <${m.fromAddress}>",
            "To: ${m.toLine}",
            "Subject: ${m.subject}",
            "Date: ${java.time.Instant.ofEpochMilli(m.receivedAtMillis)}",
            m.messageIdHeader?.let { "Message-ID: $it" },
            "MIME-Version: 1.0",
            "Content-Type: text/plain; charset=utf-8",
        )
        return (headers.joinToString("\r\n") + "\r\n\r\n" + m.snippet + "\r\n").toByteArray()
    }

    /** Kept in memory, so the out-of-office screen can be tried without a Gmail or Outlook account. */
    private var demoReply = io.github.gprot42.trupost.core.sync.AutoReply(enabled = false, subject = "", message = "", endsAtMillis = null)

    override suspend fun autoReply(account: Account) = demoReply

    override suspend fun setAutoReply(account: Account, reply: io.github.gprot42.trupost.core.sync.AutoReply) {
        demoReply = reply
    }

    override suspend fun listFolders(account: Account) = listOf(
        io.github.gprot42.trupost.core.sync.RemoteFolder("folder:Receipts", "Receipts", isLabel = false),
        io.github.gprot42.trupost.core.sync.RemoteFolder("folder:Travel", "Travel", isLabel = false),
    )
    override suspend fun search(account: Account, query: String, filters: SearchFilters): List<MessageId> = emptyList() // local search covers demo mail
    override suspend fun send(account: Account, message: OutgoingMessage) {
        val id = "sent-${System.nanoTime()}"
        val localId = "${account.id.value}|$id"
        val thread = message.threadRemoteId ?: id
        messageDao.upsertWithLabels(
            listOf(
                MessageEntity(
                    id = localId, accountId = account.id.value, threadId = "${account.id.value}|$thread", remoteId = id,
                    fromAddress = account.email, fromName = null,
                    toLine = (message.to + message.cc).joinToString(", ") { it.address },
                    subject = message.subject, snippet = message.body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
                    receivedAtMillis = System.currentTimeMillis(), isRead = true, isStarred = false,
                    hasAttachments = message.attachments.isNotEmpty(),
                ),
            ),
            listOf(MessageLabelEntity(localId, "SENT")),
        )
        messageDao.saveBody(MessageBodyEntity(localId, null, message.body, System.currentTimeMillis()), emptyList())
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DebugDemoModule {
    @Binds
    abstract fun bindDemoMailbox(impl: SampleMailbox): DemoMailbox

    @Binds
    @IntoSet
    abstract fun bindDemoEngine(engine: DemoEngine): MailEngine
}

/** An iCalendar invitation from the demo organiser, for an hour at 10:00 UTC three days after [now]. */
private fun demoInvitation(now: Long): String {
    val day = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).toLocalDate().plusDays(3)
    val date = java.time.format.DateTimeFormatter.BASIC_ISO_DATE.format(day)
    return listOf(
        "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Demo//EN", "METHOD:REQUEST", "BEGIN:VEVENT",
        "UID:demo-onboarding-review@studio.example", "SEQUENCE:0", "DTSTAMP:${date}T080000Z",
        "DTSTART:${date}T100000Z", "DTEND:${date}T110000Z", "SUMMARY:Onboarding copy review", "LOCATION:Studio\\, room 2",
        "ORGANIZER;CN=Priya Natarajan:mailto:priya@studio.example",
        "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE:mailto:you@demo.example",
        "END:VEVENT", "END:VCALENDAR",
    ).joinToString("\r\n", postfix = "\r\n")
}
