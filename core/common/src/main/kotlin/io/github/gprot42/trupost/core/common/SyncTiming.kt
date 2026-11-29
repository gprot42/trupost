package io.github.gprot42.trupost.core.common

import java.util.concurrent.atomic.AtomicLong

/**
 * How long each step of checking for mail takes, logged under [TAG] in every build (release too): durations and
 * counts only, never addresses or content. Read with `adb logcat -s SyncTiming`.
 */
object SyncTiming {
    const val TAG = "SyncTiming"

    /** When the last "check now" was asked for, so the worker can say how long it waited to start. */
    val requestedAt = AtomicLong(0)

    inline fun <T> measure(step: String, detail: (T) -> String = { "" }, block: () -> T): T {
        val start = System.nanoTime()
        val result = block()
        val ms = (System.nanoTime() - start) / NANOS_PER_MS
        val extra = detail(result).let { if (it.isEmpty()) "" else " $it" }
        MailLog.i(TAG, "$step ${ms}ms$extra")
        return result
    }

    fun note(message: String) = MailLog.i(TAG, message)

    const val NANOS_PER_MS = 1_000_000L
}
