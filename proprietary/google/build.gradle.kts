/*
 * Everything closed source the app can use, in one place: Google Play services sign-in (one-tap Gmail) and
 * ML Kit (suggested replies). Only the "play" build includes this module; the "fdroid" build doesn't, and
 * F-Droid's recipe deletes this folder before building. Coordinates are written out here, not in the version
 * catalog, so that deleting the folder removes every mention of them.
 */
plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.proprietary.google"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.providers.gmail)
    implementation("com.google.android.gms:play-services-auth:21.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:${libs.versions.coroutines.get()}")
    implementation("com.google.mlkit:smart-reply:17.0.4")
}
