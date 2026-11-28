package io.github.gprot42.trupost.providers.carddav

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.security.TokenStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap

/** Adding an address book and keeping it current, against a scripted server whose cards change between syncs. */
@RunWith(AndroidJUnit4::class)
class AddressBooksTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: MailDatabase
    private lateinit var books: AddressBooks
    private val server = MockWebServer()
    private val tokens = object : TokenStore {
        val values = ConcurrentHashMap<String, String>()
        override suspend fun put(accountId: String, secret: String) { values[accountId] = secret }
        override suspend fun get(accountId: String): String? = values[accountId]
        override suspend fun remove(accountId: String) { values.remove(accountId) }
    }

    /** The cards on the server: name → (etag, vCard). Changed by the tests between syncs. */
    private val cards = ConcurrentHashMap<String, Pair<String, String>>()
    private val fetched = mutableListOf<String>()

    private fun card(name: String, email: String) = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:$name\r\nEMAIL:$email\r\nEND:VCARD\r\n"

    private fun response(href: String, props: String) =
        "<d:response><d:href>$href</d:href><d:propstat><d:prop>$props</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"

    private fun multi(vararg parts: String) = MockResponse().setResponseCode(207)
        .setBody("""<d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav">${parts.joinToString("")}</d:multistatus>""")

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, MailDatabase::class.java).allowMainThreadQueries().build()
        books = AddressBooks(context, db.addressBookDao(), tokens)
        books.clientFor = { u, p -> CardDavClient(u, p, allowCleartext = true) }
        cards["alice"] = "\"a1\"" to card("Alice", "alice@example.org")
        cards["bob"] = "\"b1\"" to card("Bob", "bob@example.org")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Authorization") == null) return MockResponse().setResponseCode(401)
                val path = request.path.orEmpty()
                return when {
                    request.method == "PROPFIND" && path == "/book/" -> multi(
                        response("/book/", "<d:resourcetype><d:collection/><c:addressbook/></d:resourcetype><d:displayname>Friends</d:displayname>"),
                        *cards.map { (name, c) -> response("/book/$name.vcf", "<d:getetag>${c.first}</d:getetag><d:resourcetype/>") }.toTypedArray(),
                    )
                    request.method == "REPORT" -> {
                        val wanted = Regex("<d:href>/book/([a-z]+)\\.vcf</d:href>").findAll(request.body.readUtf8()).map { it.groupValues[1] }.toList()
                        synchronized(fetched) { fetched += wanted }
                        multi(
                            *wanted.mapNotNull { name ->
                                cards[name]?.let { (tag, vcard) ->
                                    response("/book/$name.vcf", "<d:getetag>$tag</d:getetag><c:address-data>$vcard</c:address-data>")
                                }
                            }.toTypedArray(),
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
    }

    private suspend fun people(): Map<String, String?> =
        db.addressBookDao().everyone().flatMap { c -> c.emails.lines().map { it to c.name } }.toMap()

    @Test
    fun addsAndKeepsUpToDate() = runBlocking {
        val result = books.add(server.url("/book/").toString(), "me", "secret")
        assertEquals(AddAddressBookResult.Added(1), result)
        assertEquals(mapOf("alice@example.org" to "Alice", "bob@example.org" to "Bob"), people())
        val listed = books.books.first().single()
        assertEquals("Friends", listed.name)
        assertEquals(2, listed.cards)
        assertNull(listed.lastError)

        // Alice changes her address, Bob is deleted, Carol is new; only Alice and Carol are fetched again.
        synchronized(fetched) { fetched.clear() }
        cards["alice"] = "\"a2\"" to card("Alice", "alice@new.example")
        cards.remove("bob")
        cards["carol"] = "\"c1\"" to card("Carol", "carol@example.org")
        books.syncAll(force = true)
        assertEquals(mapOf("alice@new.example" to "Alice", "carol@example.org" to "Carol"), people())
        assertEquals(setOf("alice", "carol"), synchronized(fetched) { fetched.toSet() })

        // Nothing changed: nothing fetched.
        synchronized(fetched) { fetched.clear() }
        books.syncAll(force = true)
        assertTrue(synchronized(fetched) { fetched.isEmpty() })
    }

    @Test
    fun aWrongPasswordIsReportedAndRemovingForgetsEverything() = runBlocking {
        val refusing = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(401)
            }
            start()
        }
        assertEquals(AddAddressBookResult.WrongPassword, books.add(refusing.url("/book/").toString(), "me", "wrong"))
        refusing.shutdown()

        books.add(server.url("/book/").toString(), "me", "secret")
        val id = books.books.first().single().id
        assertEquals("secret", tokens.values["carddav:$id"])
        books.remove(id)
        assertTrue(books.books.first().isEmpty())
        assertTrue(db.addressBookDao().everyone().isEmpty())
        assertNull(tokens.values["carddav:$id"])
    }
}
