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

/**
 * An OAuth client ID: from local.properties (your own development setup), else from a Gradle property such as
 * -Ptrupost.google.clientId=… (how a build server like F-Droid's passes them). Blank switches that sign-in off.
 */
fun clientId(name: String): String =
    (localProps.getProperty(name) ?: providers.gradleProperty("trupost.$name").orNull).orEmpty().trim()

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
    val code = parts[0] * 10_000 + parts[1] * 100 + parts[2]
    val stated = file.readLines().getOrNull(1)?.let { Regex("""Version code: (\d+)""").matchEntire(it.trim())?.groupValues?.get(1) }
    check(stated == code.toString()) { "The second line of version.md must be \"Version code: $code\" for version $name" }
    AppVersion(name, code)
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
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"${clientId("microsoft.clientId")}\"")
        // Google sign-in in the browser (phones without Play services). Blank leaves that route switched off.
        val googleClientId = clientId("google.clientId")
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

    // Two builds of the same app. "play" can use Google Play services sign-in and ML Kit suggested replies,
    // both closed source (proprietary/google). "fdroid" has only open-source code: Gmail signs in through the
    // browser or with an app password, and suggested replies are hidden. Everything else is identical.
    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            isDefault = true
        }
        create("fdroid") {
            dimension = "distribution"
        }
    }

    // No dependency list encrypted for Google in the APK's signing block: F-Droid can't read or check it.
    // App bundles only ever go to Play, which uses it to warn about outdated libraries.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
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
    implementation(projects.providers.ews)
    implementation(projects.providers.carddav)
    implementation(projects.providers.masked)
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
    // Only in the "play" build, and only while the folder exists (F-Droid's recipe deletes it).
    findProject(":proprietary:google")?.let { "playImplementation"(it) }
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
