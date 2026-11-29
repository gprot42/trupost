plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.gprot42.trupost.providers.ews"
}

dependencies {
    api(projects.core.sync)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.mime)
    implementation(projects.core.html)
    implementation(projects.core.security)
    // Reading a message's MIME (body, attachments) the same way as IMAP.
    implementation(projects.providers.imap)

    implementation(libs.okhttp)
    implementation(libs.jakarta.mail.api)
    implementation(libs.angus.mail)
    implementation(libs.bouncycastle.prov)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.room.runtime)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
