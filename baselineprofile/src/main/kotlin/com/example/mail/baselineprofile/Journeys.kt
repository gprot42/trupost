package com.example.mail.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until

/** Release builds have no ".debug" suffix. */
const val PACKAGE = "com.example.mail"

/** Opens the demo mailbox if there's no account yet, so every run sees the same inbox. */
fun MacrobenchmarkScope.ensureInbox() {
    device.wait(Until.hasObject(By.text("Inbox")), 5_000)
    val demo = device.findObject(By.textContains("demo"))
    if (demo != null && device.findObject(By.textContains("Northwind")) == null) {
        demo.click()
        device.wait(Until.hasObject(By.textContains("Northwind")), 5_000)
    }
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
