package com.example.mail.providers.gmail

import android.content.Context
import android.content.Intent
import com.example.mail.core.model.Account
import com.example.mail.core.sync.ReauthRequiredException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.tasks.await
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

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
) {
    private val client = Identity.getAuthorizationClient(context)

    /** Interactive or silent. If [AuthorizationResult.hasResolution] the caller must launch the PendingIntent. */
    suspend fun authorize(email: String? = null): AuthorizationResult = client.authorize(request(email)).await()

    fun resultFromIntent(data: Intent?): AuthorizationResult = client.getAuthorizationResultFromIntent(data)

    /** Background-safe: throws [ReauthRequiredException] instead of showing UI. */
    suspend fun accessToken(account: Account): String {
        val result = try {
            authorize(account.email)
        } catch (e: ApiException) {
            // Transient failures must not force the user to sign in again.
            if (e.statusCode in TRANSIENT_CODES) throw IOException("Play services unavailable: ${e.statusCode}", e)
            throw ReauthRequiredException(account.id, e)
        }
        if (result.hasResolution()) throw ReauthRequiredException(account.id)
        return result.accessToken ?: throw ReauthRequiredException(account.id)
    }

    private fun request(email: String?): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(SCOPES)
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
        private val TRANSIENT_CODES = setOf(
            CommonStatusCodes.NETWORK_ERROR,
            CommonStatusCodes.TIMEOUT,
            CommonStatusCodes.INTERRUPTED,
            CommonStatusCodes.INTERNAL_ERROR,
        )
    }
}
