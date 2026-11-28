package io.github.gprot42.trupost.core.safety

/**
 * Takes tracking tags out of a link before it is opened: the query parameters that tell a website which email,
 * campaign or person a click came from (`utm_source`, `fbclid`, Mailchimp's `mc_eid`, HubSpot's `_hsenc` and so
 * on). Everything else in the link stays exactly as written, in its order and encoding, so the page is the same.
 *
 * Only names known to be used for tracking are removed, never generic ones like `id` or `ref` that a site may
 * need. Click-tracking addresses (`click.example.com/abc123`) carry their identifier in the address itself and
 * can't be cleaned this way.
 */
object LinkCleaner {
    /** The link as it will be opened, and the tag names taken out (empty when nothing was). */
    data class Cleaned(val url: String, val removed: List<String>)

    private val prefixes = listOf("utm_", "pk_", "mtm_", "hsa_", "oly_", "vero_", "__hs")

    private val names = setOf(
        // Ad and social click identifiers
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid", "li_fat_id",
        "igshid", "epik", "rdt_cid", "irclickid", "s_kwcid", "ef_id",
        // Email marketing platforms
        "mc_cid", "mc_eid", "_hsenc", "_hsmi", "hsctatracking", "mkt_tok", "ml_subscriber", "ml_subscriber_hash",
        "_kx", "ck_subscriber_id", "sc_cid", "rb_clickid", "wickedid", "trk_contact", "trk_msg", "trk_module", "trk_sid",
        "ss_email_id", "ss_campaign_id", "ss_campaign_name", "ss_campaign_sent_date", "ss_source", "email_source",
        "spm", "_bta_tid", "_bta_c", "vgo_ee",
        // Google Analytics cross-site linker
        "_ga", "_gl",
        "_openstat",
    )

    fun isTracking(name: String): Boolean {
        val n = name.lowercase()
        return n in names || prefixes.any { n.startsWith(it) }
    }

    fun clean(url: String): Cleaned {
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme != "http" && scheme != "https") return Cleaned(url, emptyList())
        val fragmentAt = url.indexOf('#').takeIf { it >= 0 } ?: url.length
        val queryAt = url.indexOf('?').takeIf { it in 0 until fragmentAt } ?: return Cleaned(url, emptyList())
        val base = url.substring(0, queryAt)
        val query = url.substring(queryAt + 1, fragmentAt)
        val fragment = url.substring(fragmentAt)
        val removed = mutableListOf<String>()
        val kept = query.split('&').filter { part ->
            val name = decode(part.substringBefore('='))
            val tracking = part.isNotEmpty() && isTracking(name)
            if (tracking) removed += name
            !tracking && part.isNotEmpty()
        }
        if (removed.isEmpty()) return Cleaned(url, emptyList())
        val rebuilt = base + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + fragment
        return Cleaned(rebuilt, removed)
    }

    private fun decode(name: String): String =
        runCatching { java.net.URLDecoder.decode(name, Charsets.UTF_8.name()) }.getOrDefault(name)
}
