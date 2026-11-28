plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.core.security"
}

dependencies {
    implementation(libs.tink.android)
    api(libs.androidx.biometric)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.core)
}
