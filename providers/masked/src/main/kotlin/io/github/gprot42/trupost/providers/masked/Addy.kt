package io.github.gprot42.trupost.providers.masked

import io.github.gprot42.trupost.providers.masked.MaskedHttp.bool
import io.github.gprot42.trupost.providers.masked.MaskedHttp.int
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
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** addy.io (formerly AnonAddy), or a server of your own, with an API key from its settings. */
class Addy(
    private val token: String,
    baseUrl: String? = null,
    private val http: OkHttpClient = MaskedHttp.client(),
) : MaskedService {
    private val base: HttpUrl = (baseUrl?.trim()?.ifEmpty { null } ?: DEFAULT).trimEnd('/').toHttpUrl()

    override fun list(): List<MaskedAddress> {
        val all = mutableListOf<MaskedAddress>()
        var page = 1
        while (page <= MAX_PAGES) {
            val url = api("aliases").newBuilder().addQueryParameter("page[size]", "$PAGE_SIZE").addQueryParameter("page[number]", "$page").build()
            val answer = parse(send(Request.Builder().url(url).get()))
            all += (answer["data"] as? JsonArray).orEmpty().mapNotNull { it.obj()?.let(::alias) }
            val last = answer["meta"]?.obj()?.int("last_page") ?: page
            if (page >= last) break
            page++
        }
        return all
    }

    /** On the account's default domain, in its default format (both set in addy.io's settings). */
    override fun create(note: String, website: String?): MaskedAddress {
        val account = parse(send(Request.Builder().url(api("account-details")).get()))["data"]?.obj()
        val domain = account?.string("default_alias_domain") ?: throw IOException("addy.io gave no default domain")
        val body = buildJsonObject {
            put("domain", domain)
            put("description", listOfNotNull(note.ifBlank { null }, SimpleLogin.hostOf(website)).joinToString(" · "))
            account.string("default_alias_format")?.takeIf { it != "custom" }?.let { put("format", it) }
        }.toString().toRequestBody(JSON)
        val created = parse(send(Request.Builder().url(api("aliases")).post(body)))["data"]?.obj()
        return created?.let(::alias) ?: throw IOException("addy.io gave no alias")
    }

    override fun setEnabled(remoteId: String, enabled: Boolean) {
        if (enabled) {
            val body = buildJsonObject { put("id", remoteId) }.toString().toRequestBody(JSON)
            send(Request.Builder().url(api("active-aliases")).post(body))
        } else {
            send(Request.Builder().url(api("active-aliases").newBuilder().addPathSegment(remoteId).build()).delete())
        }
    }

    override fun delete(remoteId: String) {
        send(Request.Builder().url(api("aliases").newBuilder().addPathSegment(remoteId).build()).delete())
    }

    private fun api(path: String) = base.newBuilder().addPathSegments("api/v1/$path").build()

    private fun send(builder: Request.Builder): String = MaskedHttp.body(
        http.newCall(
            builder.header("Authorization", "Bearer $token").header("X-Requested-With", "XMLHttpRequest")
                .header("Accept", "application/json").build(),
        ).execute(),
    )

    private fun parse(text: String): JsonObject = MaskedHttp.json.parseToJsonElement(text.ifBlank { "{}" }).obj() ?: JsonObject(emptyMap())

    private fun alias(o: JsonObject): MaskedAddress? {
        val email = o.string("email") ?: return null
        return MaskedAddress(
            remoteId = o.string("id") ?: return null,
            email = email.lowercase(),
            enabled = o.bool("active") ?: true,
            note = o.string("description")?.ifBlank { null },
            createdAtMillis = o.string("created_at")?.let(::millis),
            forwarded = o.int("emails_forwarded"),
        )
    }

    companion object {
        const val DEFAULT = "https://app.addy.io"
        private const val PAGE_SIZE = 100
        private const val MAX_PAGES = 100
        private val JSON = "application/json".toMediaType()

        /** addy.io writes "2026-11-28 10:15:00" (UTC); ISO forms are taken too. */
        fun millis(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }
}
