import java.util.Properties

/** Developer-specific OAuth client IDs live in local.properties (never committed). */
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

/**
 * Upload-key details for Play releases, kept out of git in keystore.properties:
 *   storeFile=/path/to/upload.jks  storePassword=…  keyAlias=…  keyPassword=…
 * Without it, release builds are unsigned (fine for CI checks, not for uploading).
 */
val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

plugins {
    alias(libs.plugins.mail.android.application)
    alias(libs.plugins.mail.android.compose)
    alias(libs.plugins.mail.hilt)
    alias(libs.plugins.baselineprofile)
    // Builds the open-source licence list shown under Settings → About, from the dependencies at build time.
    alias(libs.plugins.aboutlibraries)
}

aboutLibraries {
    // Only what's in the dependencies' own metadata; never call out to GitHub or other services during a build.
    offlineMode = true
    // Not needed for the list, and keeps build machine details out of the app.
    excludeFields = arrayOf("generated")
}

/**
 * The version, from the first line of version.md at the top of the project ("0.1.0"). The version code Android
 * compares is worked out from it, so the two can't drift apart.
 */
data class AppVersion(val name: String, val code: Int)

val appVersion: AppVersion = run {
    val file = rootProject.file("version.md")
    val name = file.readLines().first().trim()
    val parts = Regex("""(\d{1,2})\.(\d{1,2})\.(\d{1,2})""").matchEntire(name)?.groupValues?.drop(1)?.map(String::toInt)
        ?: error("The first line of version.md must be a version like 0.1.0, each part below 100; it is \"$name\"")
    AppVersion(name, parts[0] * 10_000 + parts[1] * 100 + parts[2])
}

android {
    namespace = "io.github.gprot42.trupost"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        // Placeholder: replace before the first Play Store upload (it can never change afterwards).
        applicationId = "io.github.gprot42.trupost"
        versionCode = appVersion.code
        versionName = appVersion.name
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"${localProps.getProperty("microsoft.clientId", "")}\"")
        // Google sign-in in the browser (phones without Play services). Blank leaves that route switched off.
        val googleClientId = localProps.getProperty("google.clientId", "").trim()
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")
        // Google sends the browser back to the client ID turned around; an unused scheme when not set up.
        manifestPlaceholders["googleRedirectScheme"] =
            if (googleClientId.endsWith(".apps.googleusercontent.com")) {
                "com.googleusercontent.apps." + googleClientId.removeSuffix(".apps.googleusercontent.com")
            } else {
                "io.github.gprot42.trupost.google.unset"
            }
        // Public URL of the hosted privacy policy (gradle.properties). Settings → About links to it when set.
        buildConfigField("String", "PRIVACY_POLICY_URL", "\"${providers.gradleProperty("mail.privacyPolicyUrl").getOrElse("")}\"")
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("upload") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // AppAuth redirect scheme = the installed package name, e.g. io.github.gprot42.trupost.debug://oauth2redirect
            manifestPlaceholders["appAuthRedirectScheme"] = "io.github.gprot42.trupost.debug"
        }
        release {
            manifestPlaceholders["appAuthRedirectScheme"] = "io.github.gprot42.trupost"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("upload")
        }
    }
}

// The sample mailbox: in debug builds, and in the benchmark builds so profiles cover real screens.
// Never in the release build people install.
android.sourceSets.matching { it.name in setOf("debug", "benchmarkRelease", "nonMinifiedRelease") }
    .configureEach { java.srcDir("src/demo/java") }

// The baseline-profile plugin makes benchmarkRelease / nonMinifiedRelease copies of release to run on a
// device. They're only ever installed locally, so they use the debug key.
androidComponents {
    onVariants(selector().withBuildType("benchmarkRelease")) { it.signingConfig.setConfig(android.signingConfigs.getByName("debug")) }
    onVariants(selector().withBuildType("nonMinifiedRelease")) { it.signingConfig.setConfig(android.signingConfigs.getByName("debug")) }
}

dependencies {
    implementation(libs.androidx.webkit)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.security)
    implementation(projects.core.designsystem)
    implementation(projects.core.data)
    implementation(projects.core.mime)
    implementation(projects.core.ai)
    implementation(projects.providers.gmail)
    implementation(projects.providers.imap)
    implementation(projects.providers.graph)
    implementation(projects.providers.jmap)
    implementation(projects.feature.search)
    implementation(projects.feature.inbox)
    implementation(projects.feature.thread)
    implementation(projects.feature.accounts)
    implementation(projects.feature.compose)
    implementation(projects.feature.settings)
    implementation(projects.feature.library)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.profileinstaller)
    baselineProfile(projects.baselineprofile)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
}
