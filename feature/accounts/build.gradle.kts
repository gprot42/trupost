plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.feature.accounts"

    // AppAuth's manifest needs a redirect scheme even in this module's test APK; the app sets the real one.
    defaultConfig {
        manifestPlaceholders["appAuthRedirectScheme"] = "io.github.gprot42.trupost.test"
    }
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.providers.gmail)
    implementation(projects.providers.imap)
    implementation(projects.providers.graph)
    implementation(projects.providers.jmap)
    implementation(projects.providers.ews)
    implementation(libs.retrofit.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.compose.material.icons.core)
}
