package io.github.gprot42.trupost.providers.gmail

import io.github.gprot42.trupost.core.common.MailLog
import okhttp3.Interceptor
import okhttp3.Response
import kotlin.random.Random

/**
 * Keeps the app inside Gmail's per-user speed limit, and recovers when it is hit anyway.
 *
 * Gmail allows each user a budget of request "units" per second; fetching a message costs five, so a first sync
 * that fetches as fast as the network allows blows through it and Gmail answers 403 "rate limit exceeded" to
 * everything, including the message someone just opened. So requests are spaced out, a refused request waits and
 * tries again, and one that is still refused is reported as 429 so callers treat it as "try later", never as
 * "this request is wrong".
 *
 * Only the reason is ever logged, never a body: bodies are mail.
 */
class GmailPacing(
    private val spacingMillis: Long = SPACING_MS,
    private val backoffMillis: Long = BACKOFF_MS,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = System::currentTimeMillis,
) : Interceptor {
    private val lock = Any()
    private var nextSlot = 0L

    override fun intercept(chain: Interceptor.Chain): Response {
        var attempt = 0
        while (true) {
            waitForSlot()
            val response = chain.proceed(chain.request())
            val reason = retryable(response)
            if (reason == null) {
                if (response.code >= HTTP_BAD_REQUEST) MailLog.w(TAG, "${chain.request().method} ${response.code}: ${reasonOf(response)}")
                return response
            }
            if (attempt == MAX_RETRIES) {
                MailLog.w(TAG, "still refused after $attempt retries: ${response.code} $reason")
                // 403 means "forbidden" to callers; a speed limit is not that.
                return if (response.code == HTTP_FORBIDDEN) response.newBuilder().code(HTTP_TOO_MANY).build() else response
            }
            val wait = response.header("Retry-After")?.toLongOrNull()?.times(SECOND_MS)?.coerceAtMost(MAX_WAIT_MS)
                ?: ((backoffMillis shl attempt) + Random.nextLong(backoffMillis + 1))
            MailLog.i(TAG, "Gmail said ${response.code} $reason; waiting $wait ms (retry ${attempt + 1})")
            io.github.gprot42.trupost.core.common.SyncTiming.note("gmail refused ${response.code} ($reason): waiting ${wait}ms")
            response.close()
            pushBack(wait)
            attempt++
        }
    }

    /** One request per [spacingMillis] across all threads. */
    private fun waitForSlot() {
        val wait = synchronized(lock) {
            val t = now()
            val slot = maxOf(t, nextSlot)
            nextSlot = slot + spacingMillis
            slot - t
        }
        if (wait > 0) sleep(wait)
    }

    /** After a refusal, everyone waits, not only the request that was refused. */
    private fun pushBack(wait: Long) {
        synchronized(lock) { nextSlot = maxOf(nextSlot, now() + wait) }
    }

    /** Why this response is worth trying again, or null if it isn't. */
    private fun retryable(response: Response): String? = when {
        response.code == HTTP_TOO_MANY -> "too many requests"
        response.code in SERVER_ERRORS -> "server error"
        response.code == HTTP_FORBIDDEN -> reasonOf(response).takeIf { RATE_LIMIT.containsMatchIn(it) }
        else -> null
    }

    /** Google's machine-readable reason ("rateLimitExceeded", "insufficientPermissions"…) and its one-line message. */
    private fun reasonOf(response: Response): String {
        val body = runCatching { response.peekBody(PEEK_BYTES).string() }.getOrDefault("")
        val reason = REASON.find(body)?.groupValues?.get(1)
        val message = MESSAGE.find(body)?.groupValues?.get(1)
        return listOfNotNull(reason, message).joinToString(": ").ifEmpty { "no reason given" }
    }

    private companion object {
        const val TAG = "Gmail"

        /** 25 requests a second: 125 units for message fetches, half of Gmail's 250-unit budget. */
        const val SPACING_MS = 40L

        const val BACKOFF_MS = 1_000L
        const val MAX_RETRIES = 4
        const val MAX_WAIT_MS = 30_000L
        const val SECOND_MS = 1_000L
        const val PEEK_BYTES = 4_096L
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_FORBIDDEN = 403
        const val HTTP_TOO_MANY = 429
        val SERVER_ERRORS = setOf(500, 502, 503, 504)
        val RATE_LIMIT = Regex("(?i)rate.?limit|quota")
        val REASON = Regex("\"reason\"\\s*:\\s*\"([^\"]+)\"")
        val MESSAGE = Regex("\"message\"\\s*:\\s*\"([^\"]{0,200})")
    }
}
