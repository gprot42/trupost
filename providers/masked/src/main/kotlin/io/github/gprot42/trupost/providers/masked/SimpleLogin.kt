package io.github.gprot42.trupost.providers.masked

import io.github.gprot42.trupost.providers.masked.MaskedHttp.bool
import io.github.gprot42.trupost.providers.masked.MaskedHttp.int
import io.github.gprot42.trupost.providers.masked.MaskedHttp.long
import io.github.gprot42.trupost.providers.masked.MaskedHttp.obj
import io.github.gprot42.trupost.providers.masked.MaskedHttp.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** SimpleLogin (simplelogin.io, or a server of your own), with an API key from its settings. */
class SimpleLogin(
    private val apiKey: String,
    baseUrl: String? = null,
    private val http: OkHttpClient = MaskedHttp.client(),
) : MaskedService {
    private val base: HttpUrl = (baseUrl?.trim()?.ifEmpty { null } ?: DEFAULT).trimEnd('/').toHttpUrl()

    override fun list(): List<MaskedAddress> {
        val all = mutableListOf<MaskedAddress>()
        for (page in 0 until MAX_PAGES) {
            val url = base.newBuilder().addPathSegments("api/v2/aliases").addQueryParameter("page_id", "$page").build()
            val aliases = (parse(send(Request.Builder().url(url).get()))["aliases"] as? JsonArray).orEmpty()
            all += aliases.mapNotNull { it.obj()?.let(::alias) }
            if (aliases.size < PAGE_SIZE) break
        }
        return all
    }

    override fun create(note: String, website: String?): MaskedAddress {
        val url = base.newBuilder().addPathSegments("api/alias/random/new")
            .apply { hostOf(website)?.let { addQueryParameter("hostname", it) } }.build()
        val body = buildJsonObject { put("note", note) }.toString().toRequestBody(JSON)
        return alias(parse(send(Request.Builder().url(url).post(body)))) ?: throw IOException("SimpleLogin gave no alias")
    }

    override fun setEnabled(remoteId: String, enabled: Boolean) {
        // SimpleLogin only toggles; ask again if it landed the wrong way (another device changed it meanwhile).
        repeat(2) {
            val url = base.newBuilder().addPathSegments("api/aliases").addPathSegment(remoteId).addPathSegment("toggle").build()
            val now = parse(send(Request.Builder().url(url).post(ByteArray(0).toRequestBody(null)))).bool("enabled")
            if (now == enabled) return
        }
    }

    override fun delete(remoteId: String) {
        send(Request.Builder().url(base.newBuilder().addPathSegments("api/aliases").addPathSegment(remoteId).build()).delete())
    }

    private fun send(builder: Request.Builder): String =
        MaskedHttp.body(http.newCall(builder.header("Authentication", apiKey).header("Accept", "application/json").build()).execute())

    private fun parse(text: String): JsonObject = MaskedHttp.json.parseToJsonElement(text.ifBlank { "{}" }).obj() ?: JsonObject(emptyMap())

    private fun alias(o: JsonObject): MaskedAddress? {
        val email = o.string("email") ?: return null
        return MaskedAddress(
            remoteId = o.int("id")?.toString() ?: o.string("id") ?: return null,
            email = email.lowercase(),
            enabled = o.bool("enabled") ?: true,
            note = o.string("note")?.ifBlank { null },
            createdAtMillis = o.long("creation_timestamp")?.times(MILLIS),
            forwarded = o.int("nb_forward"),
        )
    }

    companion object {
        const val DEFAULT = "https://app.simplelogin.io"
        private const val PAGE_SIZE = 20
        private const val MAX_PAGES = 200
        private const val MILLIS = 1000L
        private val JSON = "application/json".toMediaType()

        /** "https://shop.example/x" → "shop.example"; a bare name is taken as it is. */
        fun hostOf(website: String?): String? {
            val w = website?.trim()?.ifEmpty { null } ?: return null
            return w.substringAfter("://").substringBefore('/').substringBefore(':').lowercase().ifEmpty { null }
        }
    }
}
