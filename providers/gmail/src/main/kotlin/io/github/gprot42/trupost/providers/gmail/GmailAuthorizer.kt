package io.github.gprot42.trupost.providers.gmail

import android.content.Context
import android.content.Intent
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.sync.MorePermissionNeededException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import io.github.gprot42.trupost.core.common.NetworkRoute

/**
 * Gets Gmail access tokens through Google Play services' AuthorizationClient.
 *
 * No client secret or refresh token is handled by the app: Play services keeps the grant and
 * hands out fresh access tokens. The OAuth client is matched by package name + signing SHA-1,
 * so there is no client ID in the code (see docs/gmail-setup.md).
 */
@Singleton
class GmailAuthorizer @Inject constructor(
    @ApplicationContext context: Context,
    /** Accounts that signed in through the browser keep their own tokens; they are asked first everywhere below. */
    private val browser: GoogleBrowserAuth,
) {
    private val client = Identity.getAuthorizationClient(context)

    /**
     * False on phones without Google Play services (GrapheneOS without the sandboxed Play apps, other de-Googled
     * Android). One-tap Google sign-in can't work there; Gmail is still reachable with an app password.
     */
    val isAvailable: Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    /** Interactive or silent. If [AuthorizationResult.hasResolution] the caller must launch the PendingIntent. */
    suspend fun authorize(email: String? = null, scopes: List<Scope> = SCOPES): AuthorizationResult =
        client.authorize(request(email, scopes)).await()

    /**
     * A token that also carries [extra] scopes (asked for only when a feature needs them). Throws
     * [MorePermissionNeededException] with the consent screen to launch if the user hasn't granted them yet.
     */
    suspend fun accessTokenWith(account: Account, extra: List<Scope>): String {
        // The browser route asked for every scope at sign-in.
        browser.accessToken(account)?.let { return it }
        val result = authorizeQuietly(account, SCOPES + extra)
        val pending = result.pendingIntent
        if (result.hasResolution() && pending != null) throw MorePermissionNeededException(pending.intentSender)
        return result.accessToken ?: throw ReauthRequiredException(account.id)
    }

    fun resultFromIntent(data: Intent?): AuthorizationResult = client.getAuthorizationResultFromIntent(data)

    /** Background-safe: throws [ReauthRequiredException] instead of showing UI. */
    suspend fun accessToken(account: Account): String {
        browser.accessToken(account)?.let { return it }
        val result = authorizeQuietly(account, SCOPES)
        if (result.hasResolution()) throw ReauthRequiredException(account.id)
        return result.accessToken ?: throw ReauthRequiredException(account.id)
    }

    /**
     * Withdraws the app's Gmail access at Google (the same as removing it under "Third-party apps" in the Google
     * account). Best effort: if the phone is offline the grant stays until the user removes it there, which the
     * removal dialog says.
     */
    suspend fun revoke(account: Account): Boolean = withContext(Dispatchers.IO) {
        if (browser.owns(account)) return@withContext browser.revoke(account)
        runCatching {
            val result = authorize(account.email)
            val token = result.accessToken?.takeIf { !result.hasResolution() } ?: return@runCatching false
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
    private suspend fun authorizeQuietly(account: Account, scopes: List<Scope>): AuthorizationResult = try {
        authorize(account.email, scopes)
    } catch (e: ApiException) {
        if (e.statusCode in TRANSIENT_CODES) throw IOException("Play services unavailable: ${e.statusCode}", e)
        throw ReauthRequiredException(account.id, e)
    }

    private fun request(email: String?, scopes: List<Scope>): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(scopes)
        .apply { if (email != null) setAccount(android.accounts.Account(email, "com.google")) }
        .build()

    companion object {
        /**
         * Read, label, archive, trash and send. Deliberately not the full `https://mail.google.com/` scope,
         * so the app can never permanently delete mail. Accounts added with the old read-only scope
         * are asked to sign in again once (the "Sign in again" banner).
         */
        const val SCOPE_MODIFY = "https://www.googleapis.com/auth/gmail.modify"
        val SCOPES = listOf(Scope(SCOPE_MODIFY))

        /** Changing settings such as the out-of-office reply. Asked for only when you first change it. */
        val SCOPE_SETTINGS = Scope("https://www.googleapis.com/auth/gmail.settings.basic")
        private const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"
        private const val TIMEOUT_MS = 10_000
        private val TRANSIENT_CODES = setOf(
            CommonStatusCodes.NETWORK_ERROR,
            CommonStatusCodes.TIMEOUT,
            CommonStatusCodes.INTERRUPTED,
            CommonStatusCodes.INTERNAL_ERROR,
        )
    }
}
