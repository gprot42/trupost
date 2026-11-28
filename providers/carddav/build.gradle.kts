plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.providers.carddav"
}

dependencies {
    api(projects.core.sync)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.security)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.room.runtime)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
