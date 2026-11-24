plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.screenshot.tests)
}

android {
    namespace = "com.example.mail.core.designsystem"
}
