plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.mail.screenshot.tests)
}

android {
    namespace = "io.github.gprot42.trupost.feature.compose"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.ai)
    implementation(projects.core.html)
    implementation(libs.richeditor.compose)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)

    testImplementation(libs.kotlinx.coroutines.test)
}
