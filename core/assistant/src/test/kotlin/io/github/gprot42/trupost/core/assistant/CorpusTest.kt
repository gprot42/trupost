package io.github.gprot42.trupost.core.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * The Assistant's test corpus: fictional emails with the exact findings expected.
 * Negative cases matter as much as positive ones: a wrong card is worse than a missing one.
 */
class CorpusTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private val received = Instant.parse("2026-11-24T10:00:00Z")

    private fun mail(subject: String, from: String = "Sender", plain: String? = null, html: String? = null) =
        AssistantInput(subject, "noreply@sender.test", from, received, html, plain)

    private fun analyze(m: AssistantInput) = Assistant.analyze(m, zone)

    // ---------- schema.org ----------

    @Test
    fun `json-ld order with delivery becomes a package`() {
        val html = """
            <p>Your order shipped</p>
            <script type="application/ld+json">
            {"@context":"http://schema.org","@type":"Order","merchant":{"@type":"Organization","name":"Northwind"},
             "orderNumber":"NW-1001",
             "orderDelivery":{"@type":"ParcelDelivery","trackingNumber":"1Z999AA10123456784",
               "carrier":{"@type":"Organization","name":"UPS"},"expectedArrivalUntil":"2026-11-26T20:00:00+00:00",
               "itemShipped":{"@type":"Product","name":"Wireless headphones"}}}
            </script>"""
        val f = analyze(mail("Your order shipped", "Northwind", html = html)).single()
        assertEquals(Kind.PACKAGE, f.kind)
        assertEquals("1Z999AA10123456784", f.reference)
        assertEquals("Arriving Thu 26 Nov", f.title)
        assertEquals("Wireless headphones · Northwind · UPS", f.detail)
        assertEquals("https://www.ups.com/track?tracknum=1Z999AA10123456784", f.url)
        assertEquals(Source.SCHEMA_ORG, f.source)
    }

    @Test
    fun `json-ld flight reservation in a graph`() {
        val html = """<script type="application/ld+json">
            {"@graph":[{"@type":"FlightReservation","reservationNumber":"KX7Q2P",
              "reservationFor":{"@type":"Flight","flightNumber":"214","airline":{"@type":"Airline","iataCode":"SW"},
                "departureAirport":{"@type":"Airport","iataCode":"LHR"},"arrivalAirport":{"@type":"Airport","iataCode":"LIS"},
                "departureTime":"2026-12-12T07:40:00+00:00"}}]}</script>"""
        val f = analyze(mail("Trip confirmed", html = html)).single()
        assertEquals(Kind.FLIGHT, f.kind)
        assertEquals("LHR → LIS", f.title)
        assertEquals("SW 214 · Sat 12 Dec, 07:40", f.detail)
        assertEquals("KX7Q2P", f.reference)
    }

    @Test
    fun `json-ld hotel and invoice`() {
        val hotel = """<script type="application/ld+json">[{"@type":"LodgingReservation","reservationNumber":"H-77",
            "reservationFor":{"@type":"LodgingBusiness","name":"Casa do Rio"},"checkinTime":"2026-12-12T15:00:00+00:00"}]</script>"""
        assertEquals(listOf(Kind.HOTEL to "Casa do Rio"), analyze(mail("Booking", html = hotel)).map { it.kind to it.title })

        val bill = """<script type="application/ld+json">{"@type":"Invoice","provider":{"name":"City Power"},
            "paymentDueDate":"2026-12-02","totalPaymentDue":{"@type":"PriceSpecification","price":"64.20","priceCurrency":"EUR"}}</script>"""
        val f = analyze(mail("Your bill", html = bill)).single()
        assertEquals(Kind.BILL, f.kind)
        assertEquals("EUR 64.20 due", f.title)
        assertEquals("City Power · due Wed 2 Dec", f.detail)
    }

    @Test
    fun `broken json-ld falls back to text patterns without crashing`() {
        val html = """<script type="application/ld+json">{ not json</script><p>Shipped! Tracking 1Z999AA10123456784</p>"""
        assertEquals(listOf(Kind.PACKAGE), analyze(mail("Shipped", html = html)).map { it.kind })
    }

    // ---------- text patterns ----------

    @Test
    fun `ups number in a shipping email with eta`() {
        val f = analyze(mail("Your order has shipped", "Northwind Shipping", plain = "Tracking 1Z999AA10123456784 · Arriving Thursday by 8pm")).single()
        assertEquals("1Z999AA10123456784", f.reference)
        assertEquals("Arriving Thursday by 8pm", f.title)
        assertEquals(Source.PATTERN, f.source)
    }

    @Test
    fun `numeric tracking numbers need the carrier named`() {
        assertEquals(
            listOf("FedEx" to "123456789012"),
            analyze(mail("Shipped", plain = "Your FedEx tracking number is 123456789012.")).map { it.detail.substringAfterLast(" · ") to it.reference },
        )
        assertTrue(analyze(mail("Shipped", plain = "Your order 123456789012 has shipped.")).isEmpty())
    }

    @Test
    fun `invalid ups checksum is ignored`() {
        assertTrue(analyze(mail("Shipped", plain = "Tracking 1Z999AA10123456785 is on the way")).isEmpty())
    }

    @Test
    fun `flight from text with route, number and date`() {
        val plain = "You're going to Lisbon. Booking reference KX7Q2P. SW 214 Fri 12 Dec London (LHR) 07:40 Lisbon (LIS) 10:15. Your flight itinerary is attached."
        val f = analyze(mail("Your trip to Lisbon is confirmed", "SkyWays", plain = plain)).single()
        assertEquals(Kind.FLIGHT, f.kind)
        assertEquals("LHR → LIS", f.title)
        assertEquals("KX7Q2P", f.reference)
        assertEquals(Instant.parse("2026-12-12T07:40:00Z"), f.eventAt) // Lisbon is UTC in December
        assertTrue(f.detail.startsWith("SW 214"))
    }

    @Test
    fun `details in html are found even when the plain part is only a teaser`() {
        val html = "<h2>You're going to Lisbon</h2><p>Booking reference <b>KX7Q2P</b></p><table><tr><td>SW 214</td><td>Fri 12 Dec</td></tr>" +
            "<tr><td>London (LHR) 07:40</td><td>Lisbon (LIS) 10:15</td></tr></table><p>Your itinerary is attached.</p>"
        val f = analyze(mail("Your trip to Lisbon is confirmed", "SkyWays", plain = "Booking ref KX7Q2P · Fri 12 Dec", html = html)).single()
        assertEquals(Kind.FLIGHT to "LHR → LIS", f.kind to f.title)
    }

    @Test
    fun `bill from text with due date in the next year`() {
        val f = analyze(mail("Your bill is ready", "City Power", plain = "Amount due €64.20 · Due 2 January")).single()
        assertEquals(Kind.BILL, f.kind)
        assertEquals("€64.20", f.amount)
        assertEquals(2027, f.eventAt!!.atZone(zone).year)
    }

    @Test
    fun `receipt from text`() {
        val f = analyze(mail("Thanks for shopping", "Corner Bakery", plain = "Thank you for your order. Order total: £23.50")).single()
        assertEquals(Kind.RECEIPT to "£23.50", f.kind to f.amount)
    }

    // ---------- must NOT match ----------

    @Test
    fun `everyday mail stays quiet`() {
        val negatives = listOf(
            mail("Re: Dinner on Friday?", plain = "My flight was late so I'll be there at 8. Same place as usual."),
            mail("Pay bills faster", plain = "Our app helps you track every bill. Try invoice software from \$9.99 a month."),
            mail("Weekly digest", plain = "Ten links you might like, including a story about delivery robots."),
            mail("Design review notes", plain = "Thursday at 10 works. Ticket number 123456789012 is the one to look at."),
            mail("Re: Gear list", plain = "Bringing the rope, quickdraws and chalk. It cost me €12.00 at the shop."),
        )
        negatives.forEach { assertTrue("unexpected finding in '${it.subject}': ${analyze(it)}", analyze(it).isEmpty()) }
    }

    @Test
    fun `whole amounts with thousands are read in full`() {
        val f = analyze(mail("Your bill is ready", "City Power", plain = "Amount due \$1,234 · Due 2 January")).single()
        assertEquals("\$1,234", f.amount)
    }
}
