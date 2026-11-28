package io.github.gprot42.trupost.providers.masked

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap

/** Connecting a service, making an address, matching a message to it and switching it off, on a device. */
@RunWith(AndroidJUnit4::class)
class MaskedAddressesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: MailDatabase
    private lateinit var masked: MaskedAddresses
    private val server = MockWebServer()
    private val tokens = object : TokenStore {
        val values = ConcurrentHashMap<String, String>()
        override suspend fun put(accountId: String, secret: String) { values[accountId] = secret }
        override suspend fun get(accountId: String): String? = values[accountId]
        override suspend fun remove(accountId: String) { values.remove(accountId) }
    }
    private val enabled = ConcurrentHashMap(mapOf(1 to true))

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, MailDatabase::class.java).allowMainThreadQueries().build()
        masked = MaskedAddresses(db.maskedDao(), tokens, db.accountDao())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Authentication") != "key") return MockResponse().setResponseCode(401)
                fun alias(id: Int, email: String, note: String) =
                    """{"id":$id,"email":"$email","enabled":${enabled[id]},"note":"$note","creation_timestamp":1764300000}"""
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/api/v2/aliases?page_id=0") -> MockResponse().setBody("""{"aliases":[${alias(1, "Shop@sl.test", "shop")}]}""")
                    path.startsWith("/api/v2/aliases") -> MockResponse().setBody("""{"aliases":[]}""")
                    path.startsWith("/api/alias/random/new") -> {
                        enabled[2] = true
                        MockResponse().setResponseCode(201).setBody(alias(2, "news@sl.test", "news"))
                    }
                    path == "/api/aliases/1/toggle" -> {
                        enabled[1] = !enabled.getValue(1)
                        MockResponse().setBody("""{"enabled":${enabled[1]}}""")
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

    @Test
    fun connectMakeMatchAndSwitchOff() = runBlocking {
        val base = server.url("/").toString()
        assertEquals(AddMaskedResult.WrongKey, masked.addWithKey(MaskedKind.SIMPLELOGIN, "wrong", base))
        assertTrue("a refused key isn't kept", tokens.values.isEmpty())

        assertEquals(AddMaskedResult.Added, masked.addWithKey(MaskedKind.SIMPLELOGIN, "key", base))
        assertEquals(listOf("shop@sl.test"), masked.addresses.first().map { it.email })

        val made = masked.create(masked.services.first().single().id, "news", "news.example")
        assertEquals("news@sl.test", made.email)
        assertEquals(2, masked.addresses.first().size)

        // A message to "Shop@sl.test" (any case) is matched to the address; someone else's isn't.
        val match = masked.observeFor(listOf("Shop@SL.test", "other@example.org")).first().single()
        assertEquals("shop", match.note)
        assertTrue(masked.observeFor(listOf("other@example.org")).first().isEmpty())

        masked.setEnabled(match, false)
        assertFalse(enabled.getValue(1))
        assertFalse(masked.observeFor(listOf("shop@sl.test")).first().single().enabled)

        val id = masked.services.first().single().id
        masked.remove(id)
        assertTrue(masked.addresses.first().isEmpty())
        assertNull(tokens.values["masked:$id"])
    }
}
