plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "com.example.mail.core.ai"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.security)
    implementation(projects.core.html)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.datastore.preferences)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
