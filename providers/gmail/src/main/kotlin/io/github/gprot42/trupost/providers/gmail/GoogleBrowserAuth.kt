package io.github.gprot42.trupost.providers.gmail

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlin.coroutines.resumeWithException
import io.github.gprot42.trupost.core.common.NetworkRoute

/** The Google OAuth client ID, supplied by the app module (from local.properties). Blank: not set up. */
data class GoogleOAuthConfig(val clientId: String) {
    val isConfigured: Boolean get() = clientId.endsWith(SUFFIX) && clientId.length > SUFFIX.length

    /**
     * Where Google sends the browser back to: the client ID turned around, as Google requires for installed apps
     * ("com.googleusercontent.apps.1234-abc:/oauth2redirect"). The app registers the scheme in its manifest.
     */
    val redirectScheme: String get() = "com.googleusercontent.apps." + clientId.removeSuffix(SUFFIX)
    val redirectUri: String get() = "$redirectScheme:/oauth2redirect"

    private companion object {
        const val SUFFIX = ".apps.googleusercontent.com"
    }
}

/**
 * Google sign-in in the phone's browser, for phones without Google Play services (GrapheneOS and other
 * de-Googled Android) or when the Play services route is unavailable. Authorization code + PKCE with AppAuth, no
 * client secret. The app then holds the refresh token itself, encrypted in the [TokenStore], instead of Play
 * services holding the grant.
 *
 * Needs the same Android OAuth client as the Play services route, with "custom URI scheme" enabled in its
 * advanced settings (see docs/gmail-setup.md).
 */
@Singleton
class GoogleBrowserAuth @Inject constructor(
    @ApplicationContext private val context: Context,
    private val config: GoogleOAuthConfig,
    private val tokenStore: TokenStore,
) {
    private val serviceConfig = AuthorizationServiceConfiguration(Uri.parse(AUTHORIZE), Uri.parse(TOKEN))

    val isConfigured: Boolean get() = config.isConfigured

    /** Opens Google's sign-in page. [email] pre-selects an account when signing in again. */
    fun signInIntent(email: String? = null): Intent {
        val request = AuthorizationRequest.Builder(serviceConfig, config.clientId, ResponseTypeValues.CODE, Uri.parse(config.redirectUri))
            .setScopes(SCOPES)
            // "consent" makes Google issue a refresh token even if this account approved the app before.
            .setPrompt("consent")
            .apply { if (email != null) setLoginHint(email) }
            .build()
        val service = routedAuthorizationService(context)
        return try {
            service.getAuthorizationRequestIntent(request)
        } finally {
            service.dispose()
        }
    }

    /** Exchanges the browser's answer for tokens. Throws if the user backed out or Google refused. */
    suspend fun completeSignIn(data: Intent): AuthState {
        val response = AuthorizationResponse.fromIntent(data)
        val error = AuthorizationException.fromIntent(data)
        if (response == null) throw error ?: IOException("Sign-in was cancelled")
        val state = AuthState(response, error)
        val service = routedAuthorizationService(context)
        try {
            val tokens = suspendCancellableCoroutine { cont ->
                service.performTokenRequest(response.createTokenExchangeRequest()) { tokenResponse, ex ->
                    if (tokenResponse != null) cont.resume(tokenResponse) else cont.resumeWithException(ex ?: IOException("token exchange failed"))
                }
            }
            state.update(tokens, null)
            if (state.refreshToken == null) throw IOException("Google returned no refresh token")
            return state
        } finally {
            service.dispose()
        }
    }

    fun accessTokenOf(state: AuthState): String = checkNotNull(state.accessToken) { "no access token" }

    suspend fun save(accountId: String, state: AuthState) = tokenStore.put(key(accountId), state.jsonSerializeString())

    /** True if this account signed in through the browser (so the app, not Play services, holds its tokens). */
    suspend fun owns(account: Account): Boolean = tokenStore.get(key(account.id.value)) != null

    /** A valid access token for a browser-signed-in account, refreshed if needed; null for any other account. */
    suspend fun accessToken(account: Account): String? {
        val json = tokenStore.get(key(account.id.value)) ?: return null
        val state = runCatching { AuthState.jsonDeserialize(json) }.getOrElse { throw ReauthRequiredException(account.id, it) }
        val service = routedAuthorizationService(context)
        try {
            val token = suspendCancellableCoroutine { cont -> freshToken(state, service, account, cont) }
            tokenStore.put(key(account.id.value), state.jsonSerializeString())
            return token
        } finally {
            service.dispose()
        }
    }

    private fun freshToken(state: AuthState, service: AuthorizationService, account: Account, cont: CancellableContinuation<String>) {
        state.performActionWithFreshTokens(service) { accessToken, _, ex ->
            when {
                accessToken != null -> cont.resume(accessToken)
                // "invalid_grant": access was withdrawn at Google, or the refresh token expired.
                ex?.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR -> cont.resumeWithException(ReauthRequiredException(account.id, ex))
                else -> cont.resumeWithException(IOException("token refresh failed", ex))
            }
        }
    }

    /** Withdraws the app's access at Google (best effort) and forgets the tokens. */
    suspend fun revoke(account: Account): Boolean = withContext(Dispatchers.IO) {
        val json = tokenStore.get(key(account.id.value)) ?: return@withContext false
        val token = runCatching { AuthState.jsonDeserialize(json).refreshToken }.getOrNull()
        tokenStore.remove(key(account.id.value))
        if (token == null) return@withContext false
        runCatching {
            val conn = URL(REVOKE).openConnection(NetworkRoute.javaProxy()) as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write("token=${URLEncoder.encode(token, "UTF-8")}".toByteArray()) }
                conn.responseCode in HTTP_OK
            } finally {
                conn.disconnect()
            }
        }.onFailure { MailLog.w(TAG, "couldn't withdraw access at Google", it) }.getOrDefault(false)
    }

    private fun key(accountId: String) = "google-browser:$accountId"

    companion object {
        private const val TAG = "GoogleBrowserAuth"
        private const val AUTHORIZE = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN = "https://oauth2.googleapis.com/token"
        private const val REVOKE = "https://oauth2.googleapis.com/revoke"
        private const val TIMEOUT_MS = 10_000
        private val HTTP_OK = 200..299

        /**
         * Both asked for at sign-in: the browser route can't add a permission later without repeating the whole
         * sign-in. Still never the full `https://mail.google.com/` scope, so mail can't be permanently deleted.
         */
        val SCOPES = listOf(GmailAuthorizer.SCOPE_MODIFY, "https://www.googleapis.com/auth/gmail.settings.basic")
    }
}
