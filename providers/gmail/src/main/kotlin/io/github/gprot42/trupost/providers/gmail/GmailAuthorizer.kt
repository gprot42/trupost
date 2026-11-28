package io.github.gprot42.trupost.providers.gmail

import android.content.Intent
import io.github.gprot42.trupost.core.common.NetworkRoute
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.sync.MorePermissionNeededException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gets Gmail access tokens: from the browser sign-in for accounts added that way, otherwise through Google Play
 * services, which keeps the grant itself (no client secret or refresh token in the app; the OAuth client is
 * matched by package name and signing key, see docs/gmail-setup.md). Play services is only in the Play build.
 */
@Singleton
class GmailAuthorizer @Inject constructor(
    /** Accounts that signed in through the browser keep their own tokens; they are asked first everywhere below. */
    private val browser: GoogleBrowserAuth,
    play: Optional<PlayServicesSignIn>,
) {
    private val play: PlayServicesSignIn? = play.orElse(null)

    /** One-tap sign-in can work: this is the Play build, and the phone has Google Play services. */
    val isAvailable: Boolean = this.play?.isAvailable == true

    /** Interactive or silent: a token, or a consent screen the caller must launch. */
    suspend fun authorize(email: String? = null, scopes: List<String> = SCOPES): PlayGrant =
        requirePlay().authorize(email, scopes)

    /**
     * A token that also carries [extra] scopes (asked for only when a feature needs them). Throws
     * [MorePermissionNeededException] with the consent screen to launch if the user hasn't granted them yet.
     */
    suspend fun accessTokenWith(account: Account, extra: List<String>): String {
        // The browser route asked for every scope at sign-in.
        browser.accessToken(account)?.let { return it }
        return when (val grant = authorizeQuietly(account, SCOPES + extra)) {
            is PlayGrant.Token -> grant.accessToken
            is PlayGrant.NeedsConsent -> throw MorePermissionNeededException(grant.intentSender)
        }
    }

    fun resultFromIntent(data: Intent?): PlayGrant = requirePlay().resultFromIntent(data)

    /** Background-safe: throws [ReauthRequiredException] instead of showing UI. */
    suspend fun accessToken(account: Account): String {
        browser.accessToken(account)?.let { return it }
        return when (val grant = authorizeQuietly(account, SCOPES)) {
            is PlayGrant.Token -> grant.accessToken
            is PlayGrant.NeedsConsent -> throw ReauthRequiredException(account.id)
        }
    }

    /**
     * Withdraws the app's Gmail access at Google (the same as removing it under "Third-party apps" in the Google
     * account). Best effort: if the phone is offline the grant stays until the user removes it there, which the
     * removal dialog says.
     */
    suspend fun revoke(account: Account): Boolean = withContext(Dispatchers.IO) {
        if (browser.owns(account)) return@withContext browser.revoke(account)
        runCatching {
            val token = (authorize(account.email) as? PlayGrant.Token)?.accessToken ?: return@runCatching false
            val conn = URL(REVOKE_URL).openConnection(NetworkRoute.javaProxy()) as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write("token=${URLEncoder.encode(token, "UTF-8")}".toByteArray()) }
                conn.responseCode in 200..299
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    /** Asks without showing anything. Transient Play services failures must not force the user to sign in again. */
    @Suppress("ThrowsCount") // no Play services, a passing hiccup, or a real refusal: each is handled differently
    private suspend fun authorizeQuietly(account: Account, scopes: List<String>): PlayGrant {
        val play = play ?: throw ReauthRequiredException(account.id)
        return try {
            play.authorize(account.email, scopes)
        } catch (e: PlayServicesException) {
            if (e.reason == PlayServicesException.Reason.TRANSIENT) throw IOException(e.message, e)
            throw ReauthRequiredException(account.id, e)
        }
    }

    private fun requirePlay(): PlayServicesSignIn =
        play ?: throw PlayServicesException(PlayServicesException.Reason.NOT_AVAILABLE, "this build has no Google Play services sign-in")

    companion object {
        /**
         * Read, label, archive, trash and send. Deliberately not the full `https://mail.google.com/` scope,
         * so the app can never permanently delete mail. Accounts added with the old read-only scope
         * are asked to sign in again once (the "Sign in again" banner).
         */
        const val SCOPE_MODIFY = "https://www.googleapis.com/auth/gmail.modify"
        val SCOPES = listOf(SCOPE_MODIFY)

        /** Changing settings such as the out-of-office reply. Asked for only when you first change it. */
        const val SCOPE_SETTINGS = "https://www.googleapis.com/auth/gmail.settings.basic"
        private const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"
        private const val TIMEOUT_MS = 10_000
    }
}
