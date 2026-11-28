package io.github.gprot42.trupost.core.data

import android.content.Context
import android.text.format.DateFormat
import io.github.gprot42.trupost.core.assistant.Kind
import io.github.gprot42.trupost.core.assistant.Label
import io.github.gprot42.trupost.core.assistant.Why
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A Today card's words in the phone's language. The extractors work in English and store what they found in
 * pieces (see core:assistant's Label and Why); this puts the pieces back together with translated text and dates
 * written the local way. Cards stored before that was possible keep their English.
 */
object AssistantText {
    private const val SEPARATOR = " · "

    fun localize(context: Context, card: AssistantCard): AssistantCard {
        if (card.plainDetail == null) return card
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val day = card.eventAt?.let { format(it, locale, "EEEdMMM") }
        val dayTime = card.eventAt?.let { format(it, locale, "EEEdMMM" + if (DateFormat.is24HourFormat(context)) "Hm" else "hma") }
        return card.copy(
            title = title(context, card, day),
            detail = detail(context, card, card.plainDetail, day, dayTime),
            reason = reason(context, card),
        )
    }

    private fun title(context: Context, card: AssistantCard, day: String?): String {
        val res = context.resources
        val onTheWay = res.getString(R.string.today_on_the_way)
        return when (card.label) {
            Label.ARRIVING -> day?.let { res.getString(R.string.today_arriving, it) } ?: onTheWay
            Label.ARRIVING_QUOTED -> card.labelArg?.let { res.getString(R.string.today_arriving, it) } ?: onTheWay
            Label.ON_THE_WAY -> onTheWay
            Label.FLIGHT -> res.getString(R.string.today_flight)
            Label.DUE -> res.getString(R.string.today_due, card.labelArg ?: card.amount.orEmpty())
            Label.AS_IS -> card.title
        }
    }

    private fun detail(context: Context, card: AssistantCard, plain: String, day: String?, dayTime: String?): String {
        val res = context.resources
        val parts = when (card.kind) {
            Kind.FLIGHT -> listOfNotNull(
                plain,
                dayTime,
                card.reference?.takeIf { card.why == Why.BOOKING_REFERENCE }?.let { res.getString(R.string.today_booking, it) },
            )
            Kind.HOTEL -> listOf(dayTime?.let { res.getString(R.string.today_check_in, it) } ?: res.getString(R.string.today_hotel))
            Kind.BILL -> listOfNotNull(plain, day?.let { res.getString(R.string.today_due_on, it) })
            Kind.PACKAGE, Kind.RECEIPT -> listOf(plain)
        }
        return parts.filter { it.isNotBlank() }.joinToString(SEPARATOR)
    }

    private fun reason(context: Context, card: AssistantCard): String {
        val res = context.resources
        val a = card.whyArgs
        fun arg(i: Int) = a.getOrNull(i).orEmpty()
        return when (card.why) {
            Why.SCHEMA_DELIVERY -> res.getString(R.string.today_why_schema_delivery)
            Why.SCHEMA_DELIVERY_CARRIER -> res.getString(R.string.today_why_schema_delivery_carrier, arg(0))
            Why.SCHEMA_ORDER -> res.getString(R.string.today_why_schema_order)
            Why.SCHEMA_FLIGHT -> res.getString(R.string.today_why_schema_flight)
            Why.SCHEMA_HOTEL -> res.getString(R.string.today_why_schema_hotel)
            Why.SCHEMA_BILL -> res.getString(R.string.today_why_schema_bill)
            Why.TRACKING_NUMBER -> res.getString(R.string.today_why_tracking, arg(0), arg(1))
            Why.BOOKING_REFERENCE -> res.getString(R.string.today_why_booking, arg(0))
            Why.BILL_AMOUNT -> res.getString(R.string.today_why_bill, arg(0))
            Why.RECEIPT_AMOUNT -> res.getString(R.string.today_why_receipt, arg(0))
            Why.UNKNOWN -> card.reason
        }
    }

    /** A date in the reader's own way of writing it, from a skeleton such as "EEEdMMM". */
    private fun format(at: Instant, locale: Locale, skeleton: String): String =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).withZone(ZoneId.systemDefault()).format(at)
}
