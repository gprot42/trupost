plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
}

android {
    namespace = "io.github.gprot42.trupost.core.data"
}

dependencies {
    api(projects.core.model)
    api(projects.core.sync)
    api(projects.core.assistant)
    api(projects.core.safety)
    api(projects.core.html)
    implementation(projects.core.common)
    implementation(projects.core.database)

    api(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.datastore.preferences)
    implementation(projects.core.mime)
    api(projects.core.crypto)
    implementation(projects.core.security)
    implementation(libs.okhttp)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.room.runtime)
    androidTestImplementation(testFixtures(projects.core.crypto))
}
