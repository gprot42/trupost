plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.gprot42.trupost.providers.graph"

    // AppAuth's manifest needs a redirect scheme even in this module's test APK; the app sets the real one.
    defaultConfig {
        manifestPlaceholders["appAuthRedirectScheme"] = "io.github.gprot42.trupost.test"
    }
}

dependencies {
    api(projects.core.sync)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.mime)
    implementation(projects.core.security)

    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    api(libs.appauth)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
