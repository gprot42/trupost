plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.gprot42.trupost.providers.jmap"

    defaultConfig {
        // The live-server test runs only when given a password: -Pandroid.testInstrumentationRunnerArguments.jmapPassword=…
        testInstrumentationRunnerArguments["jmapSession"] = "http://10.0.2.2:18080/jmap/session"
    }
}

dependencies {
    api(projects.core.sync)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.mime)
    implementation(projects.core.html)
    implementation(projects.core.security)
    // The Sieve script builder, shared with IMAP (ManageSieve).
    implementation(projects.providers.imap)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.room.runtime)
    androidTestImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
