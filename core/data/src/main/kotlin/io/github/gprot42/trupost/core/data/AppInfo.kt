package io.github.gprot42.trupost.core.data

/** Facts about the installed app for the About screen. Provided by the app module, which owns BuildConfig. */
data class AppInfo(
    val versionName: String,
    val versionCode: Int,
    /** Empty until the privacy policy is published (gradle.properties: mail.privacyPolicyUrl). */
    val privacyPolicyUrl: String,
)
