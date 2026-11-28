package io.github.gprot42.trupost.providers.carddav

import io.github.gprot42.trupost.core.common.NetworkRoute
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/** An address book on a CardDAV server. */
data class AddressBookInfo(val url: String, val name: String?)

/** One contact card as the server has it: where it lives, its version tag, and the vCard itself. */
data class FetchedCard(val url: String, val etag: String?, val vcard: String)

/** The server refused the user name or password. */
class CardDavAuthException(message: String) : IOException(message)

/**
 * A small, read-only CardDAV client (RFC 6352 on WebDAV, RFC 4918): finds a user's address books and fetches their
 * cards. It never changes anything on the server. Redirects are followed by hand so the password is only ever sent
 * to the server it was given for; plain http is refused unless [allowCleartext] (local test servers only).
 */
class CardDavClient(
    private val username: String,
    private val password: String,
    private val allowCleartext: Boolean = false,
    http: OkHttpClient? = null,
) {
    private val http = (http ?: OkHttpClient.Builder().proxySelector(NetworkRoute.proxySelector).build()).newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
    private val auth = Credentials.basic(username, password, Charsets.UTF_8)

    /**
     * The user's address books, found from [start]: a server name, the address of the account's home, or of one
     * address book. Follows the standard discovery steps: /.well-known/carddav, then the user's principal, then
     * the address book home.
     */
    fun discover(start: String): List<AddressBookInfo> {
        val url = parseUrl(start)
        // A server's front page may not speak WebDAV at all; then the well-known address is the way in.
        val first = try {
            propfind(url, 0, PROPS_DISCOVERY)
        } catch (e: HttpStatusException) {
            if (url.encodedPath != "/") throw e
            emptyList()
        }
        first.firstOrNull()?.takeIf { it.isAddressBook }?.let { return listOf(AddressBookInfo(it.url.toString(), it.displayName)) }

        // Only a bare server name ("https://example.org/") goes to the well-known address.
        val context = if (url.encodedPath == "/" && first.none { it.principal != null || it.home != null }) {
            wellKnown(url) ?: url
        } else {
            url
        }
        val here = if (context == url) first else propfind(context, 0, PROPS_DISCOVERY)
        val principal = here.firstOrNull()?.principal ?: context
        val home = here.firstOrNull()?.home ?: propfind(principal, 0, PROPS_DISCOVERY).firstOrNull()?.home ?: principal
        return propfind(home, 1, PROPS_DISCOVERY).filter { it.isAddressBook }
            .map { AddressBookInfo(it.url.toString(), it.displayName) }
            .distinctBy { it.url }
    }

    /** Every card in the book with its version tag, to see what changed since last time. */
    fun etags(book: String): Map<String, String?> {
        val url = parseUrl(book)
        return propfind(url, 1, PROPS_ETAG)
            .filterNot { it.isCollection || sameResource(it.url, url) }
            .associate { it.url.toString() to it.etag }
    }

    /** The cards at [urls], fetched in batches (addressbook-multiget), or one by one where that isn't supported. */
    fun fetch(book: String, urls: List<String>): List<FetchedCard> {
        val bookUrl = parseUrl(book)
        return urls.chunked(BATCH).flatMap { batch ->
            try {
                multiget(bookUrl, batch)
            } catch (@Suppress("SwallowedException") e: UnsupportedReportException) {
                // Not an error: this server only hands out cards one at a time.
                batch.mapNotNull { get(parseUrl(it)) }
            }
        }
    }

    private class UnsupportedReportException : IOException("addressbook-multiget not supported")

    private fun multiget(book: HttpUrl, urls: List<String>): List<FetchedCard> {
        val hrefs = urls.joinToString("") { "<d:href>${escape(parseUrl(it).encodedPath)}</d:href>" }
        val body = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<c:addressbook-multiget xmlns:d="DAV:" xmlns:c="$CARDDAV"><d:prop><d:getetag/><c:address-data/></d:prop>$hrefs</c:addressbook-multiget>"""
        val responses = try {
            send("REPORT", book, 1, body)
        } catch (e: HttpStatusException) {
            if (e.code in UNSUPPORTED) throw UnsupportedReportException() else throw e
        }
        return responses.mapNotNull { r -> r.addressData?.let { FetchedCard(r.url.toString(), r.etag, it) } }
    }

    private fun get(url: HttpUrl): FetchedCard? {
        val response = execute(Request.Builder().url(url).get())
        return response.use { r -> FetchedCard(url.toString(), r.header("ETag"), r.body?.string() ?: return null) }
    }

    private fun wellKnown(server: HttpUrl): HttpUrl? = runCatching {
        val url = server.resolve("/.well-known/carddav") ?: return null
        val found = propfind(url, 0, PROPS_DISCOVERY).firstOrNull()
        // The well-known address redirects to the context path; where it ended up is in the answer's href.
        found?.url
    }.getOrNull()

    private fun propfind(url: HttpUrl, depth: Int, props: String): List<DavResponse> =
        send("PROPFIND", url, depth, """<?xml version="1.0" encoding="utf-8"?>$PROPFIND_OPEN$props</d:prop></d:propfind>""")

    private class HttpStatusException(val code: Int) : IOException("CardDAV request failed: $code")

    private fun send(method: String, url: HttpUrl, depth: Int, body: String): List<DavResponse> {
        val request = Request.Builder().url(url).header("Depth", depth.toString())
            .method(method, body.toRequestBody(XML))
        execute(request).use { response ->
            if (response.code != MULTI_STATUS && !response.isSuccessful) throw HttpStatusException(response.code)
            val base = response.request.url
            return parse(response.body?.string().orEmpty(), base)
        }
    }

    /** Sends [builder], following up to [MAX_REDIRECTS] redirects by hand; the password goes only to the same host. */
    @Suppress("ThrowsCount") // refused, a broken redirect, and too many of them are different problems
    private fun execute(builder: Request.Builder): okhttp3.Response {
        var request = builder.build()
        val origin = request.url
        repeat(MAX_REDIRECTS) {
            checkScheme(request.url)
            val sameHost = request.url.host == origin.host && request.url.port == origin.port
            val authed = request.newBuilder().apply { if (sameHost) header("Authorization", auth) else removeHeader("Authorization") }.build()
            val response = http.newCall(authed).execute()
            if (response.code == UNAUTHORIZED) {
                response.close()
                throw CardDavAuthException("refused")
            }
            if (response.code !in REDIRECTS) return response
            val next = response.header("Location")?.let { request.url.resolve(it) }
            response.close()
            next ?: throw IOException("redirect without a location")
            request = request.newBuilder().url(next).build()
        }
        throw IOException("too many redirects")
    }

    private fun checkScheme(url: HttpUrl) {
        if (!url.isHttps && !allowCleartext) throw IOException("refusing to send a password without encryption (http)")
    }

    private fun parseUrl(s: String): HttpUrl {
        val trimmed = s.trim()
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        return withScheme.toHttpUrlOrNull()?.let { if (it.encodedPath.isEmpty()) it.newBuilder().encodedPath("/").build() else it }
            ?: throw IOException("not a server address: $s")
    }

    private fun sameResource(a: HttpUrl, b: HttpUrl) = a.host == b.host && a.encodedPath.trimEnd('/') == b.encodedPath.trimEnd('/')

    /** One &lt;response&gt; of a multistatus answer, with the properties that came back. */
    private class DavResponse(
        val url: HttpUrl,
        val etag: String?,
        val displayName: String?,
        val isCollection: Boolean,
        val isAddressBook: Boolean,
        val principal: HttpUrl?,
        val home: HttpUrl?,
        val addressData: String?,
    )

    private fun parse(xml: String, base: HttpUrl): List<DavResponse> {
        if (xml.isBlank()) return emptyList()
        // Checked here as well as in the parser settings: Android's parser doesn't honour all of them.
        if (DOCTYPE.containsMatchIn(xml)) throw IOException("refusing an answer with a document type declaration")
        val document = safeParser().parse(xml.byteInputStream(Charsets.UTF_8))
        return document.getElementsByTagNameNS(DAV, "response").elements().mapNotNull { r ->
            val href = r.child(DAV, "href")?.textContent?.trim() ?: return@mapNotNull null
            // Only properties the server found (status 200); missing ones come back as 404 and are skipped.
            val props = r.childrenNamed(DAV, "propstat").filter { it.child(DAV, "status")?.textContent.orEmpty().contains(" 200") }
                .mapNotNull { it.child(DAV, "prop") }
            fun prop(ns: String, name: String): Element? = props.firstNotNullOfOrNull { it.child(ns, name) }
            val type = prop(DAV, "resourcetype")
            DavResponse(
                url = base.resolve(href) ?: return@mapNotNull null,
                etag = prop(DAV, "getetag")?.textContent?.trim(),
                displayName = prop(DAV, "displayname")?.textContent?.trim()?.ifEmpty { null },
                isCollection = type?.child(DAV, "collection") != null,
                isAddressBook = type?.child(CARDDAV, "addressbook") != null,
                principal = prop(DAV, "current-user-principal")?.child(DAV, "href")?.textContent?.trim()?.let(base::resolve),
                home = prop(CARDDAV, "addressbook-home-set")?.child(DAV, "href")?.textContent?.trim()?.let(base::resolve),
                addressData = prop(CARDDAV, "address-data")?.textContent,
            )
        }
    }

    private companion object {
        const val DAV = "DAV:"
        const val CARDDAV = "urn:ietf:params:xml:ns:carddav"
        const val PROPS_DISCOVERY = "<d:resourcetype/><d:displayname/><d:current-user-principal/><c:addressbook-home-set/>"
        const val PROPS_ETAG = "<d:getetag/><d:resourcetype/>"
        const val PROPFIND_OPEN = """<d:propfind xmlns:d="DAV:" xmlns:c="$CARDDAV"><d:prop>"""
        const val MULTI_STATUS = 207
        const val UNAUTHORIZED = 401
        const val MAX_REDIRECTS = 6
        const val BATCH = 50
        const val TIMEOUT_SECONDS = 30L
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        val UNSUPPORTED = setOf(400, 403, 405, 415, 501)
        val XML = "application/xml; charset=utf-8".toMediaType()
        val DOCTYPE = Regex("<!DOCTYPE", RegexOption.IGNORE_CASE)

        fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        /** No document type declarations: a hostile server mustn't make the parser fetch or expand anything. */
        fun safeParser() = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }.newDocumentBuilder()

        fun org.w3c.dom.NodeList.elements(): List<Element> = (0 until length).mapNotNull { item(it) as? Element }

        fun Element.childrenNamed(ns: String, name: String): List<Element> =
            childNodes.elements().filter { it.namespaceURI == ns && it.localName == name }

        fun Element.child(ns: String, name: String): Element? = childrenNamed(ns, name).firstOrNull()
    }
}
