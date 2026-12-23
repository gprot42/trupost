package io.github.gprot42.trupost.core.safety

import org.jsoup.Jsoup
import java.net.IDN
import java.net.URI
import java.net.URLDecoder

enum class Status { PASS, WARN, FAIL, INFO }

enum class CheckId { AUTHENTICATION, IMPERSONATION, LOOKALIKE, LINKS, FIRST_CONTACT }

/**
 * One check's result. [detail] is the English sentence; [note] and [args] say the same thing in a form the app
 * puts into the reader's language.
 */
data class Check(val id: CheckId, val status: Status, val detail: String, val note: SafetyNote, val args: List<String> = emptyList())

/** What a check found, one value per sentence the app can show. */
enum class SafetyNote {
    AUTH_UNKNOWN, AUTH_DMARC_FAILED, AUTH_SIGNATURES_FAILED, AUTH_VERIFIED, AUTH_PARTIAL,
    NAME_SHOWS_OTHER_ADDRESS, NAME_SAYS_BRAND, NAME_MATCHES,
    DOMAIN_SPECIAL_CHARACTERS, DOMAIN_IMITATES, DOMAIN_OK,
    LINKS_OK, LINKS_MISMATCH,
    SENDER_KNOWN, FIRST_CONTACT_PRESSURE, FIRST_CONTACT,
}

/** What is wrong with a link: where it goes, and what its text claimed ([claimed], if it named a site). */
enum class LinkProblem { BARE_IP, LOOKALIKE_CHARACTERS, MISMATCH }

data class LinkIssue(
    val text: String,
    val actualHost: String,
    /** English, completing "This link …". */
    val reason: String,
    val problem: LinkProblem,
    val claimed: String? = null,
)

enum class Level { OK, CAUTION, DANGER }

data class SafetyReport(
    val level: Level,
    /** One sentence for the warning banner; null when there's nothing to warn about. */
    val headline: String?,
    val checks: List<Check>,
    val linkIssues: List<LinkIssue>,
    /** The check the headline is about, for saying it in another language; null when there is no headline. */
    val headlineCheck: Check? = null,
)

data class SafetyInput(
    val fromAddress: String,
    val fromName: String?,
    val subject: String,
    val html: String?,
    val plainText: String?,
    /** Raw Authentication-Results header(s) added by the receiving server, if any. */
    val authResults: String?,
    /** True if you have never had mail from, nor written to, this address. */
    val firstContact: Boolean,
)

/**
 * Phishing and sender-verification checks, all local. Biased against false alarms:
 * only strong evidence (failed authentication, a fake address in the name, a lookalike of a
 * well-known domain) makes a message "dangerous"; weaker signals make it "be careful".
 */
object Safety {

    fun analyze(input: SafetyInput): SafetyReport {
        val fromDomain = input.fromAddress.substringAfter('@', "").lowercase()
        val checks = listOf(
            authentication(input.authResults, fromDomain),
            impersonation(input.fromName, fromDomain),
            lookalike(fromDomain),
            links(input.html),
            firstContact(input),
        )
        val (linkCheck, issues) = checks[3] to linkIssues(input.html)
        val dangerous = checks.filter { it.status == Status.FAIL && it.id != CheckId.LINKS }
        val level = when {
            dangerous.isNotEmpty() -> Level.DANGER
            checks.any { it.status == Status.WARN } || linkCheck.status == Status.FAIL -> Level.CAUTION
            else -> Level.OK
        }
        val about = when (level) {
            Level.DANGER -> dangerous.first()
            Level.CAUTION -> checks.first { it.status == Status.WARN || it.status == Status.FAIL }
            Level.OK -> null
        }
        val headline = when (level) {
            Level.DANGER -> "This message may not be from who it says. " + about?.detail
            Level.CAUTION -> "Be careful with this message. " + about?.detail
            Level.OK -> null
        }
        return SafetyReport(level, headline, checks, issues, about)
    }

    // ---- Authentication (SPF / DKIM / DMARC) as reported by the receiving server ----

    /** [passedFor]: the domains SPF or DKIM passed for, which need not be the one in From. */
    data class Auth(val spf: String?, val dkim: String?, val dmarc: String?, val passedFor: Set<String> = emptySet()) {
        /**
         * Your provider confirmed the mail came from [fromDomain]: DMARC passed, or (for a domain without DMARC) SPF or
         * DKIM passed for that same domain. A pass for some other domain says nothing about who is in From.
         */
        fun confirms(fromDomain: String): Boolean = dmarc == "pass" ||
            (dmarc != "fail" && passedFor.any { Domains.registrable(it) == Domains.registrable(fromDomain) })
    }

    fun parseAuth(header: String?): Auth? {
        if (header.isNullOrBlank()) return null
        // Only the first header counts: it's the one your provider added; later ones could come from the sender.
        val clauses = withoutComments(header.split("\n").first()).split(';').mapNotNull { clause ->
            authMethod.find(clause)?.let { AuthClause(it.groupValues[1].lowercase(), it.groupValues[2].lowercase(), clause) }
        }
        fun result(method: String) = clauses.firstOrNull { it.method == method }?.result
        val passedFor = clauses.filter { it.result == "pass" && it.method != "dmarc" }.mapNotNull { c ->
            authDomain.find(c.text)?.groupValues?.get(1)?.substringAfterLast('@')?.lowercase()?.takeIf { it.isNotEmpty() }
        }
        return Auth(result("spf"), result("dkim"), result("dmarc"), passedFor.toSet())
    }

    private class AuthClause(val method: String, val result: String, val text: String)

    /** A result starts its clause; the same words anywhere else are only quoting something, perhaps the sender. */
    private val authMethod = Regex("""(?i)^\s*(spf|dkim|dmarc)\s*=\s*([a-z]+)""")
    private val authDomain = Regex("""(?i)\s(?:header\.d|header\.i|smtp\.mailfrom|smtp\.mail)\s*=\s*([^\s;]+)""")

    /**
     * [header] without comments and quoted strings: both can repeat text the sender chose, such as an envelope address
     * made to look like a result. Anything left open swallows the rest, so a trick ends in "unknown", not "passed".
     */
    private fun withoutComments(header: String): String {
        val out = StringBuilder()
        var depth = 0
        var quoted = false
        var escaped = false
        for (c in header) {
            when {
                escaped -> escaped = false
                c == '\\' && (quoted || depth > 0) -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '(' -> depth++
                c == ')' -> if (depth > 0) depth--
                depth == 0 -> out.append(c)
            }
        }
        return out.toString()
    }

    private fun authentication(header: String?, fromDomain: String): Check {
        val a = parseAuth(header)
            ?: return Check(CheckId.AUTHENTICATION, Status.INFO, "Your mail provider didn't report whether the sender is authentic.", SafetyNote.AUTH_UNKNOWN)
        return when {
            a.dmarc == "fail" -> Check(
                CheckId.AUTHENTICATION, Status.FAIL, "The sender's domain says this message didn't come from them (DMARC failed).",
                SafetyNote.AUTH_DMARC_FAILED,
            )
            a.spf in FAILS && a.dkim in FAILS -> Check(
                CheckId.AUTHENTICATION, Status.FAIL, "Neither of the sender's signatures checks out (SPF and DKIM failed).",
                SafetyNote.AUTH_SIGNATURES_FAILED,
            )
            a.confirms(fromDomain) -> Check(
                CheckId.AUTHENTICATION, Status.PASS, "Verified: your provider confirmed it really came from the sender's domain.",
                SafetyNote.AUTH_VERIFIED,
            )
            else -> {
                val (spf, dkim, dmarc) = listOf(a.spf ?: "none", a.dkim ?: "none", a.dmarc ?: "none")
                Check(
                    CheckId.AUTHENTICATION, Status.INFO, "Partly verified (SPF $spf, DKIM $dkim, DMARC $dmarc).",
                    SafetyNote.AUTH_PARTIAL, listOf(spf, dkim, dmarc),
                )
            }
        }
    }
    private val FAILS = setOf("fail", "softfail", "none", null)

    // ---- Display-name impersonation ----

    private val emailInText = Regex("""[A-Za-z0-9._%+-]+@([A-Za-z0-9.-]+\.[A-Za-z]{2,})""")

    private fun impersonation(name: String?, fromDomain: String): Check {
        val n = name.orEmpty()
        emailInText.find(n)?.let { m ->
            val shown = m.groupValues[1].lowercase()
            if (Domains.registrable(shown) != Domains.registrable(fromDomain)) {
                return Check(
                    CheckId.IMPERSONATION, Status.FAIL, "The name shows an address at $shown, but it was sent from $fromDomain.",
                    SafetyNote.NAME_SHOWS_OTHER_ADDRESS, listOf(shown, fromDomain),
                )
            }
        }
        // Case-sensitive on purpose: "PayPal" or "PAYPAL" is a brand; "sign-ups" is not UPS.
        val brand = Domains.BRANDS.keys.firstOrNull { b -> listOf(b, b.uppercase()).any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(n) } }
        if (brand != null && !Domains.belongsTo(fromDomain, brand)) {
            return Check(
                CheckId.IMPERSONATION, Status.WARN, "The name says “$brand”, but it was sent from $fromDomain.",
                SafetyNote.NAME_SAYS_BRAND, listOf(brand, fromDomain),
            )
        }
        return Check(CheckId.IMPERSONATION, Status.PASS, "The sender's name matches their address.", SafetyNote.NAME_MATCHES)
    }

    // ---- Lookalike domains ----

    private fun lookalike(fromDomain: String): Check {
        if (fromDomain.split('.').any { it.startsWith("xn--") }) {
            val shown = runCatching { IDN.toUnicode(fromDomain) }.getOrDefault(fromDomain)
            return Check(
                CheckId.LOOKALIKE, Status.WARN, "The sender's domain uses special characters ($shown) that can imitate other letters.",
                SafetyNote.DOMAIN_SPECIAL_CHARACTERS, listOf(shown),
            )
        }
        Domains.imitates(fromDomain)?.let { (real, strong) ->
            // Character tricks and brand-plus-word are deliberate; a one-letter difference may be a real company.
            return Check(
                CheckId.LOOKALIKE, if (strong) Status.FAIL else Status.WARN, "$fromDomain looks like $real, but isn't.",
                SafetyNote.DOMAIN_IMITATES, listOf(fromDomain, real),
            )
        }
        return Check(CheckId.LOOKALIKE, Status.PASS, "The sender's domain doesn't imitate a well-known one.", SafetyNote.DOMAIN_OK)
    }

    // ---- Links whose text says one place but go to another ----

    private val domainInText = Regex("""(?i)\b((?:[a-z0-9-]+\.)+[a-z]{2,})\b""")

    fun linkIssues(html: String?): List<LinkIssue> {
        if (html.isNullOrBlank()) return emptyList()
        return Jsoup.parse(html).select("a[href]").mapNotNull { a ->
            val href = a.attr("href").trim()
            if (!href.startsWith("http", ignoreCase = true)) return@mapNotNull null
            val host = destinationHost(href) ?: return@mapNotNull null
            val text = a.text().trim()
            val claimed = domainInText.find(text)?.groupValues?.get(1)?.lowercase()
            val says = claimed?.let { "says $it but " }.orEmpty()
            when {
                host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) ->
                    LinkIssue(text, host, "${says}goes to a bare IP address", LinkProblem.BARE_IP, claimed)
                host.split('.').any { it.startsWith("xn--") } -> LinkIssue(
                    text, runCatching { IDN.toUnicode(host) }.getOrDefault(host), "${says}uses look-alike characters",
                    LinkProblem.LOOKALIKE_CHARACTERS, claimed,
                )
                else -> {
                    val shown = domainInText.find(text)?.groupValues?.get(1)?.lowercase() ?: return@mapNotNull null
                    if (Domains.registrable(shown) == Domains.registrable(host)) {
                        null
                    } else {
                        LinkIssue(text, host, "says $shown but goes to $host", LinkProblem.MISMATCH, shown)
                    }
                }
            }
        }.distinctBy { it.actualHost to it.text }
    }

    /**
     * Where a link really ends up. Calendar invitations and some mail services wrap every link in their own
     * redirect (google.com/url?q=…, Outlook "safe links"); the address inside is the real destination, and
     * judging the wrapper would flag every such link as lying about where it goes.
     */
    fun destinationHost(href: String): String? {
        var uri = runCatching { URI(href) }.getOrNull() ?: return null
        repeat(MAX_REDIRECT_DEPTH) { uri = wrappedDestination(uri) ?: return uri.host?.lowercase() }
        return uri.host?.lowercase()
    }

    /** The address a redirect link carries inside it, or null if [uri] isn't one of the known wrappers. */
    private fun wrappedDestination(uri: URI): URI? {
        val host = uri.host?.lowercase().orEmpty()
        val names = when {
            Domains.registrable(host) == "google.com" && uri.path == "/url" -> listOf("q", "url")
            host.endsWith(".safelinks.protection.outlook.com") -> listOf("url")
            else -> emptyList()
        }
        val inner = uri.rawQuery.orEmpty().split('&').map { it.substringBefore('=') to it.substringAfter('=', "") }
            .firstOrNull { (name, value) -> name in names && value.isNotEmpty() }?.second
        return inner?.let { runCatching { URI(URLDecoder.decode(it, "UTF-8")) }.getOrNull() }
            ?.takeIf { it.host != null && it.scheme?.startsWith("http", ignoreCase = true) == true }
    }

    private const val MAX_REDIRECT_DEPTH = 3

    private fun links(html: String?): Check {
        val issues = linkIssues(html)
        return if (issues.isEmpty()) {
            Check(CheckId.LINKS, Status.PASS, "Links go where they say.", SafetyNote.LINKS_OK)
        } else {
            // Newsletters often route links through click-trackers, so a mismatch alone is "be careful", not "danger".
            val n = issues.size
            Check(
                CheckId.LINKS, Status.FAIL, "${if (n == 1) "1 link goes" else "$n links go"} somewhere other than shown: it ${issues.first().reason}.",
                SafetyNote.LINKS_MISMATCH, listOf(n.toString()),
            )
        }
    }

    // ---- First contact + pressure to hand over secrets or money ----

    private val pressure = Regex(
        """(?i)\b(verify your (account|identity)|confirm your (account|identity|password)|password|account (has been |will be )?(suspended|locked|closed)|unusual (sign-?in|activity)|update your (payment|billing)|gift ?cards?|wire transfer|bank details|seed phrase)\b""",
    )

    private fun firstContact(input: SafetyInput): Check {
        if (!input.firstContact) return Check(CheckId.FIRST_CONTACT, Status.PASS, "You've had mail from this sender before.", SafetyNote.SENDER_KNOWN)
        val text = input.subject + " " + (input.plainText ?: input.html?.let { Jsoup.parse(it).text() }).orEmpty()
        return if (pressure.containsMatchIn(text)) {
            Check(
                CheckId.FIRST_CONTACT, Status.WARN, "It's the first message from this sender and it asks about passwords, accounts or payments.",
                SafetyNote.FIRST_CONTACT_PRESSURE,
            )
        } else {
            Check(CheckId.FIRST_CONTACT, Status.INFO, "First message from this sender.", SafetyNote.FIRST_CONTACT)
        }
    }
}

/** Just enough domain logic for the checks above. */
object Domains {
    /** Brands that are commonly impersonated → their real registrable domains. */
    val BRANDS: Map<String, List<String>> = mapOf(
        "PayPal" to listOf("paypal.com"),
        "Apple" to listOf("apple.com", "icloud.com"),
        "Microsoft" to listOf("microsoft.com", "outlook.com", "live.com", "office.com"),
        "Google" to listOf("google.com", "gmail.com", "youtube.com"),
        "Amazon" to listOf("amazon.com", "amazon.co.uk", "amazon.de", "amazon.fr", "amazon.es", "amazon.it", "amazonses.com", "amazonaws.com"),
        "Netflix" to listOf("netflix.com"),
        "DHL" to listOf("dhl.com", "dhl.de"),
        "FedEx" to listOf("fedex.com"),
        "UPS" to listOf("ups.com"),
        "Facebook" to listOf("facebook.com", "facebookmail.com", "meta.com"),
        "Instagram" to listOf("instagram.com", "mail.instagram.com"),
        "Coinbase" to listOf("coinbase.com"),
    )

    private val twoPartSuffixes = setOf("co.uk", "org.uk", "ac.uk", "com.au", "co.jp", "com.br", "co.nz", "co.za", "com.mx")

    fun registrable(host: String): String {
        val labels = host.lowercase().trimEnd('.').split('.')
        if (labels.size <= 2) return labels.joinToString(".")
        val lastTwo = labels.takeLast(2).joinToString(".")
        return if (lastTwo in twoPartSuffixes) labels.takeLast(3).joinToString(".") else lastTwo
    }

    fun belongsTo(domain: String, brand: String): Boolean {
        val reg = registrable(domain)
        return BRANDS[brand].orEmpty().any { reg == registrable(it) }
    }

    /**
     * The well-known domain [domain] imitates, and whether the imitation is deliberate ("strong":
     * paypa1.com, rnicrosoft.com, paypal-secure.com) or merely one letter off (could be a real company).
     */
    fun imitates(domain: String): Pair<String, Boolean>? {
        val reg = registrable(domain)
        val label = reg.substringBefore('.')
        for (real in BRANDS.values.flatten()) {
            val realReg = registrable(real)
            if (reg == realReg) return null
            val realLabel = realReg.substringBefore('.')
            if (realLabel.length < 4) continue // too short to judge (ups, dhl)
            val normalised = label.replace("rn", "m").replace('0', 'o').replace('1', 'l').replace('3', 'e').replace('5', 's')
            if (label == realLabel) continue
            val homoglyph = normalised == realLabel
            val brandPlusWord = label.split('-').contains(realLabel)
            if (homoglyph || brandPlusWord) return realReg to true
            if (editDistance(label, realLabel) == 1) return realReg to false
        }
        return null
    }

    private fun editDistance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        return d[a.length][b.length]
    }
}
