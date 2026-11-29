package io.github.gprot42.trupost.providers.jmap

import io.github.gprot42.trupost.core.common.NetworkRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Where and how to reach a JMAP server. Stored as the account's server settings; the secret is in the TokenStore. */
@Serializable
data class JmapConfig(
    /** The session resource, e.g. https://api.fastmail.com/jmap/session or https://example.org/.well-known/jmap. */
    val sessionUrl: String,
    val username: String,
    /** Fastmail and others issue API tokens (Bearer); some servers take the account password (Basic). */
    val bearer: Boolean,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun fromJson(s: String): JmapConfig = json.decodeFromString(serializer(), s)

        /** The usual session address for an email address: Fastmail's, or the domain's well-known one. */
        fun sessionUrlFor(email: String): String {
            val domain = email.substringAfter('@', "").lowercase()
            return if (domain in FASTMAIL_DOMAINS || domain.endsWith(".fastmail.com")) FASTMAIL_SESSION else "https://$domain/.well-known/jmap"
        }

        fun isFastmail(sessionUrl: String) = sessionUrl.startsWith("https://api.fastmail.com/")

        private const val FASTMAIL_SESSION = "https://api.fastmail.com/jmap/session"
        private val FASTMAIL_DOMAINS =
            setOf("fastmail.com", "fastmail.fm", "messagingengine.com", "fastmail.cn", "fastmail.to")
    }
}

/** What the session resource says: where to send calls, where blobs go, and which account holds the mail. */
data class JmapSession(
    val apiUrl: String,
    val downloadUrl: String,
    val uploadUrl: String,
    val eventSourceUrl: String?,
    val accountId: String,
    val canSubmit: Boolean,
    /** What the mail account offers beyond the basics, e.g. Fastmail's Masked Email. */
    val capabilities: Set<String> = emptySet(),
    /** With JMAP Sieve (RFC 9661): the Sieve extensions the server runs (fileinto, include…). */
    val sieveExtensions: Set<String> = emptySet(),
)

/** The server refused the credentials. */
class JmapAuthException(message: String) : IOException(message)

/** A method call came back as an error ("cannotCalculateChanges", "notFound", …). */
class JmapMethodException(val type: String, message: String) : IOException("$type: $message")

/**
 * A small JMAP client (RFC 8620 core, RFC 8621 mail). Calls are batched in one request, as JMAP intends, and every
 * connection goes the way [NetworkRoute] says.
 */
class JmapClient(private val config: JmapConfig, private val secret: String, http: OkHttpClient? = null) {
    private val http = http ?: OkHttpClient.Builder()
        .proxySelector(NetworkRoute.proxySelector)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val auth = if (config.bearer) "Bearer $secret" else Credentials.basic(config.username, secret)
    private var cached: JmapSession? = null

    suspend fun session(): JmapSession = cached ?: withContext(Dispatchers.IO) {
        val body = execute(Request.Builder().url(config.sessionUrl).header("Authorization", auth).build())
        val root = Json.parseToJsonElement(body).jsonObject
        val accountId = root["primaryAccounts"]?.jsonObject?.get(MAIL)?.jsonPrimitive?.contentOrNull
            ?: throw IOException("no mail account in the JMAP session")
        val capabilities = root["accounts"]?.jsonObject?.get(accountId)?.jsonObject?.get("accountCapabilities")?.jsonObject
        JmapSession(
            apiUrl = root.string("apiUrl") ?: throw IOException("no apiUrl"),
            downloadUrl = root.string("downloadUrl") ?: throw IOException("no downloadUrl"),
            uploadUrl = root.string("uploadUrl") ?: throw IOException("no uploadUrl"),
            eventSourceUrl = root.string("eventSourceUrl"),
            accountId = accountId,
            canSubmit = capabilities?.containsKey(SUBMISSION) ?: true,
            capabilities = capabilities?.keys.orEmpty(),
            sieveExtensions = (capabilities?.get(SIEVE) as? JsonObject)?.array("sieveExtensions")
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.lowercase() }?.toSet().orEmpty(),
        ).also { cached = it }
    }

    /**
     * Sends method calls in one request and returns each response's arguments by call ID. A call that came back
     * as an error throws [JmapMethodException]. [calls] are (method, arguments); "accountId" is filled in.
     */
    suspend fun call(vararg calls: Pair<String, JsonObject>, extra: List<String> = emptyList()): Map<String, JsonObject> = withContext(Dispatchers.IO) {
        val s = session()
        val request = buildJsonObject {
            // Extra capabilities only when asked for: a server refuses a request naming one it doesn't know.
            put("using", buildJsonArray { (listOf(CORE, MAIL, SUBMISSION, VACATION) + extra).forEach { add(it) } })
            put(
                "methodCalls",
                buildJsonArray {
                    calls.forEachIndexed { i, (method, args) ->
                        add(
                            buildJsonArray {
                                add(method)
                                add(JsonObject(mapOf("accountId" to Json.parseToJsonElement("\"${s.accountId}\"")) + args))
                                add("c$i")
                            },
                        )
                    }
                },
            )
        }
        val body = execute(
            Request.Builder().url(s.apiUrl).header("Authorization", auth)
                .post(request.toString().toRequestBody(JSON)).build(),
        )
        val responses = Json.parseToJsonElement(body).jsonObject["methodResponses"]?.jsonArray ?: throw IOException("no methodResponses")
        responses.associate { r ->
            val (name, args, id) = Triple(r.jsonArray[0].jsonPrimitive.content, r.jsonArray[1].jsonObject, r.jsonArray[2].jsonPrimitive.content)
            if (name == "error") throw JmapMethodException(args.string("type").orEmpty(), args.string("description").orEmpty())
            id to args
        }
    }

    suspend fun upload(bytes: ByteArray, type: String): String = withContext(Dispatchers.IO) {
        val s = session()
        val url = s.uploadUrl.replace("{accountId}", s.accountId)
        val body =
            execute(Request.Builder().url(url).header("Authorization", auth).post(bytes.toRequestBody(type.toMediaType())).build())
        Json.parseToJsonElement(body).jsonObject.string("blobId") ?: throw IOException("upload gave no blobId")
    }

    suspend fun download(blobId: String, name: String = "file", type: String = "application/octet-stream"): ByteArray =
        withContext(Dispatchers.IO) {
            val s = session()
            val url = s.downloadUrl.replace("{accountId}", enc(s.accountId)).replace("{blobId}", enc(blobId))
                .replace("{name}", enc(name)).replace("{type}", enc(type))
            http.newCall(Request.Builder().url(url).header("Authorization", auth).build()).execute().use { r ->
                if (r.code == HTTP_UNAUTHORIZED) throw JmapAuthException("download refused")
                if (!r.isSuccessful) throw IOException("download failed: ${r.code}")
                r.body?.bytes() ?: ByteArray(0)
            }
        }

    /**
     * The server's push channel (event source): emits each time mail changes. Completes when the server has none.
     */
    fun changes(): Flow<Unit> = callbackFlow {
        val url = session().eventSourceUrl?.replace("{types}", "Email")?.replace("{closeafter}", "no")?.replace("{ping}", "300")
        if (url == null) {
            close()
            return@callbackFlow
        }
        val streaming = http.newBuilder().readTimeout(PUSH_READ_TIMEOUT_MINUTES, TimeUnit.MINUTES).build()
        val call = streaming.newCall(Request.Builder().url(url).header("Authorization", auth).header("Accept", "text/event-stream").build())
        val job = launch(Dispatchers.IO) {
            runCatching { read(call) }.onFailure { close(it) }
            close()
        }
        awaitClose {
            call.cancel()
            job.cancel()
        }
    }.flowOn(Dispatchers.IO)

    /** Reads server-sent events until the stream ends, sending one signal per "state" event. */
    private fun kotlinx.coroutines.channels.ProducerScope<Unit>.read(call: okhttp3.Call) {
        call.execute().use { r ->
            if (!r.isSuccessful) throw IOException("event source refused: ${r.code}")
            val source = r.body?.source() ?: return
            var event = ""
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                event = when {
                    line.startsWith("event:") -> line.removePrefix("event:").trim()
                    line.isNotEmpty() -> event
                    // A blank line ends an event: a "state" one means mail changed.
                    else -> "".also { if (event == "state") trySend(Unit) }
                }
            }
        }
    }

    private fun execute(request: Request): String = http.newCall(request).execute().use { r ->
        if (r.code == HTTP_UNAUTHORIZED || r.code == HTTP_FORBIDDEN) throw JmapAuthException("refused: ${r.code}")
        if (!r.isSuccessful) throw IOException("JMAP request failed: ${r.code}")
        r.body?.string().orEmpty()
    }

    companion object {
        const val CORE = "urn:ietf:params:jmap:core"
        const val MAIL = "urn:ietf:params:jmap:mail"
        const val SUBMISSION = "urn:ietf:params:jmap:submission"

        /** JMAP Sieve (RFC 9661): filters the server runs, uploaded as scripts. */
        const val SIEVE = "urn:ietf:params:jmap:sieve"
        const val VACATION = "urn:ietf:params:jmap:vacationresponse"
        private val JSON = "application/json".toMediaType()
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val PUSH_READ_TIMEOUT_MINUTES = 10L

        private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8.name()).replace("+", "%20")
    }
}

internal fun JsonObject.string(name: String): String? = this[name]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }

internal fun JsonObject.array(name: String): JsonArray = this[name] as? JsonArray ?: JsonArray(emptyList())

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonElement.asObject(): JsonObject? = this as? JsonObject
