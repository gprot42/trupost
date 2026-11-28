package io.github.gprot42.trupost.core.html

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Spots tracking pixels: tiny or hidden remote images, images from known tracking hosts,
 * and image URLs shaped like open-trackers. Trackers are removed even when the user loads images.
 */
object Trackers {
    data class Report(
        /** Distinct hosts of the trackers found, for display ("list-manage.com, sendgrid.net"). */
        val trackerHosts: List<String>,
        val trackerCount: Int,
        /** Remote images that aren't trackers (content images like logos and photos). */
        val contentImages: Int,
    )

    /** Hosts (and their subdomains) that exist to track opens and clicks. */
    private val KNOWN_HOSTS = listOf(
        "list-manage.com", "mailchimp.com", "sendgrid.net", "mandrillapp.com", "mailgun.org", "mailgun.net",
        "hubspotemail.net", "hubspotlinks.com", "hs-analytics.net", "convertkit-mail.com", "ck.page",
        "mailtrack.io", "yesware.com", "mixmax.com", "streak.com", "bananatag.com", "getnotify.com",
        "exacttarget.com", "returnpath.net", "litmus.com", "emltrk.com", "pardot.com", "marketo.com",
        "mktoweb.com", "klaviyo.com", "customer.io", "intercom-mail.com", "sparkpostmail.com", "rs6.net",
        "constantcontact.com", "campaign-archive.com", "superhuman.com", "mailtrack.co",
    )
    private val PATH = Regex("""(?i)(/open(ed)?\b|/track(ing)?/|/pixel|/beacon|/wf/open|/e/o/|/o\.(gif|png)|/t\.(gif|png)|/1x1|/spacer\.gif)""")
    private val HIDDEN_STYLE = Regex("""(?i)(display\s*:\s*none|visibility\s*:\s*hidden|opacity\s*:\s*0(\.0+)?\s*(;|$)|(width|height)\s*:\s*[01]px)""")

    fun scan(html: String): Report {
        val imgs = Jsoup.parse(html).select("img[src]").filter { remote(it.attr("src")) }
        val trackers = imgs.filter(::isTracker)
        return Report(
            trackerHosts = trackers.mapNotNull { host(it.attr("src")) }.distinct(),
            trackerCount = trackers.size,
            contentImages = imgs.size - trackers.size,
        )
    }

    fun isTracker(img: Element): Boolean {
        val src = img.attr("src")
        if (!remote(src)) return false
        val w = img.attr("width").trim().removeSuffix("px").toIntOrNull()
        val h = img.attr("height").trim().removeSuffix("px").toIntOrNull()
        if ((w != null && w <= 2) || (h != null && h <= 2)) return true
        if (HIDDEN_STYLE.containsMatchIn(img.attr("style"))) return true
        val host = host(src) ?: return false
        if (KNOWN_HOSTS.any { host == it || host.endsWith(".$it") }) return true
        return PATH.containsMatchIn(runCatching { URI(src).path }.getOrNull().orEmpty())
    }

    private fun remote(src: String) = src.startsWith("http://", ignoreCase = true) || src.startsWith("https://", ignoreCase = true)

    fun host(url: String): String? = runCatching { URI(url.trim()).host?.lowercase()?.removePrefix("www.") }.getOrNull()
}
