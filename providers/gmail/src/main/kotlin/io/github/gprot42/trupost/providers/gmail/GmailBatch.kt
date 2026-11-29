package io.github.gprot42.trupost.providers.gmail

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID

/** Gmail refused the sign-in (HTTP 401) for a batch or a request inside one. */
class GmailUnauthorizedException : IOException("Gmail refused the sign-in")

/**
 * Many message lookups in one HTTP request, through Gmail's batch endpoint
 * (https://developers.google.com/gmail/api/guides/batch). Each lookup still counts against Google's per-user limit,
 * but the network's delay is paid once per batch instead of once per message, which is most of the time on a slow
 * or distant connection.
 */
class GmailBatch(private val http: OkHttpClient, private val baseUrl: String = GmailApi.BASE_URL) {
    /** What came back: the messages, the ones deleted since they were listed, and the ones to ask for again later. */
    data class Result(val messages: List<GmailMessage>, val gone: Set<String>, val retry: Set<String>)

    suspend fun metadata(auth: String, ids: List<String>, headers: List<String>): Result = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext Result(emptyList(), emptySet(), emptySet())
        val boundary = "batch_" + UUID.randomUUID().toString().replace("-", "")
        val query = "format=${GmailApi.FORMAT_METADATA}" + headers.joinToString("") { "&metadataHeaders=" + URLEncoder.encode(it, "UTF-8") }
        val body = buildString {
            ids.forEachIndexed { i, id ->
                append("--").append(boundary).append(CRLF)
                append("Content-Type: application/http").append(CRLF)
                append("Content-ID: <item").append(i).append('>').append(CRLF).append(CRLF)
                append("GET /gmail/v1/users/me/messages/").append(URLEncoder.encode(id, "UTF-8")).append('?').append(query).append(CRLF)
                append(CRLF)
            }
            append("--").append(boundary).append("--").append(CRLF)
        }
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/batch/gmail/v1")
            .header("Authorization", auth)
            .post(body.toRequestBody("multipart/mixed; boundary=$boundary".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == HTTP_UNAUTHORIZED) throw GmailUnauthorizedException()
            if (!response.isSuccessful) throw IOException("Gmail batch answered ${response.code}")
            val type = response.header("Content-Type").orEmpty()
            val answerBoundary = BOUNDARY.find(type)?.groupValues?.get(1)?.trim('"') ?: throw IOException("Gmail batch answer has no boundary")
            parse(response.body?.string().orEmpty(), answerBoundary, ids)
        }
    }

    internal fun parse(text: String, boundary: String, ids: List<String>): Result {
        val messages = mutableListOf<GmailMessage>()
        val gone = mutableSetOf<String>()
        val retry = ids.toMutableSet() // anything not answered is asked for again
        val answers = text.split("--$boundary").drop(1).takeWhile { !it.startsWith("--") }.mapNotNull(::answer)
        for ((index, status, json) in answers) {
            val id = ids.getOrNull(index) ?: continue
            when {
                status == HTTP_UNAUTHORIZED -> throw GmailUnauthorizedException()
                status in OK && json != null -> {
                    messages += GmailApi.json.decodeFromString(GmailMessage.serializer(), json)
                    retry -= id
                }
                status == HTTP_NOT_FOUND -> {
                    gone += id
                    retry -= id
                }
                // 429, 403 rate limits and 5xx: left in retry.
            }
        }
        return Result(messages, gone, retry)
    }

    /** One part of the answer: which lookup it answers, its HTTP status, and its JSON body. */
    private fun answer(part: String): Triple<Int, Int, String?>? {
        val index = CONTENT_ID.find(part)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val statusLine = STATUS.find(part) ?: return null
        // The body is the JSON after the answer's own headers.
        val rest = part.substring(statusLine.range.last + 1)
        val json = rest.indexOf('{').takeIf { it >= 0 }?.let { start -> rest.substring(start, rest.lastIndexOf('}') + 1) }
        return Triple(index, statusLine.groupValues[1].toInt(), json)
    }

    private companion object {
        const val CRLF = "\r\n"
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_NOT_FOUND = 404
        val OK = 200..299
        val BOUNDARY = Regex("""boundary=("?[^";]+"?)""", RegexOption.IGNORE_CASE)
        val CONTENT_ID = Regex("""Content-ID:\s*<response-item(\d+)>""", RegexOption.IGNORE_CASE)
        val STATUS = Regex("""HTTP/1\.1 (\d{3})""")
    }
}
