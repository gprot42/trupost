package io.github.gprot42.trupost.core.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import io.github.gprot42.trupost.core.common.NetworkRoute
import io.github.gprot42.trupost.core.common.SyncTiming

/** One question for a model: standing instructions plus the user's content. */
data class AiRequest(
    val provider: AiProvider,
    val apiKey: String,
    val model: String,
    val system: String,
    val user: String,
    /** Grok only; ignored by the others. */
    val effort: GrokEffort? = null,
)

/** Where AI requests go. The real one is [AiClient]; debug builds can wrap it (see [AiBackendDecorator]). */
interface AiBackend {
    suspend fun complete(request: AiRequest): String

    /**
     * The same answer, with [onText] told the answer so far each time more of it arrives, so a long one can be read
     * while it is written. A backend that can't do that gives it once, at the end.
     */
    suspend fun stream(request: AiRequest, onText: (String) -> Unit): String = complete(request).also(onText)

    /** Model IDs this key can use for text, as the provider lists them. */
    suspend fun models(provider: AiProvider, apiKey: String): List<String>
}

/**
 * Lets a build wrap the real backend. Debug builds use it for a "demo" key that answers without any network call,
 * so the AI screens can be tried without an account. Release builds bind nothing.
 */
fun interface AiBackendDecorator {
    fun wrap(real: AiBackend): AiBackend
}

/**
 * Talks to xAI and OpenRouter (both OpenAI-style chat completions) and to Gemini (generateContent).
 * Request bodies are built field by field, so nothing depends on encoder defaults. Keys go in headers, never in
 * URLs, and nothing here logs requests or responses.
 */
class AiClient(
    private val http: OkHttpClient = defaultHttp(),
    /** Tests point this at a local server. */
    private val baseUrl: (AiProvider) -> String = { it.baseUrl },
) : AiBackend {
    override suspend fun complete(request: AiRequest): String = when (request.provider) {
        AiProvider.GEMINI -> gemini(request)
        AiProvider.XAI, AiProvider.OPENROUTER -> chatCompletion(request)
    }

    override suspend fun models(provider: AiProvider, apiKey: String): List<String> {
        val body = call(provider, apiKey, model = "", path = "models", json = null)
        return when (provider) {
            AiProvider.GEMINI -> body["models"].items()
                .filter { m -> m["supportedGenerationMethods"].items(asObjects = false).any { it.text() == "generateContent" } }
                .mapNotNull { it["name"].text()?.removePrefix("models/") }
            else -> body["data"].items().mapNotNull { it["id"].text() }
        }.filter { it.isNotBlank() }.distinct()
    }

    override suspend fun stream(request: AiRequest, onText: (String) -> Unit): String {
        val (path, payload) = when (request.provider) {
            AiProvider.GEMINI -> "models/${request.model}:streamGenerateContent?alt=sse" to geminiPayload(request)
            AiProvider.XAI, AiProvider.OPENROUTER -> "chat/completions" to chatPayload(request, stream = true)
        }
        val asked = System.currentTimeMillis()
        var call: Call? = null
        val response = open(request.provider, request.apiKey, path, payload) { call = it }
        // How long the provider took to accept the request, apart from how long the model then takes to start writing.
        SyncTiming.note("ai accepted ${System.currentTimeMillis() - asked}ms status=${response.code} model=${request.model} sent=${request.user.length}chars")
        // Leaving the screen stops the request, even in the middle of reading it.
        return try {
            coroutineScope {
                val stop = launch { try { awaitCancellation() } finally { call?.cancel() } }
                withContext(Dispatchers.IO) { response.use { readStream(it, request, onText) } }.also { stop.cancel() }
            }
        } catch (e: AiException) {
            // Stopped by us, not by the network: nothing to report.
            currentCoroutineContext().ensureActive()
            throw e
        }
    }

    /** Server-sent events: each "data:" line carries the next piece of the answer. */
    private fun readStream(response: Response, r: AiRequest, onText: (String) -> Unit): String {
        if (!response.isSuccessful) throw failure(response.code, response.body?.string().orEmpty(), r.model)
        val answer = StringBuilder()
        try {
            val lines = generateSequence { response.body?.source()?.readUtf8Line() }
            lines.mapNotNull { piece(it, r.provider) }.filter { it.isNotEmpty() }.forEach {
                answer.append(it)
                onText(answer.toString())
            }
        } catch (e: IOException) {
            throw AiException.Offline(e)
        }
        return answered(answer.toString())
    }

    private fun answered(text: String): String = text.trim().ifEmpty { throw AiException.NoAnswer("no text") }

    /** The text one stream line adds; null for comments, blank lines and the end marker. */
    private fun piece(line: String, provider: AiProvider): String? {
        if (!line.startsWith("data:")) return null
        val json = runCatching { parser.parseToJsonElement(line.removePrefix("data:").trim()).jsonObject }.getOrNull() ?: return null
        return when (provider) {
            AiProvider.GEMINI -> (json["candidates"].items().firstOrNull()["content"] as? JsonObject)?.get("parts").items()
                .mapNotNull { it["text"].text() }.joinToString("")
            else -> (json["choices"].items().firstOrNull()["delta"] as? JsonObject)?.get("content").text().orEmpty()
        }
    }

    private fun chatPayload(r: AiRequest, stream: Boolean) = buildJsonObject {
        put("model", r.model)
        putJsonArray("messages") {
            add(message("system", r.system))
            add(message("user", r.user))
        }
        put("stream", stream)
        // xAI: Fast / Auto / Expert / Heavy map to reasoning effort.
        if (r.provider == AiProvider.XAI && r.effort != null) putJsonObject("reasoning") { put("effort", r.effort.api) }
    }

    private fun geminiPayload(r: AiRequest) = buildJsonObject {
        putJsonObject("systemInstruction") { put("parts", textParts(r.system)) }
        putJsonArray("contents") {
            add(buildJsonObject { put("role", "user"); put("parts", textParts(r.user)) })
        }
    }

    private suspend fun chatCompletion(r: AiRequest): String {
        val body = call(r.provider, r.apiKey, r.model, "chat/completions", chatPayload(r, stream = false))
        val choice = body["choices"].items().firstOrNull() ?: throw AiException.NoAnswer("empty response")
        return choice["message"]?.let { it as? JsonObject }?.get("content").text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AiException.NoAnswer(choice["finish_reason"].text() ?: "no text")
    }

    private suspend fun gemini(r: AiRequest): String {
        val body = call(r.provider, r.apiKey, r.model, "models/${r.model}:generateContent", geminiPayload(r))
        val candidate = body["candidates"].items().firstOrNull()
            ?: throw AiException.NoAnswer(body["promptFeedback"]?.let { it as? JsonObject }?.get("blockReason").text() ?: "empty response")
        val text = (candidate["content"] as? JsonObject)?.get("parts").items().mapNotNull { it["text"].text() }.joinToString("").trim()
        return text.takeIf { it.isNotEmpty() } ?: throw AiException.NoAnswer(candidate["finishReason"].text() ?: "no text")
    }

    private suspend fun open(provider: AiProvider, apiKey: String, path: String, json: JsonObject?, onCall: (Call) -> Unit = {}): Response {
        val builder = Request.Builder().url(baseUrl(provider) + path)
        when (provider) {
            AiProvider.GEMINI -> builder.header("x-goog-api-key", apiKey)
            else -> builder.header("Authorization", "Bearer $apiKey")
        }
        if (json != null) builder.post(json.toString().toRequestBody(JSON_TYPE))
        return try {
            http.newCall(builder.build()).also(onCall).await()
        } catch (e: IOException) {
            throw AiException.Offline(e)
        }
    }

    private suspend fun call(provider: AiProvider, apiKey: String, model: String, path: String, json: JsonObject?): JsonObject {
        val response = open(provider, apiKey, path, json)
        return response.use { res -> read(res.code, res.isSuccessful, res.body?.string().orEmpty(), model) }
    }

    private fun read(code: Int, ok: Boolean, text: String, model: String): JsonObject {
        if (!ok) throw failure(code, text, model)
        return runCatching { parser.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw AiException.Server(code, "unreadable response")
    }

    private fun failure(code: Int, body: String, model: String): AiException {
        val detail = runCatching {
            val error = parser.parseToJsonElement(body).jsonObject["error"]
            (error as? JsonObject)?.get("message").text() ?: error.text()
        }.getOrNull().orEmpty().take(MAX_ERROR_CHARS)
        val lower = detail.lowercase()
        return when {
            code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN || "api key" in lower && "invalid" in lower -> AiException.BadKey()
            code == HTTP_TOO_MANY -> AiException.RateLimited()
            code == HTTP_NOT_FOUND || "model" in lower && ("not found" in lower || "does not exist" in lower) -> AiException.UnknownModel(model)
            else -> AiException.Server(code, detail)
        }
    }

    private fun message(role: String, content: String) = buildJsonObject { put("role", role); put("content", content) }

    private fun textParts(text: String): JsonArray = buildJsonArray { add(buildJsonObject { put("text", text) }) }

    private operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

    private fun JsonElement?.text(): String? = runCatching { this?.jsonPrimitive?.contentOrNull }.getOrNull()

    /** The array's objects, or (for string arrays) its raw elements. Never throws. */
    private fun JsonElement?.items(asObjects: Boolean = true): List<JsonElement> =
        runCatching { this?.jsonArray?.toList() }.getOrNull().orEmpty().filter { !asObjects || it is JsonObject }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) = cont.resume(response)
        })
    }

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()
        private val parser = Json { ignoreUnknownKeys = true }
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY = 429
        private const val MAX_ERROR_CHARS = 300

        /** Heavy reasoning can think for minutes before the first byte. */
        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .proxySelector(NetworkRoute.proxySelector)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .callTimeout(6, TimeUnit.MINUTES)
            .build()
    }
}
