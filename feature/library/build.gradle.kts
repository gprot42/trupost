plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.feature.library"
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.designsystem)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
}
