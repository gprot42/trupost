package io.github.gprot42.trupost.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until

/** Release builds have no ".debug" suffix. */
const val PACKAGE = "io.github.gprot42.trupost"

/**
 * Loads the demo mailbox if there's no account yet, so every run sees the same inbox. First run offers real accounts
 * only, so the demo is loaded from Settings → About.
 */
fun MacrobenchmarkScope.ensureInbox() {
    device.wait(Until.hasObject(By.desc("Settings")), 5_000)
    if (device.findObject(By.textContains("Northwind")) != null) return
    device.findObject(By.desc("Settings"))?.click()
    device.wait(Until.hasObject(By.text("About")), 5_000)
    device.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(By.text("About")))
    device.findObject(By.text("About"))?.click()
    device.wait(Until.findObject(By.text("Load a demo mailbox")), 5_000)?.click()
    device.pressBack()
    device.pressBack()
    device.wait(Until.hasObject(By.textContains("Northwind")), 5_000)
}

/** The things people do most: scroll the inbox, open a conversation, go back. */
fun MacrobenchmarkScope.readMail() {
    device.wait(Until.hasObject(By.textContains("Northwind")), 5_000)
    runCatching {
        device.findObject(By.scrollable(true))?.let { list ->
            list.setGestureMargin(device.displayWidth / 5)
            list.fling(Direction.DOWN)
            device.waitForIdle()
            list.fling(Direction.UP)
            device.waitForIdle()
        }
    }
    // The list may recompose between finding a row and tapping it; try again if so.
    for (attempt in 1..3) {
        try {
            device.wait(Until.findObject(By.text("Your order has shipped")), 5_000)?.click()
            if (device.wait(Until.hasObject(By.desc("Reply all")), 5_000)) break
        } catch (_: StaleObjectException) {
            device.waitForIdle()
        }
    }
    device.pressBack()
    device.waitForIdle()
}
