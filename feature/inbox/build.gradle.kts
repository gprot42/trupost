plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.mail.screenshot.tests)
}

android {
    namespace = "io.github.gprot42.trupost.feature.inbox"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.designsystem)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.compose.material.icons.core)

    testImplementation(libs.kotlinx.coroutines.test)
}
