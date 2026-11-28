package io.github.gprot42.trupost.providers.imap

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Security { SSL_TLS, STARTTLS, NONE }

/** How mail is collected: IMAP (folders and flags kept on the server) or POP3 (inbox only, the rest on the phone). */
enum class Incoming { IMAP, POP3 }

/** Connection settings for one IMAP/SMTP account. Stored as JSON; the password lives in the TokenStore. */
@Serializable
data class ImapConfig(
    val imapHost: String,
    val imapPort: Int,
    val imapSecurity: Security,
    val smtpHost: String,
    val smtpPort: Int,
    val smtpSecurity: Security,
    val username: String,
    /** Some servers (Yahoo, AOL) file sent mail themselves; for the rest we append a copy to Sent. */
    val appendSentCopy: Boolean = true,
    /** With POP3, [imapHost], [imapPort] and [imapSecurity] describe the POP3 server. */
    val incoming: Incoming = Incoming.IMAP,
    /** POP3 only: whether mail is deleted from the server, and when. */
    val pop3Removal: Pop3Removal = Pop3Removal.KEEP,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun fromJson(s: String): ImapConfig = json.decodeFromString(serializer(), s)
    }
}

/** When a POP3 account deletes mail from the server. The phone always keeps a whole copy first. */
@Serializable
enum class Pop3Removal {
    /** Never: other devices still get everything (the default). */
    KEEP,

    /** Once a message is downloaded in full to this phone. */
    AFTER_DOWNLOAD,

    /** When you delete it in this app (move it to Trash). */
    WHEN_DELETED,
}

data class ImapPreset(
    val name: String,
    val config: (email: String) -> ImapConfig,
    /** Where users create the app-specific password these providers require for third-party apps. */
    val appPasswordHelp: String,
    /** The page where that password is made, when one address opens it directly. */
    val appPasswordUrl: String? = null,
)

object ImapPresets {
    /**
     * Gmail without Google sign-in. Gmail files sent mail itself. It has no Archive folder ("All Mail" holds
     * everything, the inbox included), so archiving uses an "Archive" label like any server without one.
     */
    val GMAIL = ImapPreset(
        name = "Gmail",
        config = { email -> ImapConfig("imap.gmail.com", 993, Security.SSL_TLS, "smtp.gmail.com", 465, Security.SSL_TLS, email, appendSentCopy = false) },
        appPasswordHelp = "myaccount.google.com/apppasswords (turn on 2-Step Verification first)",
        appPasswordUrl = "https://myaccount.google.com/apppasswords",
    )
    val YAHOO = ImapPreset(
        name = "Yahoo",
        config = { email -> ImapConfig("imap.mail.yahoo.com", 993, Security.SSL_TLS, "smtp.mail.yahoo.com", 465, Security.SSL_TLS, email, appendSentCopy = false) },
        appPasswordHelp = "Yahoo Account Security → Generate app password",
    )
    val AOL = ImapPreset(
        name = "AOL",
        config = { email -> ImapConfig("imap.aol.com", 993, Security.SSL_TLS, "smtp.aol.com", 465, Security.SSL_TLS, email, appendSentCopy = false) },
        appPasswordHelp = "AOL Account Security → Generate app password",
    )
    val ICLOUD = ImapPreset(
        name = "iCloud",
        config = { email -> ImapConfig("imap.mail.me.com", 993, Security.SSL_TLS, "smtp.mail.me.com", 587, Security.STARTTLS, email, appendSentCopy = true) },
        appPasswordHelp = "account.apple.com → Sign-In and Security → App-Specific Passwords",
    )

    /** Picks a preset from the address's domain, or null for unknown providers. */
    fun forEmail(email: String): ImapPreset? {
        val domain = email.substringAfter('@', "").lowercase()
        return when {
            domain == "gmail.com" || domain == "googlemail.com" -> GMAIL
            domain.startsWith("yahoo.") || domain in setOf("ymail.com", "rocketmail.com") -> YAHOO
            domain == "aol.com" || domain.startsWith("aol.") || domain == "aim.com" -> AOL
            domain in setOf("icloud.com", "me.com", "mac.com") -> ICLOUD
            else -> null
        }
    }
}

/**
 * Where a message lives on the server: folder + UIDVALIDITY + UID, packed into one string for
 * `MessageEntity.remoteId`. uid = 0 means "moved, new UID unknown" (located by Message-ID instead).
 */
data class ImapRef(val folder: String, val uidValidity: Long, val uid: Long) {
    fun encode() = "$folder$SEP$uidValidity$SEP$uid"

    companion object {
        const val SEP = '\u001F'
        fun folderPrefix(folder: String, uidValidity: Long) = "$folder$SEP$uidValidity$SEP"
        fun decode(s: String): ImapRef? {
            val parts = s.split(SEP)
            if (parts.size != 3) return null
            return ImapRef(parts[0], parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null)
        }
    }
}
