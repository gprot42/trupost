package io.github.gprot42.trupost.core.common

/**
 * App-wide logger. Every message is passed through [Redactor] before reaching a sink,
 * so email addresses and credentials never land in logcat or crash reports.
 */
object MailLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    fun interface Sink {
        fun log(level: Level, tag: String, message: String, throwable: Throwable?)
    }

    @Volatile
    private var sinks: List<Sink> = emptyList()

    fun install(sink: Sink) {
        sinks = sinks + sink
    }

    fun d(tag: String, message: String) = emit(Level.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = emit(Level.INFO, tag, message, null)
    fun w(tag: String, message: String, t: Throwable? = null) = emit(Level.WARN, tag, message, t)
    fun e(tag: String, message: String, t: Throwable? = null) = emit(Level.ERROR, tag, message, t)

    private fun emit(level: Level, tag: String, message: String, t: Throwable?) {
        val current = sinks
        if (current.isEmpty()) return
        val safe = Redactor.redact(message)
        current.forEach { it.log(level, tag, safe, t) }
    }
}
