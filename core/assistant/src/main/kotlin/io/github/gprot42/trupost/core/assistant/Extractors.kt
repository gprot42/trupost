package io.github.gprot42.trupost.core.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Runs every extractor over one message. Structured data (schema.org) wins over text patterns
 * for the same kind, and duplicates (same kind + reference) are dropped.
 */
object Assistant {
    fun analyze(input: AssistantInput, zone: ZoneId = ZoneId.systemDefault()): List<Finding> {
        val text = Text.of(input)
        val structured = input.html?.let { SchemaOrg.extract(it, input, zone) }.orEmpty()
        val covered = structured.map { it.kind }.toSet()
        val patterns = buildList {
            if (Kind.PACKAGE !in covered) addAll(Tracking.extract(text, input))
            if (Kind.FLIGHT !in covered) addAll(Flights.extract(text, input, zone))
            if (Kind.BILL !in covered && Kind.RECEIPT !in covered) addAll(Money.extract(text, input, zone))
        }
        return (structured + patterns).distinctBy { it.kind to (it.reference ?: it.title) }
    }
}

/**
 * Text for pattern matching: subject + plain part + HTML part, whitespace collapsed.
 * Both parts are read because senders often put a one-line teaser in the plain part and the details in HTML.
 */
internal object Text {
    private val spaces = Regex("[ \\t\\u00A0]+")

    fun of(input: AssistantInput): String {
        val htmlText = input.html?.let { Jsoup.parse(it).apply { select("script, style").remove() }.text() }
        val parts = listOfNotNull(input.subject, input.plainText?.takeIf { it.isNotBlank() }, htmlText?.takeIf { it.isNotBlank() })
        return parts.joinToString("\n").replace(spaces, " ")
    }
}

/** Lenient date/time reading for the formats mail actually uses. Missing years are inferred from the receive date. */
internal object Dates {
    private val months = (1..12).associateBy { java.time.Month.of(it).getDisplayName(TextStyle.SHORT, Locale.ENGLISH).lowercase() }
    private val dayMonth = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?(?:,?\s+(\d{4}))?""", RegexOption.IGNORE_CASE)
    private val monthDay = Regex("""\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?""", RegexOption.IGNORE_CASE)
    private val time = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")

    fun iso(s: String?, zone: ZoneId): Instant? {
        if (s.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(s).toInstant() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(s).toInstant() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s).atZone(zone).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(s.take(10)).atStartOfDay(zone).toInstant() }.getOrNull()
    }

    /** First date in [text] (with time if one follows within a few characters). */
    fun find(text: String, received: Instant, zone: ZoneId): Instant? {
        val (date, end) = dayMonth.find(text)?.let { m ->
            build(m.groupValues[1].toInt(), m.groupValues[2], m.groupValues[3], received, zone) to m.range.last
        } ?: monthDay.find(text)?.let { m ->
            build(m.groupValues[2].toInt(), m.groupValues[1], m.groupValues[3], received, zone) to m.range.last
        } ?: return null
        date ?: return null
        val t = time.find(text.substring(end + 1, minOf(text.length, end + 20)))
        val lt = t?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) } ?: LocalTime.of(9, 0)
        return date.atTime(lt).atZone(zone).toInstant()
    }

    private fun build(day: Int, month: String, year: String, received: Instant, zone: ZoneId): LocalDate? {
        val m = months[month.take(3).lowercase()] ?: return null
        val receivedDate = received.atZone(zone).toLocalDate()
        if (year.isNotEmpty()) return runCatching { LocalDate.of(year.toInt(), m, day) }.getOrNull()
        // No year: the next such date on or after a week before the email arrived.
        val candidate = runCatching { LocalDate.of(receivedDate.year, m, day) }.getOrNull() ?: return null
        return if (candidate.isBefore(receivedDate.minusDays(7))) candidate.plusYears(1) else candidate
    }

    fun short(i: Instant, zone: ZoneId): String =
        DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH).format(i.atZone(zone))
}

/** schema.org JSON-LD (the markup Gmail and others ask senders to embed for exactly this). */
internal object SchemaOrg {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    fun extract(html: String, input: AssistantInput, zone: ZoneId): List<Finding> {
        val blocks = Jsoup.parse(html).select("script[type=application/ld+json]").map { it.data() }
        return blocks.flatMap { raw ->
            val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return@flatMap emptyList()
            nodes(root).mapNotNull { node -> finding(node, input, zone) }
        }
    }

    /** Flattens arrays and @graph so each typed object is visited once. */
    private fun nodes(e: JsonElement): List<JsonObject> = when (e) {
        is JsonArray -> e.flatMap(::nodes)
        is JsonObject -> listOf(e) + (e["@graph"]?.let(::nodes).orEmpty())
        else -> emptyList()
    }

    private fun JsonObject.type(): String = (this["@type"] as? JsonPrimitive)?.contentOrNull
        ?: (this["@type"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    private fun JsonObject.str(vararg path: String): String? {
        var cur: JsonElement = this
        for (p in path) cur = (cur as? JsonObject)?.get(p) ?: return null
        return when (cur) {
            is JsonPrimitive -> cur.contentOrNull
            is JsonObject -> cur.str("name")
            else -> null
        }
    }

    private fun JsonObject.obj(name: String): JsonObject? = when (val v = this[name]) {
        is JsonObject -> v
        is JsonArray -> v.firstOrNull() as? JsonObject
        else -> null
    }

    private fun finding(n: JsonObject, input: AssistantInput, zone: ZoneId): Finding? = when (n.type()) {
        "ParcelDelivery" -> parcel(n, input, zone, viaOrder = null)
        "Order" -> n.obj("orderDelivery")?.let { parcel(it, input, zone, viaOrder = n) } ?: order(n, input)
        "FlightReservation" -> flight(n, zone)
        "LodgingReservation" -> hotel(n, zone)
        "Invoice" -> invoice(n, input, zone)
        else -> null
    }

    private fun parcel(n: JsonObject, input: AssistantInput, zone: ZoneId, viaOrder: JsonObject?): Finding {
        val carrier = n.str("carrier") ?: n.str("provider")
        val tracking = n.str("trackingNumber")
        val item = n.obj("itemShipped")?.str("name") ?: n.obj("partOfOrder")?.obj("acceptedOffer")?.obj("itemOffered")?.str("name")
        val arrives = Dates.iso(n.str("expectedArrivalUntil") ?: n.str("expectedArrivalFrom"), zone)
        val merchant = viaOrder?.str("merchant") ?: n.obj("partOfOrder")?.str("merchant") ?: input.fromName
        return Finding(
            kind = Kind.PACKAGE,
            title = arrives?.let { "Arriving ${Dates.short(it, zone).substringBefore(',')}" } ?: "Package on the way",
            detail = listOfNotNull(item, merchant, carrier).distinct().joinToString(" · "),
            eventAt = arrives,
            reference = tracking,
            amount = null,
            url = n.str("trackingUrl") ?: tracking?.let { Tracking.urlFor(carrier, it) },
            source = Source.SCHEMA_ORG,
            reason = "The sender included structured delivery details${carrier?.let { " from $it" }.orEmpty()}.",
            label = if (arrives != null) Label.ARRIVING else Label.ON_THE_WAY,
            why = if (carrier != null) Why.SCHEMA_DELIVERY_CARRIER else Why.SCHEMA_DELIVERY,
            whyArgs = listOfNotNull(carrier),
        )
    }

    private fun order(n: JsonObject, input: AssistantInput): Finding? {
        val price = n.str("price") ?: n.obj("acceptedOffer")?.str("price") ?: n.obj("totalPrice")?.str("price") ?: return null
        val currency = n.str("priceCurrency") ?: n.obj("acceptedOffer")?.str("priceCurrency").orEmpty()
        val merchant = n.str("merchant") ?: input.fromName ?: input.fromAddress
        return Finding(
            Kind.RECEIPT, "$currency $price".trim(), merchant, input.receivedAt, n.str("orderNumber"), "$currency $price".trim(), null,
            Source.SCHEMA_ORG, "The sender included a structured order receipt.", why = Why.SCHEMA_ORDER,
        )
    }

    private fun flight(n: JsonObject, zone: ZoneId): Finding? {
        val f = n.obj("reservationFor") ?: return null
        val from = f.obj("departureAirport")?.let { it.str("iataCode") ?: it.str("name") }
        val to = f.obj("arrivalAirport")?.let { it.str("iataCode") ?: it.str("name") }
        val number = listOfNotNull(f.obj("airline")?.str("iataCode"), f.str("flightNumber")).joinToString(" ").ifBlank { null }
        val departs = Dates.iso(f.str("departureTime"), zone)
        return Finding(
            Kind.FLIGHT,
            title = listOfNotNull(from, to).joinToString(" → ").ifBlank { "Flight" },
            detail = listOfNotNull(number, departs?.let { Dates.short(it, zone) }).joinToString(" · "),
            eventAt = departs,
            reference = n.str("reservationNumber"),
            amount = null, url = null,
            source = Source.SCHEMA_ORG,
            reason = "The airline included structured flight details.",
            label = if (from == null && to == null) Label.FLIGHT else Label.AS_IS,
            why = Why.SCHEMA_FLIGHT,
            plainDetail = number.orEmpty(),
        )
    }

    private fun hotel(n: JsonObject, zone: ZoneId): Finding? {
        val place = n.obj("reservationFor")?.str("name") ?: return null
        val checkin = Dates.iso(n.str("checkinTime") ?: n.str("checkinDate"), zone)
        return Finding(
            Kind.HOTEL, place, checkin?.let { "Check-in ${Dates.short(it, zone)}" } ?: "Hotel booking", checkin,
            n.str("reservationNumber"), null, null, Source.SCHEMA_ORG, "The sender included a structured hotel booking.",
            why = Why.SCHEMA_HOTEL, plainDetail = "",
        )
    }

    private fun invoice(n: JsonObject, input: AssistantInput, zone: ZoneId): Finding? {
        val due = n.obj("totalPaymentDue") ?: n.obj("minimumPaymentDue")
        val price = due?.str("price") ?: return null
        val amount = "${due.str("priceCurrency").orEmpty()} $price".trim()
        val dueAt = Dates.iso(n.str("paymentDueDate"), zone)
        val provider = n.str("provider") ?: input.fromName ?: input.fromAddress
        return Finding(
            Kind.BILL, "$amount due", listOfNotNull(provider, dueAt?.let { "due ${Dates.short(it, zone).substringBefore(',')}" }).joinToString(" · "),
            dueAt, n.str("accountId"), amount, null, Source.SCHEMA_ORG, "The sender included a structured bill.",
            label = Label.DUE, labelArg = amount, why = Why.SCHEMA_BILL, plainDetail = provider,
        )
    }
}

/** Carrier tracking numbers. Generic numeric formats only count when the carrier is named nearby. */
internal object Tracking {
    private val ups = Regex("""\b1Z[0-9A-Z]{16}\b""")
    private val fedex = Regex("""\b(\d{12}|\d{15})\b""")
    private val usps = Regex("""\b(9[2-5]\d{18,20})\b""")
    private val dhl = Regex("""\b(\d{10})\b""")
    private val shipping = Regex("""(?i)\b(shipped|on (?:its|the) way|out for delivery|tracking|track your|dispatched|delivery)\b""")
    private val eta = Regex("""(?i)(?:arriv(?:es|ing)|estimated delivery(?: date)?:?|expected(?: delivery)?:?|delivery by)\s+([A-Za-z]+(?:,? (?:by )?\d{1,2}(?::\d{2})?\s?(?:am|pm)?)?)""")

    fun urlFor(carrier: String?, number: String): String? = when {
        number.startsWith("1Z") || carrier.orEmpty().contains("UPS", true) -> "https://www.ups.com/track?tracknum=$number"
        carrier.orEmpty().contains("FedEx", true) -> "https://www.fedex.com/fedextrack/?trknbr=$number"
        carrier.orEmpty().contains("USPS", true) -> "https://tools.usps.com/go/TrackConfirmAction?tLabels=$number"
        carrier.orEmpty().contains("DHL", true) -> "https://www.dhl.com/global-en/home/tracking.html?tracking-id=$number"
        else -> null
    }

    fun upsValid(t: String): Boolean {
        if (!ups.matches(t)) return false
        var sum = 0
        t.substring(2, 17).forEachIndexed { i, c ->
            val v = if (c.isDigit()) c - '0' else (c.code - 63) % 10
            sum += if (i % 2 == 1) v * 2 else v
        }
        return (10 - sum % 10) % 10 == t[17] - '0'
    }

    fun extract(text: String, input: AssistantInput): List<Finding> {
        if (!shipping.containsMatchIn(text)) return emptyList()
        val found = mutableListOf<Pair<String, String>>() // carrier, number
        ups.findAll(text).map { it.value }.filter(::upsValid).forEach { found += "UPS" to it }
        fun near(word: String, m: MatchResult) = text.substring(maxOf(0, m.range.first - 120), minOf(text.length, m.range.last + 120)).contains(word, true)
        usps.findAll(text).filter { near("USPS", it) }.forEach { found += "USPS" to it.value }
        fedex.findAll(text).filter { near("FedEx", it) }.forEach { found += "FedEx" to it.value }
        dhl.findAll(text).filter { near("DHL", it) }.forEach { found += "DHL" to it.value }
        val etaText = eta.find(text)?.groupValues?.get(1)?.trim()
        return found.distinctBy { it.second }.map { (carrier, number) ->
            Finding(
                Kind.PACKAGE,
                title = etaText?.let { "Arriving $it" } ?: "Package on the way",
                detail = listOfNotNull(input.fromName, carrier).joinToString(" · "),
                eventAt = null,
                reference = number,
                amount = null,
                url = urlFor(carrier, number),
                source = Source.PATTERN,
                reason = "Found a $carrier tracking number (${number.take(6)}…) in a shipping email.",
                label = if (etaText != null) Label.ARRIVING_QUOTED else Label.ON_THE_WAY,
                labelArg = etaText,
                why = Why.TRACKING_NUMBER,
                whyArgs = listOf(carrier, number.take(6) + "…"),
            )
        }
    }
}

/** Flights from text: needs travel wording, a booking reference, and a flight number. */
internal object Flights {
    private val travel = Regex("""(?i)\b(flight|boarding|itinerary|departure|depart|e-?ticket)\b""")
    private val ref = Regex("""(?i)\b(?:booking (?:ref(?:erence)?|code)|confirmation (?:code|number)|record locator|PNR)\s*[:#]?\s*([A-Z0-9]{6})\b""")
    private val flightNo = Regex("""\b([A-Z]{2}|[A-Z]\d|\d[A-Z])\s?(\d{1,4})\b""")
    private val route = Regex("""\(([A-Z]{3})\)[^()]{0,40}?\(([A-Z]{3})\)|\b([A-Z]{3})\s*(?:→|->|–|-|to)\s*([A-Z]{3})\b""")

    fun extract(text: String, input: AssistantInput, zone: ZoneId): List<Finding> {
        if (!travel.containsMatchIn(text)) return emptyList()
        val booking = ref.find(text)?.groupValues?.get(1) ?: return emptyList()
        // Skip "AM 10"/"PM 7" from times, and anything inside the booking reference itself.
        val flight = flightNo.findAll(text)
            .firstOrNull { it.groupValues[1] !in setOf("AM", "PM") && !booking.contains(it.value.replace(" ", "")) }
            ?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
        val r = route.find(text)
        val (from, to) = r?.let { (it.groupValues[1].ifEmpty { it.groupValues[3] }) to (it.groupValues[2].ifEmpty { it.groupValues[4] }) } ?: (null to null)
        val when_ = Dates.find(text.substringAfter(booking), input.receivedAt, zone)
        return listOf(
            Finding(
                Kind.FLIGHT,
                title = if (from != null && to != null) "$from → $to" else input.subject.take(60),
                detail = listOfNotNull(flight, when_?.let { Dates.short(it, zone) }, "Booking $booking").joinToString(" · "),
                eventAt = when_,
                reference = booking,
                amount = null, url = null,
                source = Source.PATTERN,
                reason = "Found a booking reference ($booking) in a flight email.",
                why = Why.BOOKING_REFERENCE,
                whyArgs = listOf(booking),
                plainDetail = flight.orEmpty(),
            ),
        )
    }
}

/** Bills and receipts from text: needs the right wording and an amount of money. */
internal object Money {
    /** "1,234", "1,234.56" or "64.20", and never only the start of a longer number. */
    private const val NUMBER = """(\d{1,3}(?:[,.]\d{3})+(?:[.,]\d{2})?(?!\d)|\d+[.,]\d{2}(?!\d))"""
    private val amountRe = Regex("""(?:([$€£])\s?$NUMBER|$NUMBER\s?(EUR|USD|GBP))""")
    private val billWords = Regex("""(?i)\b(amount due|payment due|bill is ready|statement is ready|balance due|total due)\b""")
    private val invoiceWord = Regex("""(?i)\binvoice\b""")
    private val receiptWords = Regex("""(?i)\b(receipt|order confirmation|thank you for your order|order total|payment received|you paid)\b""")
    private val dueRe = Regex("""(?i)\bdue(?: on| by| date:?)?\s+(.{3,25})""")

    fun extract(text: String, input: AssistantInput, zone: ZoneId): List<Finding> {
        // "Invoice" alone is common in marketing ("invoice software from $9.99"); it needs a due date too.
        val isBill = billWords.containsMatchIn(text) || (invoiceWord.containsMatchIn(text) && dueRe.containsMatchIn(text))
        val isReceipt = !isBill && receiptWords.containsMatchIn(text)
        if (!isBill && !isReceipt) return emptyList()
        val m = amountRe.find(text) ?: return emptyList()
        val amount = if (m.groupValues[1].isNotEmpty()) "${m.groupValues[1]}${m.groupValues[2]}" else "${m.groupValues[4]} ${m.groupValues[3]}"
        val who = input.fromName ?: input.fromAddress
        return if (isBill) {
            val due = dueRe.find(text)?.let { Dates.find(it.groupValues[1], input.receivedAt, zone) }
            listOf(
                Finding(
                    Kind.BILL, "$amount due", listOfNotNull(who, due?.let { "due ${Dates.short(it, zone).substringBefore(',')}" }).joinToString(" · "),
                    due, null, amount, null, Source.PATTERN, "Mentions a bill and an amount ($amount).",
                    label = Label.DUE, labelArg = amount, why = Why.BILL_AMOUNT, whyArgs = listOf(amount), plainDetail = who,
                ),
            )
        } else {
            listOf(
                Finding(
                    Kind.RECEIPT, amount, who, input.receivedAt, null, amount, null, Source.PATTERN, "Looks like a receipt for $amount.",
                    why = Why.RECEIPT_AMOUNT, whyArgs = listOf(amount),
                ),
            )
        }
    }
}
