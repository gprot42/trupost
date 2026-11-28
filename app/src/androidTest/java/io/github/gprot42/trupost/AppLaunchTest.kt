package io.github.gprot42.trupost

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The whole app (Hilt graph, database, WorkManager, widget hook) starts and reaches the inbox without crashing. */
@RunWith(AndroidJUnit4::class)
class AppLaunchTest {
    @Test
    fun launchesToResumed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.recreate() // survives rotation / configuration change
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }
}
