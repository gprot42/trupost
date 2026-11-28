package io.github.gprot42.trupost.providers.graph

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Supplied by the app module (from local.properties), so no client ID is hard-coded in a library. */
data class MicrosoftOAuthConfig(val clientId: String, val redirectUri: String) {
    val isConfigured: Boolean get() = clientId.isNotBlank()
}

/**
 * Microsoft sign-in with AppAuth: authorization code + PKCE in a Custom Tab, no client secret.
 * The refresh token is kept inside the serialized AuthState, encrypted in the TokenStore.
 */
@Singleton
class MicrosoftAuth @Inject constructor(
    @ApplicationContext private val context: Context,
    private val config: MicrosoftOAuthConfig,
    private val tokenStore: TokenStore,
) {
    private val serviceConfig = AuthorizationServiceConfiguration(Uri.parse(AUTHORIZE), Uri.parse(TOKEN))

    val isConfigured: Boolean get() = config.isConfigured

    fun signInIntent(): Intent {
        val request = AuthorizationRequest.Builder(serviceConfig, config.clientId, ResponseTypeValues.CODE, Uri.parse(config.redirectUri))
            .setScopes(SCOPES)
            .setPrompt("select_account")
            .build()
        val service = AuthorizationService(context)
        return try {
            service.getAuthorizationRequestIntent(request)
        } finally {
            service.dispose()
        }
    }

    /** Exchanges the redirect result for tokens. */
    suspend fun completeSignIn(data: Intent): AuthState {
        val response = AuthorizationResponse.fromIntent(data)
        val error = AuthorizationException.fromIntent(data)
        if (response == null) throw error ?: IOException("Sign-in was cancelled")
        val state = AuthState(response, error)
        val service = AuthorizationService(context)
        try {
            val tokens = suspendCancellableCoroutine { cont ->
                service.performTokenRequest(response.createTokenExchangeRequest()) { tokenResponse, ex ->
                    if (tokenResponse != null) cont.resume(tokenResponse) else cont.resumeWithException(ex ?: IOException("token exchange failed"))
                }
            }
            state.update(tokens, null)
            return state
        } finally {
            service.dispose()
        }
    }

    /** A valid access token, refreshing (and re-saving) the AuthState if needed. */
    suspend fun accessToken(account: Account): String {
        val json = tokenStore.get(account.id.value) ?: throw ReauthRequiredException(account.id)
        val state = runCatching { AuthState.jsonDeserialize(json) }.getOrElse { throw ReauthRequiredException(account.id, it) }
        val service = AuthorizationService(context)
        try {
            val token = suspendCancellableCoroutine { cont ->
                state.performActionWithFreshTokens(service) { accessToken, _, ex ->
                    when {
                        accessToken != null -> cont.resume(accessToken)
                        ex?.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR -> cont.resumeWithException(ReauthRequiredException(account.id, ex))
                        else -> cont.resumeWithException(IOException("token refresh failed", ex))
                    }
                }
            }
            tokenStore.put(account.id.value, state.jsonSerializeString())
            return token
        } finally {
            service.dispose()
        }
    }

    suspend fun save(accountId: String, state: AuthState) = tokenStore.put(accountId, state.jsonSerializeString())

    /** Deletes the stored tokens. Microsoft has no revocation endpoint for public clients; the refresh token is simply dropped. */
    suspend fun forget(accountId: String) = tokenStore.remove(accountId)

    fun currentAccessToken(state: AuthState): String = checkNotNull(state.accessToken) { "no access token" }

    companion object {
        private const val AUTHORIZE = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        private const val TOKEN = "https://login.microsoftonline.com/common/oauth2/v2.0/token"
        val SCOPES = listOf(
            "offline_access",
            "https://graph.microsoft.com/User.Read",
            "https://graph.microsoft.com/Mail.ReadWrite",
            "https://graph.microsoft.com/Mail.Send",
            // Out-of-office reply. Asked for at sign-in: Microsoft sign-in can't add a permission later without
            // repeating the whole sign-in, which would be worse than asking once.
            "https://graph.microsoft.com/MailboxSettings.ReadWrite",
        )
    }
}
