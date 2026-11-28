plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.feature.thread"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.providers.masked)
    implementation(projects.core.ai)
    implementation(projects.core.mime)
    implementation(projects.core.common)
    implementation(projects.core.safety)
    implementation(projects.core.html)
    implementation(projects.core.designsystem)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.compose.material.icons.core)
    testImplementation(libs.junit)
}
