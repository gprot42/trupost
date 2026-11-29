plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.feature.settings"
}

dependencies {
    implementation(projects.core.data)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(projects.providers.carddav)
    implementation(projects.providers.imap)
    implementation(projects.providers.masked)
    implementation(projects.core.sync)
    implementation(projects.core.ai)
    implementation(projects.core.security)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.aboutlibraries.compose.m3)

    testImplementation(libs.kotlinx.coroutines.test)
}
