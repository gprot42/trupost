plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.gprot42.trupost.providers.jmap"
}

dependencies {
    api(projects.core.sync)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.mime)
    implementation(projects.core.html)
    implementation(projects.core.security)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
