package io.github.gprot42.trupost.core.security

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * When the app should ask to be unlocked: on every cold start, and after it has been in the
 * background longer than [timeoutMs]. Pure logic, so it's unit-tested.
 */
class AppLockTimer(private val timeoutMs: Long = 60_000, private val clock: () -> Long = System::currentTimeMillis) {
    private var unlocked = false
    private var backgroundedAt: Long? = null

    fun onBackground() {
        if (unlocked) backgroundedAt = clock()
    }

    fun shouldLock(enabled: Boolean): Boolean {
        if (!enabled) return false
        if (!unlocked) return true
        val since = backgroundedAt ?: return false
        if (clock() - since > timeoutMs) {
            unlocked = false
            return true
        }
        backgroundedAt = null
        return false
    }

    fun onUnlocked() {
        unlocked = true
        backgroundedAt = null
    }
}

/** Device authentication: fingerprint/face, or the phone's PIN/pattern/password as a fallback. */
object DeviceAuth {
    private val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /** False if the phone has no screen lock at all; the app lock can't be turned on then. */
    fun available(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 30) {
        BiometricManager.from(context).canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
    } else {
        context.getSystemService(KeyguardManager::class.java).isDeviceSecure
    }

    fun prompt(activity: FragmentActivity, title: String, subtitle: String, onSuccess: () -> Unit, onFailure: () -> Unit) {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(authenticators) else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
            }
            .build()
        BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onFailure()
            },
        ).authenticate(info)
    }
}
