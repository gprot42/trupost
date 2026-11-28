plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.room)
}

android {
    namespace = "io.github.gprot42.trupost.core.database"
    // Migration tests read the exported schemas.
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
}

room {
    schemaDirectory("$projectDir/schemas")
}

ksp {
    arg("room.generateKotlin", "true")
}

dependencies {
    api(projects.core.model)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.sqlcipher)
    ksp(libs.androidx.room.compiler)
    androidTestImplementation(libs.androidx.room.testing)
}
