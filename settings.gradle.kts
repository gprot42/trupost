pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "trupost"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")
include(":baselineprofile")
include(":core:model")
include(":core:common")
include(":core:database")
include(":core:security")
include(":core:designsystem")
include(":core:sync")
include(":core:html")
include(":core:mime")
include(":core:assistant")
include(":core:safety")
include(":core:crypto")
include(":core:data")
include(":core:ai")
include(":providers:gmail")
include(":providers:imap")
include(":providers:graph")
include(":providers:jmap")
include(":providers:ews")
include(":providers:carddav")
include(":providers:masked")
include(":feature:search")
include(":feature:library")
include(":feature:inbox")
include(":feature:thread")
include(":feature:accounts")
include(":feature:compose")
include(":feature:settings")

// Closed-source parts (Play services sign-in, ML Kit), used by the "play" build only. F-Droid deletes the folder.
if (file("proprietary/google").exists()) include(":proprietary:google")
