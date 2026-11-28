package io.github.gprot42.trupost.core.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Base64

/** The code to approve in a browser, and where. */
data class XaiDeviceCode(
    val deviceCode: String,
    val userCode: String,
    /** Opens the approval page, with the code filled in when xAI offers that. Always an https x.ai address. */
    val verificationUrl: String,
    val intervalSeconds: Long,
    val expiresInSeconds: Long,
)

data class XaiTokens(val accessToken: String, val refreshToken: String?, val expiresInSeconds: Long)

sealed interface XaiPoll {
    data class Approved(val tokens: XaiTokens) : XaiPoll

    /** Not approved yet. [slowDown]: xAI asked for longer gaps between checks. */
    data class Waiting(val slowDown: Boolean) : XaiPoll
    data object Refused : XaiPoll
    data object Expired : XaiPoll
}

/**
 * Signs in to xAI with a SuperGrok or SuperGrok Heavy subscription, using the device-code flow that xAI's own
 * command-line tools use: the app shows a short code, the user approves it on x.ai in their browser, and the app
 * receives tokens. The password is only ever typed on x.ai. Nothing here logs tokens.
 */
class XaiSignIn(
    private val http: OkHttpClient = AiClient.defaultHttp(),
    /** Tests point this at a local server. */
    private val baseUrl: String = "https://auth.x.ai/",
) {
    suspend fun start(): XaiDeviceCode {
        val (code, json) = post("oauth2/device/code", "client_id" to CLIENT_ID, "scope" to SCOPE)
        if (code !in OK) throw AiException.Server(code, json.text("error_description") ?: "sign-in could not start")
        val page = listOfNotNull(json.text("verification_uri_complete"), json.text("verification_uri"), DEFAULT_PAGE).first(::isXai)
        return XaiDeviceCode(
            deviceCode = json.required("device_code", code),
            userCode = json.required("user_code", code),
            verificationUrl = page,
            intervalSeconds = (json.long("interval") ?: DEFAULT_INTERVAL).coerceAtLeast(1),
            expiresInSeconds = json.long("expires_in") ?: DEFAULT_CODE_LIFE,
        )
    }

    /** One check on whether the user has approved [deviceCode] yet. */
    suspend fun poll(deviceCode: String): XaiPoll {
        val (code, json) = post("oauth2/token", "grant_type" to DEVICE_GRANT, "device_code" to deviceCode, "client_id" to CLIENT_ID)
        if (code in OK) return XaiPoll.Approved(tokens(code, json))
        return when (val error = json.text("error").orEmpty()) {
            "authorization_pending" -> XaiPoll.Waiting(slowDown = false)
            "slow_down" -> XaiPoll.Waiting(slowDown = true)
            "access_denied" -> XaiPoll.Refused
            "expired_token" -> XaiPoll.Expired
            else -> throw AiException.Server(code, json.text("error_description") ?: error)
        }
    }

    /** New tokens from a refresh token. Throws [AiException.BadKey] when the sign-in is no longer valid. */
    suspend fun refresh(refreshToken: String): XaiTokens {
        val (code, json) = post("oauth2/token", "grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to CLIENT_ID)
        if (code in OK) return tokens(code, json)
        if (code in CLIENT_ERRORS) throw AiException.BadKey()
        throw AiException.Server(code, json.text("error_description") ?: "refresh failed")
    }

    private fun tokens(code: Int, json: JsonObject) = XaiTokens(
        accessToken = json.required("access_token", code),
        refreshToken = json.text("refresh_token"),
        expiresInSeconds = json.long("expires_in") ?: DEFAULT_TOKEN_LIFE,
    )

    private suspend fun post(path: String, vararg form: Pair<String, String>): Pair<Int, JsonObject> = withContext(Dispatchers.IO) {
        val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        val request = Request.Builder().url(baseUrl + path).header("Accept", "application/json").post(body).build()
        try {
            http.newCall(request).execute().use { res ->
                val json = runCatching { parser.parseToJsonElement(res.body?.string().orEmpty()).jsonObject }.getOrDefault(JsonObject(emptyMap()))
                res.code to json
            }
        } catch (e: IOException) {
            throw AiException.Offline(e)
        }
    }

    private fun JsonObject.text(key: String) = runCatching { get(key)?.jsonPrimitive?.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun JsonObject.required(key: String, code: Int) = text(key) ?: throw AiException.Server(code, "no $key in the answer")

    private fun JsonObject.long(key: String) = runCatching { get(key)?.jsonPrimitive?.longOrNull }.getOrNull()

    companion object {
        /** xAI's public client for its command-line tools; device-code clients have no secret. */
        private const val CLIENT_ID = "b1a00492-073a-47ea-816f-4c329264a828"
        private const val SCOPE = "openid profile email offline_access api:access grok-cli:access"
        private const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
        private const val DEFAULT_PAGE = "https://accounts.x.ai/oauth2/device"
        private const val DEFAULT_INTERVAL = 5L
        private const val DEFAULT_CODE_LIFE = 1800L
        private const val DEFAULT_TOKEN_LIFE = 3600L
        private val OK = 200..299
        private val CLIENT_ERRORS = 400..499
        private val parser = Json { ignoreUnknownKeys = true }

        /** Only ever send the user to xAI itself, whatever the response says. */
        internal fun isXai(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            return parsed.isHttps && (parsed.host == "x.ai" || parsed.host.endsWith(".x.ai"))
        }

        /** The account's email from the token, for showing "Signed in as…". Display only; nothing is trusted from it. */
        fun emailOf(accessToken: String): String? = runCatching {
            val payload = Base64.getUrlDecoder().decode(accessToken.split('.')[1])
            val claims = parser.parseToJsonElement(payload.decodeToString()).jsonObject
            listOf("email", "preferred_username").firstNotNullOfOrNull { claims[it]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
        }.getOrNull()
    }
}
