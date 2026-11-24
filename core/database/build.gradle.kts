plugins {
    alias(libs.plugins.mail.android.library)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.room)
}

android {
    namespace = "com.example.mail.core.database"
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
    ksp(libs.androidx.room.compiler)
}
