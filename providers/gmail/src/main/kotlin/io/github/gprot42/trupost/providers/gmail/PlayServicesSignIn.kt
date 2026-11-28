package io.github.gprot42.trupost.providers.gmail

import android.content.Intent
import android.content.IntentSender
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Google's one-tap sign-in through Google Play services. Play services is closed source, so this lives in the
 * Play build only (proprietary/google). The F-Droid build has none, and Gmail signs in through the browser
 * ([GoogleBrowserAuth]) or with an app password instead.
 */
interface PlayServicesSignIn {
    /** False on phones without Google Play services (GrapheneOS without sandboxed Play, other de-Googled phones). */
    val isAvailable: Boolean

    /** Asks for [scopes] for [email] (null: let the user pick). Throws [PlayServicesException]. */
    suspend fun authorize(email: String?, scopes: List<String>): PlayGrant

    /** What the consent screen answered. Throws [PlayServicesException], including when the user backed out. */
    fun resultFromIntent(data: Intent?): PlayGrant
}

sealed interface PlayGrant {
    data class Token(val accessToken: String, val grantedScopes: List<String>) : PlayGrant

    /** The user has to agree first: launch this, then pass the result to [PlayServicesSignIn.resultFromIntent]. */
    data class NeedsConsent(val intentSender: IntentSender) : PlayGrant
}

/** Play services said no. [reason] is what the app does about it; the message carries Google's own status. */
class PlayServicesException(val reason: Reason, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Reason {
        /** Play services missing, disabled or too old. */
        NOT_AVAILABLE,

        /** No OAuth client matches this package name and signing key (see docs/gmail-setup.md). */
        NOT_REGISTERED,

        /** Network trouble or Play services busy: worth trying again later. */
        TRANSIENT,

        /** The user backed out of the consent screen. */
        CANCELLED,
        OTHER,
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PlayServicesSignInModule {
    @BindsOptionalOf
    abstract fun signIn(): PlayServicesSignIn
}
