plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.gprot42.trupost.providers.imap"
}

dependencies {
    api(projects.core.sync)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.mime)
    implementation(projects.core.security)
    implementation(projects.core.html)

    implementation(libs.jakarta.mail.api)
    implementation(libs.angus.mail)
    implementation(libs.angus.activation)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.greenmail)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Manual-testing helper: a local IMAP/SMTP server the emulator can reach at 10.0.2.2. Not part of any build.
tasks.register<JavaExec>("runDevMailServer") {
    group = "verification"
    description = "Runs a local GreenMail IMAP/SMTP server with sample mail for emulator testing."
    val unitTest = tasks.named<Test>("testDebugUnitTest")
    dependsOn(unitTest.map { it.taskDependencies })
    mainClass.set("io.github.gprot42.trupost.providers.imap.DevMailServer")
    classpath = files(unitTest.map { it.classpath })
    notCompatibleWithConfigurationCache("manual dev helper")
}
