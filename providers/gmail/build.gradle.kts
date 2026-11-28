plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.gprot42.trupost.providers.gmail"
}

dependencies {
    api(projects.core.sync)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.mime)

    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.jsoup)
    api(libs.play.services.auth)
    api(libs.appauth)
    implementation(projects.core.security)
    implementation(libs.kotlinx.coroutines.play.services)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
