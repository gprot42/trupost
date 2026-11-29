package io.github.gprot42.trupost.providers.ews

import io.github.gprot42.trupost.core.common.NetworkRoute
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/** An on-premises Exchange account: the EWS address (…/EWS/Exchange.asmx) and who signs in. */
@Serializable
data class EwsConfig(
    val url: String,
    /** `DOMAIN\user`, `user@domain` or just `user`. */
    val username: String,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    /** The NTLM domain and user: `DOMAIN\user` splits; anything else has no domain (the server's own). */
    val ntlmUser: Pair<String, String>
        get() = if ('\\' in username) username.substringAfter('\\') to username.substringBefore('\\') else username to ""

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun fromJson(s: String): EwsConfig = json.decodeFromString(serializer(), s)
    }
}

fun ewsAccountId(email: String) = "ews:${email.trim().lowercase()}"

/** The server refused the user name or password. */
class EwsAuthException(message: String) : IOException(message)

/** Exchange answered with an error ([code] is its ResponseCode, such as ErrorItemNotFound). */
class EwsException(val code: String, message: String) : IOException("$code: $message")

/**
 * Exchange Web Services over SOAP. Signs in with NTLMv2 when the server offers it, else Basic; over HTTPS only
 * (a plain http:// address is refused, so a password never crosses the network readable). Goes through the
 * app's proxy when one is set.
 */
class EwsClient(
    private val config: EwsConfig,
    private val password: String,
    http: OkHttpClient? = null,
    /** For tests against a local server, which has no certificate. */
    allowPlainHttp: Boolean = false,
) {
    init {
        require(allowPlainHttp || config.url.startsWith("https://", ignoreCase = true)) { "Exchange needs an https:// address" }
    }

    private val http: OkHttpClient = (http ?: OkHttpClient.Builder().proxySelector(NetworkRoute.proxySelector).build()).newBuilder()
        .authenticator(SignIn())
        .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_SECONDS, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    /** Sends one operation ([body] is the element inside soap:Body) and returns the parsed answer. */
    @Suppress("ThrowsCount") // refused sign-in, HTTP error and SOAP fault are told apart
    fun call(body: String): Document {
        val envelope = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<soap:Envelope xmlns:soap="$SOAP" xmlns:t="$TYPES" xmlns:m="$MESSAGES">""" +
            """<soap:Header><t:RequestServerVersion Version="$VERSION"/></soap:Header>""" +
            "<soap:Body>$body</soap:Body></soap:Envelope>"
        val request = Request.Builder().url(config.url).post(envelope.toRequestBody(XML))
            .header("Accept", "text/xml").build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code == HTTP_UNAUTHORIZED) throw EwsAuthException("Exchange refused the sign-in")
            // Exchange reports most errors inside a 200; a fault comes as 500 with a SOAP body.
            if (!response.isSuccessful && !text.contains("Fault")) throw IOException("Exchange answered ${response.code}")
            val doc = parse(text)
            doc.getElementsByTagNameNS(SOAP, "Fault").item(0)?.let { fault ->
                val code = (fault as Element).getElementsByTagNameNS(TYPES, "ResponseCode").item(0)?.textContent ?: "Fault"
                throw EwsException(code, fault.getElementsByTagName("faultstring").item(0)?.textContent.orEmpty())
            }
            return doc
        }
    }

    /**
     * NTLM needs three steps on one connection: hello, the server's challenge, the answer. Basic is one step, and
     * only offered when the server asks for it.
     */
    private inner class SignIn : Authenticator {
        override fun authenticate(route: Route?, response: Response): Request? {
            val offers = response.headers("WWW-Authenticate")
            val sent = response.request.header("Authorization")
            val ntlm = offers.firstOrNull { it.startsWith("NTLM", ignoreCase = true) }
            return when {
                // A challenge to our hello. Answered once: a challenge after our answer means the password is wrong.
                ntlm != null && ntlm.length > NTLM_PREFIX && sentType(sent) == 1 -> {
                    val challenge = runCatching { Ntlm.parseChallenge(Base64.getDecoder().decode(ntlm.substring(NTLM_PREFIX).trim())) }
                        .getOrElse { return null }
                    val (user, domain) = config.ntlmUser
                    response.request.newBuilder()
                        .header("Authorization", "NTLM " + Base64.getEncoder().encodeToString(Ntlm.authenticate(challenge, user, domain, password)))
                        .build()
                }
                ntlm != null && sent == null ->
                    response.request.newBuilder().header("Authorization", "NTLM " + Base64.getEncoder().encodeToString(Ntlm.negotiate())).build()
                offers.any { it.startsWith("Basic", ignoreCase = true) } && sent == null ->
                    response.request.newBuilder().header("Authorization", Credentials.basic(config.username, password, Charsets.UTF_8)).build()
                else -> null
            }
        }

        /** Which NTLM message [header] carried (1 hello, 3 answer), or null for none. */
        private fun sentType(header: String?): Int? {
            if (header == null || !header.startsWith("NTLM ")) return null
            val bytes = runCatching { Base64.getDecoder().decode(header.substring(NTLM_PREFIX).trim()) }.getOrNull() ?: return null
            return bytes.getOrNull(NTLM_TYPE_AT)?.toInt()
        }
    }

    companion object {
        const val SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
        const val TYPES = "http://schemas.microsoft.com/exchange/services/2006/types"
        const val MESSAGES = "http://schemas.microsoft.com/exchange/services/2006/messages"

        /** The oldest Exchange this speaks to: 2010 SP1, for new item IDs after a move and a conversation ID. */
        private const val VERSION = "Exchange2010_SP1"
        private val XML = "text/xml; charset=utf-8".toMediaType()
        private const val HTTP_UNAUTHORIZED = 401
        private const val NTLM_PREFIX = 5
        private const val NTLM_TYPE_AT = 8
        private const val CONNECT_SECONDS = 20L
        private const val READ_SECONDS = 60L
        private val DOCTYPE = Regex("<!DOCTYPE", RegexOption.IGNORE_CASE)

        /** No DOCTYPE, no external entities: an answer can't make the parser read files or other addresses. */
        fun parse(xml: String): Document {
            if (DOCTYPE.containsMatchIn(xml)) throw IOException("refusing an answer with a document type declaration")
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            return try {
                factory.newDocumentBuilder().parse(xml.byteInputStream())
            } catch (e: org.xml.sax.SAXException) {
                throw IOException("Exchange sent something that isn't XML", e)
            }
        }
    }
}
