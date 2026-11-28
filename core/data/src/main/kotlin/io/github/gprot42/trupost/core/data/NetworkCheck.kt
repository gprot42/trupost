package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.NetworkRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Checks the route works, only when you ask: one request to the Tor Project's own check service, the way every
 * other connection goes. It answers whether the request arrived from the Tor network.
 */
class NetworkCheck @Inject constructor() {
    enum class Result { TOR, NOT_TOR, FAILED }

    private val http = OkHttpClient.Builder()
        .proxySelector(NetworkRoute.proxySelector)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Suppress("TooGenericExceptionCaught") // any failure means the same thing here
    suspend fun run(): Result = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(CHECK_URL).build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) Result.FAILED else if (isTor(body)) Result.TOR else Result.NOT_TOR
            }
        } catch (e: Exception) {
            MailLog.w(TAG, "connection check failed", e)
            Result.FAILED
        }
    }

    internal companion object {
        const val CHECK_URL = "https://check.torproject.org/api/ip"
        private const val TAG = "NetworkCheck"

        /** The service answers `{"IsTor":true,"IP":"…"}`. */
        fun isTor(body: String) = Regex(""""IsTor"\s*:\s*true""").containsMatchIn(body)
    }
}
