import com.android.build.api.dsl.CommonExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/**
 * Robolectric + Roborazzi screenshot tests for Compose UI.
 * `./gradlew recordRoborazziDebug` writes reference images to src/test/screenshots;
 * a plain `test` run only renders them (catches crashes) without comparing pixels.
 */
class ScreenshotTestsConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("io.github.takahirom.roborazzi")

        (extensions.getByName("android") as CommonExtension<*, *, *, *, *, *>).apply {
            testOptions.unitTests.isIncludeAndroidResources = true
        }
        extensions.configure<io.github.takahirom.roborazzi.RoborazziExtension>("roborazzi") {
            outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
        }

        dependencies {
            add("testImplementation", libs.lib("roborazzi"))
            add("testImplementation", libs.lib("roborazzi-compose"))
            add("testImplementation", libs.lib("robolectric"))
            add("testImplementation", libs.lib("androidx-test-ext-junit"))
            add("testImplementation", libs.lib("androidx-compose-ui-test-junit4"))
            add("debugImplementation", libs.lib("androidx-compose-ui-test-manifest"))
        }
    }
}
