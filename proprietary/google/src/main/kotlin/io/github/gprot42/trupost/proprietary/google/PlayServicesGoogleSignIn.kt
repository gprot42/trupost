package io.github.gprot42.trupost.proprietary.google

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.providers.gmail.PlayGrant
import io.github.gprot42.trupost.providers.gmail.PlayServicesException
import io.github.gprot42.trupost.providers.gmail.PlayServicesException.Reason
import io.github.gprot42.trupost.providers.gmail.PlayServicesSignIn
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/** Gmail access through Google Play services' AuthorizationClient. */
@Singleton
class PlayServicesGoogleSignIn @Inject constructor(@ApplicationContext private val context: Context) : PlayServicesSignIn {
    private val client by lazy { Identity.getAuthorizationClient(context) }

    override val isAvailable: Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    override suspend fun authorize(email: String?, scopes: List<String>): PlayGrant = mapped {
        grant(client.authorize(request(email, scopes)).await())
    }

    override fun resultFromIntent(data: Intent?): PlayGrant = mapped { grant(client.getAuthorizationResultFromIntent(data)) }

    private fun grant(result: AuthorizationResult): PlayGrant {
        val pending = result.pendingIntent
        if (result.hasResolution() && pending != null) return PlayGrant.NeedsConsent(pending.intentSender)
        val token = result.accessToken
            ?: throw PlayServicesException(Reason.OTHER, "Play services gave neither a consent screen nor a token")
        return PlayGrant.Token(token, result.grantedScopes)
    }

    private fun request(email: String?, scopes: List<String>): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(scopes.map(::Scope))
        .apply { if (email != null) setAccount(android.accounts.Account(email, "com.google")) }
        .build()

    /** Play services' status codes, turned into what the app does about them. */
    private inline fun mapped(block: () -> PlayGrant): PlayGrant = try {
        block()
    } catch (e: ApiException) {
        val status = "Google Play services status ${e.statusCode} (${CommonStatusCodes.getStatusCodeString(e.statusCode)})" +
            e.status.statusMessage?.let { ": $it" }.orEmpty()
        throw PlayServicesException(reasonFor(e), status, e)
    }

    private fun reasonFor(e: ApiException): Reason = when {
        e.statusCode in NOT_AVAILABLE -> Reason.NOT_AVAILABLE
        // DEVELOPER_ERROR: no Android OAuth client matches this package name + signing SHA-1. Also reported after
        // the account is picked, as status 8 with a marker in the message.
        e.statusCode == CommonStatusCodes.DEVELOPER_ERROR -> Reason.NOT_REGISTERED
        e.status.statusMessage.orEmpty().contains(UNREGISTERED) -> Reason.NOT_REGISTERED
        e.statusCode == CommonStatusCodes.CANCELED -> Reason.CANCELLED
        e.statusCode in TRANSIENT -> Reason.TRANSIENT
        else -> Reason.OTHER
    }

    private companion object {
        const val UNREGISTERED = "UNREGISTERED_ON_API_CONSOLE"
        val NOT_AVAILABLE = setOf(
            CommonStatusCodes.API_NOT_CONNECTED,
            ConnectionResult.SERVICE_MISSING,
            ConnectionResult.SERVICE_DISABLED,
            ConnectionResult.SERVICE_INVALID,
        )
        val TRANSIENT = setOf(
            CommonStatusCodes.NETWORK_ERROR,
            CommonStatusCodes.TIMEOUT,
            CommonStatusCodes.INTERRUPTED,
            CommonStatusCodes.INTERNAL_ERROR,
        )
    }
}
