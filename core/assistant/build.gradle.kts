plugins {
    alias(libs.plugins.mail.jvm.library)
}

dependencies {
    implementation(libs.jsoup)
    implementation(libs.kotlinx.serialization.json)
}
