package io.github.gprot42.trupost.providers.carddav

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue

/** CardDAV discovery and fetching against a scripted server that answers the way common servers do. */
class CardDavClientTest {
    private val server = MockWebServer()
    private val seen = ConcurrentLinkedQueue<RecordedRequest>()
    private var multigetSupported = true

    private fun ms(vararg responses: String) =
        """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav">${responses.joinToString("")}</d:multistatus>"""

    private fun response(href: String, props: String) =
        "<d:response><d:href>$href</d:href><d:propstat><d:prop>$props</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"

    private val principal = "<d:current-user-principal><d:href>/dav/principals/me/</d:href></d:current-user-principal>"
    private val addressBookType = "<d:resourcetype><d:collection/><c:addressbook/></d:resourcetype>"
    private val alice = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Alice Example\r\nEMAIL;TYPE=work:alice@example.org\r\nEND:VCARD\r\n"
    private val bob = "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Bob\r\nitem1.EMAIL:bob@example.org\r\nEND:VCARD\r\n"

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                if (request.getHeader("Authorization") == null) return MockResponse().setResponseCode(401)
                return when {
                    request.path == "/.well-known/carddav" -> MockResponse().setResponseCode(301).setHeader("Location", "/dav/")
                    request.path == "/" -> MockResponse().setResponseCode(405)
                    request.path == "/dav/" -> multi(ms(response("/dav/", principal)))
                    request.path == "/dav/principals/me/" ->
                        multi(ms(response("/dav/principals/me/", "<c:addressbook-home-set><d:href>/dav/books/me/</d:href></c:addressbook-home-set>")))
                    request.path == "/dav/books/me/" -> multi(
                        ms(
                            response("/dav/books/me/", "<d:resourcetype><d:collection/></d:resourcetype>"),
                            response("/dav/books/me/default/", "$addressBookType<d:displayname>Personal</d:displayname>"),
                            response("/dav/books/me/calendar/", "<d:resourcetype><d:collection/></d:resourcetype>"),
                        ),
                    )
                    request.method == "PROPFIND" && request.path == "/dav/books/me/default/" -> multi(
                        ms(
                            response("/dav/books/me/default/", "<d:getetag/><d:resourcetype><d:collection/><c:addressbook/></d:resourcetype>"),
                            response("/dav/books/me/default/alice.vcf", "<d:getetag>\"a1\"</d:getetag><d:resourcetype/>"),
                            response("/dav/books/me/default/bob.vcf", "<d:getetag>\"b1\"</d:getetag><d:resourcetype/>"),
                        ),
                    )
                    request.method == "REPORT" && multigetSupported -> multi(
                        ms(
                            response("/dav/books/me/default/alice.vcf", "<d:getetag>\"a1\"</d:getetag><c:address-data>$alice</c:address-data>"),
                            response("/dav/books/me/default/bob.vcf", "<d:getetag>\"b1\"</d:getetag><c:address-data>$bob</c:address-data>"),
                        ),
                    )
                    request.method == "REPORT" -> MockResponse().setResponseCode(501)
                    request.path == "/dav/books/me/default/alice.vcf" -> MockResponse().setBody(alice).setHeader("ETag", "\"a1\"")
                    request.path == "/dav/books/me/default/bob.vcf" -> MockResponse().setBody(bob).setHeader("ETag", "\"b1\"")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun multi(body: String) = MockResponse().setResponseCode(207).setHeader("Content-Type", "application/xml").setBody(body)

    private fun client(password: String = "secret") = CardDavClient("me", password, allowCleartext = true)

    private val root get() = server.url("/").toString()

    @Test
    fun findsTheAddressBooksFromTheServerName() {
        val books = client().discover(root)
        assertEquals(listOf(AddressBookInfo(server.url("/dav/books/me/default/").toString(), "Personal")), books)
        // The well-known redirect kept the method: PROPFIND, not GET.
        assertTrue(seen.any { it.path == "/dav/" && it.method == "PROPFIND" })
    }

    @Test
    fun aBookAddressIsUsedAsItIs() {
        val book = server.url("/dav/books/me/default/").toString()
        val found = client().discover(book)
        assertEquals(1, found.size)
        assertEquals(book, found.single().url)
    }

    @Test
    fun fetchesCardsInBatches() {
        val book = server.url("/dav/books/me/default/").toString()
        val tags = client().etags(book)
        assertEquals(setOf(server.url("/dav/books/me/default/alice.vcf").toString(), server.url("/dav/books/me/default/bob.vcf").toString()), tags.keys)
        assertEquals("\"a1\"", tags[server.url("/dav/books/me/default/alice.vcf").toString()])
        val cards = client().fetch(book, tags.keys.toList())
        assertEquals(2, cards.size)
        val people = cards.flatMap { VCard.parse(it.vcard) }
        assertEquals(setOf("alice@example.org", "bob@example.org"), people.flatMap { it.emails }.toSet())
        assertEquals(1, seen.count { it.method == "REPORT" })
        assertTrue(seen.first { it.method == "REPORT" }.body.readUtf8().contains("<d:href>/dav/books/me/default/alice.vcf</d:href>"))
    }

    @Test
    fun fallsBackToOneByOneWithoutMultiget() {
        multigetSupported = false
        val book = server.url("/dav/books/me/default/").toString()
        val cards = client().fetch(book, client().etags(book).keys.toList())
        assertEquals(2, cards.size)
        assertEquals("\"a1\"", cards.first { it.url.endsWith("alice.vcf") }.etag)
    }

    @Test
    fun aWrongPasswordSaysSo() {
        val refusing = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(401)
            }
            start()
        }
        try {
            assertThrows(CardDavAuthException::class.java) { client("wrong").discover(refusing.url("/").toString()) }
        } finally {
            refusing.shutdown()
        }
    }

    @Test
    fun thePasswordIsNotSentToAnotherServer() {
        val elsewhere = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request
                    return MockResponse().setResponseCode(207).setBody(ms())
                }
            }
            start()
        }
        try {
            val redirecting = MockWebServer().apply {
                dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest) =
                        MockResponse().setResponseCode(307).setHeader("Location", elsewhere.url("/dav/").toString())
                }
                start()
            }
            runCatching { client().discover(redirecting.url("/book/").toString()) }
            redirecting.shutdown()
            val arrived = seen.last()
            assertEquals("/dav/", arrived.path)
            assertNull(arrived.getHeader("Authorization"))
        } finally {
            elsewhere.shutdown()
        }
    }

    @Test
    fun plainHttpIsRefusedUnlessAllowed() {
        assertThrows(IOException::class.java) { CardDavClient("me", "secret").discover(root) }
        assertTrue(seen.isEmpty())
    }

    /** A hostile server's document type declaration is refused, not fetched or expanded. */
    @Test
    fun documentTypeDeclarationsAreRefused() {
        val hostile = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(207).setBody(
                    """<?xml version="1.0"?><!DOCTYPE d [<!ENTITY x SYSTEM "file:///etc/passwd">]>""" +
                        """<d:multistatus xmlns:d="DAV:"><d:response><d:href>/x/</d:href><d:propstat><d:prop><d:displayname>&x;</d:displayname>""" +
                        """<d:resourcetype><d:collection/><c:addressbook xmlns:c="urn:ietf:params:xml:ns:carddav"/></d:resourcetype></d:prop>""" +
                        """<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>""",
                )
            }
            start()
        }
        try {
            val result = runCatching { client().discover(hostile.url("/x/").toString()) }
            assertTrue("parsed a DOCTYPE: ${result.getOrNull()}", result.isFailure)
        } finally {
            hostile.shutdown()
        }
    }
}
