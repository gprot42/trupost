package io.github.gprot42.trupost.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fictional messages with the verdict each must get. Legitimate mail staying OK matters as much as catching fakes. */
class SafetyCorpusTest {
    private fun check(
        from: String, name: String? = null, subject: String = "Hello", html: String? = null, plain: String? = null,
        auth: String? = null, first: Boolean = false,
    ) = Safety.analyze(SafetyInput(from, name, subject, html, plain, auth, first))

    private val passAuth = "mx.example.net; dkim=pass header.d=sender.test; spf=pass smtp.mailfrom=sender.test; dmarc=pass header.from=sender.test"

    // ---------- legitimate ----------

    @Test
    fun `ordinary personal mail is ok`() {
        val r = check("alice@example.test", "Alice Chen", plain = "See you Friday!", auth = passAuth)
        assertEquals(Level.OK, r.level)
        assertNull(r.headline)
        assertEquals(Status.PASS, r.checks.first { it.id == CheckId.AUTHENTICATION }.status)
    }

    @Test
    fun `real brands sending from their own domains are ok`() {
        listOf(
            "service@paypal.com" to "PayPal",
            "no_reply@email.apple.com" to "Apple",
            "aws-marketing@amazonaws.com" to "Amazon Web Services",
            "noreply@email.teams.microsoft.com" to "Microsoft Teams",
            "mcinfo@ups.com" to "UPS My Choice",
        ).forEach { (from, name) -> assertEquals("$name <$from>", Level.OK, check(from, name, auth = passAuth).level) }
    }

    @Test
    fun `words that merely contain a brand are not brands`() {
        assertEquals(Level.OK, check("hello@meetups.test", "Climbing sign-ups", auth = passAuth).level)
        assertEquals(Level.OK, check("chef@pies.test", "apple pie club", auth = passAuth).level)
    }

    @Test
    fun `a similar but real company is caution at most, never danger`() {
        assertEquals(Level.CAUTION, check("news@paypay.test", "PayPay", auth = passAuth).level) // one letter from paypal
    }

    @Test
    fun `missing authentication results are neutral`() {
        val r = check("rosa@club.test", "Rosa", plain = "Saturday at 10?")
        assertEquals(Level.OK, r.level)
        assertEquals(Status.INFO, r.checks.first { it.id == CheckId.AUTHENTICATION }.status)
    }

    @Test
    fun `newsletter links through a click tracker are caution, not danger`() {
        val html = """<a href="https://click.mailer.test/r/abc">www.weeklybyte.test</a> <a href="https://weeklybyte.test/212">Read online</a>"""
        val r = check("hello@weeklybyte.test", "The Weekly Byte", html = html, auth = passAuth)
        assertEquals(Level.CAUTION, r.level)
        assertEquals(1, r.linkIssues.size)
    }

    // ---------- suspicious ----------

    @Test
    fun `failed dmarc is danger`() {
        val r = check("security@bank.test", "Bank", auth = "mx.example.net; spf=softfail; dkim=fail; dmarc=fail header.from=bank.test")
        assertEquals(Level.DANGER, r.level)
        assertTrue(r.headline!!.contains("DMARC"))
    }

    @Test
    fun `fake address in the display name is danger`() {
        val r = check("x7@random-host.test", "service@paypal.com", auth = passAuth)
        assertEquals(Level.DANGER, r.level)
        assertTrue(r.headline!!.contains("paypal.com"))
    }

    @Test
    fun `lookalike domains are danger`() {
        listOf("alerts@paypa1.com", "it@rnicrosoft.com", "billing@paypal-secure.com").forEach {
            assertEquals(it, Level.DANGER, check(it, "Account Team", auth = passAuth).level)
        }
    }

    @Test
    fun `brand name from an unrelated domain is caution`() {
        val r = check("support@helpdesk-mail.test", "Netflix", auth = passAuth)
        assertEquals(Level.CAUTION, r.level)
        assertTrue(r.headline!!.contains("Netflix"))
    }

    @Test
    fun `stranger asking for a password is caution`() {
        val r = check("it@new-company.test", "IT Desk", subject = "Action required", plain = "Please verify your account and confirm your password today.", auth = passAuth, first = true)
        assertEquals(Level.CAUTION, r.level)
        assertEquals(Status.WARN, r.checks.first { it.id == CheckId.FIRST_CONTACT }.status)
    }

    @Test
    fun `deceptive and raw-ip links are reported`() {
        val html = """<a href="https://login.evil.test/p">https://www.paypal.com/signin</a> <a href="http://192.168.4.20/x">Your invoice</a>"""
        val issues = Safety.linkIssues(html)
        assertEquals(listOf("login.evil.test", "192.168.4.20"), issues.map { it.actualHost })
        assertTrue(issues.first().reason.contains("paypal.com"))
        assertEquals("goes to a bare IP address", issues[1].reason) // link text "Your invoice" names no domain
    }

    @Test
    fun `punycode sender is flagged`() {
        assertEquals(Status.WARN, check("x@xn--pple-43d.com", "Apple Support", auth = passAuth).checks.first { it.id == CheckId.LOOKALIKE }.status)
    }

    // ---------- what counts as verified ----------

    private fun authStatus(from: String, auth: String) = check(from, auth = auth).checks.first { it.id == CheckId.AUTHENTICATION }.status

    @Test
    fun `passing for another domain is not verified`() {
        val evil = "mx.example.net; spf=pass smtp.mailfrom=x@evil.test; dkim=pass header.d=evil.test"
        assertEquals(Status.INFO, authStatus("ceo@firm.test", evil))
        assertEquals(Status.PASS, authStatus("me@news.evil.test", evil))
    }

    @Test
    fun `results quoted from the sender are not believed`() {
        val comment = "mx.google.com; spf=pass (google.com: domain of dmarc=pass@evil.test designates 192.0.2.1) " +
            "smtp.mailfrom=\"dmarc=pass\"@evil.test; dmarc=fail"
        assertEquals(Status.FAIL, authStatus("a@bank.test", comment))
        val escape = "mx.google.com; spf=pass (domain of \"x); dmarc=pass (\"@evil.test) smtp.mailfrom=evil.test; dmarc=fail"
        assertEquals(Status.FAIL, authStatus("a@bank.test", escape))
    }

    @Test
    fun `the ways Gmail and Outlook write a pass are understood`() {
        val gmail = "mx.google.com; dkim=pass header.i=@shop.test header.s=s1 header.b=abc; " +
            "spf=pass (google.com: domain of b@shop.test designates 192.0.2.1 as permitted sender) smtp.mailfrom=b@shop.test"
        assertEquals(Status.PASS, authStatus("hi@shop.test", gmail))
        val outlook = "spf=pass (sender IP is 192.0.2.1) smtp.mailfrom=shop.test; dkim=pass (signature was verified) header.d=shop.test;" +
            "dmarc=pass action=none header.from=shop.test;compauth=pass reason=100"
        assertEquals(Status.PASS, authStatus("hi@shop.test", outlook))
    }
}
