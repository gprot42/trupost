package io.github.gprot42.trupost.providers.masked

import io.github.gprot42.trupost.core.common.NetworkRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One masked address as a service describes it. */
data class MaskedAddress(
    val remoteId: String,
    val email: String,
    val enabled: Boolean,
    val note: String?,
    val createdAtMillis: Long?,
    val forwarded: Int? = null,
)

/** The service refused the key or token. */
class MaskedAuthException(message: String) : IOException(message)

/** The service said no for another reason it gave in words (a limit reached, for instance). */
class MaskedServiceException(val code: Int, message: String) : IOException(message)

/**
 * A service that hands out masked addresses: each one forwards to your real mailbox, and can be switched off
 * when it starts getting spam. Calls block; callers run them off the main thread.
 */
interface MaskedService {
    fun list(): List<MaskedAddress>

    /** A new address, enabled, noted with what it is for ([note]) and the website it is for ([website]). */
    fun create(note: String, website: String?): MaskedAddress

    fun setEnabled(remoteId: String, enabled: Boolean)

    fun delete(remoteId: String)
}

internal object MaskedHttp {
    val json = Json { ignoreUnknownKeys = true }

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .proxySelector(NetworkRoute.proxySelector)
        .connectTimeout(TIMEOUT, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT, TimeUnit.SECONDS)
        .build()

    /** The body of a successful answer; the service's own words otherwise. */
    fun body(response: Response): String = response.use { r ->
        val text = r.body?.string().orEmpty()
        when {
            r.code == UNAUTHORIZED || r.code == FORBIDDEN -> throw MaskedAuthException("refused: ${r.code}")
            !r.isSuccessful -> throw MaskedServiceException(r.code, errorText(text) ?: "request failed: ${r.code}")
            else -> text
        }
    }

    private fun errorText(body: String): String? = runCatching {
        val o = json.parseToJsonElement(body) as? JsonObject
        (o?.get("error") ?: o?.get("message"))?.let { (it as? JsonPrimitive)?.contentOrNull }
    }.getOrNull()

    fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
    fun JsonObject.bool(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull
    fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)?.intOrNull
    fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)?.longOrNull
    fun JsonElement.obj(): JsonObject? = this as? JsonObject

    private const val TIMEOUT = 30L
    private const val UNAUTHORIZED = 401
    private const val FORBIDDEN = 403
}
