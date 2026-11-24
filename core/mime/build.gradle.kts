plugins {
    alias(libs.plugins.mail.jvm.library)
}

dependencies {
    api(projects.core.model)
    implementation(libs.jakarta.mail.api)
    implementation(libs.angus.mail)
    implementation(libs.angus.activation)
}
