package io.github.lodlock.yue2.core.diag

import java.util.concurrent.atomic.AtomicLong

public enum class DiagLevel { DEBUG, INFO, WARN, ERROR }

/** What happened to a step: a plain log line, its start, or how it ended. */
public enum class DiagPhase { LOG, START, OK, FAIL }

/**
 * One line of the diagnostics log. Every event is self-contained JSON (one per line), so a log
 * cut short by a crash is still readable up to its last line.
 */
public data class DiagEvent(
    val timeMillis: Long,
    val seq: Long,
    val session: String,
    val step: String,
    val phase: DiagPhase,
    val level: DiagLevel,
    val message: String,
    val data: Map<String, Any?> = emptyMap(),
    val durationMs: Long? = null,
) {
    public fun toJson(): String = Json.write(
        linkedMapOf(
            "t" to timeMillis,
            "seq" to seq,
            "session" to session,
            "step" to step,
            "phase" to phase,
            "level" to level,
            "msg" to message,
            "ms" to durationMs,
            "data" to data,
        ).filterValues { it != null },
    )
}

public fun interface DiagSink {
    public fun write(event: DiagEvent)
}

/** Keeps events in memory: for tests and for showing the current session in the UI. */
public class MemorySink(private val capacity: Int = 2000) : DiagSink {
    private val events = ArrayDeque<DiagEvent>()

    @Synchronized
    override fun write(event: DiagEvent) {
        if (events.size == capacity) events.removeFirst()
        events.addLast(event)
    }

    @Synchronized
    public fun snapshot(): List<DiagEvent> = events.toList()
}

public class FanOutSink(private val sinks: List<DiagSink>) : DiagSink {
    override fun write(event: DiagEvent) {
        for (s in sinks) runCatching { s.write(event) }
    }
}

/** Collects extra fields while a step runs; they are logged with the step's OK line. */
public class StepScope internal constructor() {
    internal val fields = LinkedHashMap<String, Any?>()

    public fun put(key: String, value: Any?) {
        fields[key] = value
    }
}

/**
 * The diagnostics logger. Use [step] around every unit of work: it writes a START line before
 * the work (so a native crash still shows where it happened), then an OK line with the duration
 * and results, or a FAIL line with the error, which is rethrown.
 */
public class Diagnostics(
    private val sink: DiagSink,
    public val session: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val seq = AtomicLong(0)

    public fun log(level: DiagLevel, step: String, message: String, data: Map<String, Any?> = emptyMap()) {
        emit(step, DiagPhase.LOG, level, message, data, null)
    }

    public fun debug(step: String, message: String, data: Map<String, Any?> = emptyMap()): Unit = log(DiagLevel.DEBUG, step, message, data)
    public fun info(step: String, message: String, data: Map<String, Any?> = emptyMap()): Unit = log(DiagLevel.INFO, step, message, data)
    public fun warn(step: String, message: String, data: Map<String, Any?> = emptyMap()): Unit = log(DiagLevel.WARN, step, message, data)
    public fun error(step: String, message: String, data: Map<String, Any?> = emptyMap()): Unit = log(DiagLevel.ERROR, step, message, data)

    public fun <T> step(step: String, data: Map<String, Any?> = emptyMap(), block: StepScope.() -> T): T {
        val started = clock()
        emit(step, DiagPhase.START, DiagLevel.INFO, "start", data, null)
        val scope = StepScope()
        try {
            val result = scope.block()
            emit(step, DiagPhase.OK, DiagLevel.INFO, "ok", scope.fields, clock() - started)
            return result
        } catch (t: Throwable) {
            emit(step, DiagPhase.FAIL, DiagLevel.ERROR, t.message ?: t.javaClass.simpleName, scope.fields + errorData(t), clock() - started)
            throw t
        }
    }

    private fun emit(step: String, phase: DiagPhase, level: DiagLevel, message: String, data: Map<String, Any?>, ms: Long?) {
        sink.write(DiagEvent(clock(), seq.incrementAndGet(), session, step, phase, level, message, data, ms))
    }

    public companion object {
        public fun errorData(t: Throwable): Map<String, Any?> = linkedMapOf(
            "error" to t.javaClass.name,
            "error_message" to t.message,
            "stack" to t.stackTrace.take(8).map { it.toString() },
            "cause" to t.cause?.let { "${it.javaClass.name}: ${it.message}" },
        )

        /**
         * Finds steps that started but never ended, e.g. because the process died in native code.
         * Returns their names in order.
         */
        public fun unfinishedSteps(events: List<DiagEvent>): List<String> {
            val open = ArrayList<String>()
            for (e in events.sortedBy { it.seq }) {
                when (e.phase) {
                    DiagPhase.START -> open.add(e.step)
                    DiagPhase.OK, DiagPhase.FAIL -> open.lastIndexOf(e.step).takeIf { it >= 0 }?.let { open.removeAt(it) }
                    DiagPhase.LOG -> Unit
                }
            }
            return open
        }
    }
}
