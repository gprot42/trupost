package io.github.gprot42.trupost.core.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTimerTest {
    private var now = 0L
    private val timer = AppLockTimer(timeoutMs = 60_000) { now }

    @Test
    fun `off means never locked`() = assertFalse(AppLockTimer { 0 }.shouldLock(enabled = false))

    @Test
    fun `cold start locks`() = assertTrue(timer.shouldLock(enabled = true))

    @Test
    fun `short trips away stay unlocked, long ones lock`() {
        timer.onUnlocked()
        timer.onBackground(); now += 30_000
        assertFalse(timer.shouldLock(true))
        timer.onBackground(); now += 61_000
        assertTrue(timer.shouldLock(true))
        // Still locked until unlocked again, however often we check.
        assertTrue(timer.shouldLock(true))
        timer.onUnlocked()
        assertFalse(timer.shouldLock(true))
    }
}
