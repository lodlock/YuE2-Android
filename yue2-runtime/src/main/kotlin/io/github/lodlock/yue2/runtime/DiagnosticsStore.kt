package io.github.lodlock.yue2.runtime

import android.content.Context
import android.util.Log
import io.github.lodlock.yue2.core.diag.DiagEvent
import io.github.lodlock.yue2.core.diag.DiagLevel
import io.github.lodlock.yue2.core.diag.DiagPhase
import io.github.lodlock.yue2.core.diag.DiagSink
import io.github.lodlock.yue2.core.diag.Diagnostics
import io.github.lodlock.yue2.core.diag.FanOutSink
import io.github.lodlock.yue2.core.diag.Json
import io.github.lodlock.yue2.core.diag.MemorySink
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The on-device diagnostics log: one JSON-lines file per app session under
 * `files/diagnostics/`, flushed after every line so that a crash loses nothing that was logged
 * before it. Also mirrors every event to Logcat (tag `YuE2Diag`) and keeps the session in memory.
 */
public class DiagnosticsStore(context: Context, private val keepSessions: Int = 30) {
    public val dir: File = File(context.filesDir, "diagnostics").apply { mkdirs() }
    private val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }

    public val sessionId: String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-" + UUID.randomUUID().toString().take(4)
    public val sessionFile: File = File(dir, "session-$sessionId.jsonl")

    public val memory: MemorySink = MemorySink()

    private val fileSink = object : DiagSink {
        private val writer = OutputStreamWriter(FileOutputStream(sessionFile, true), Charsets.UTF_8)

        @Synchronized
        override fun write(event: DiagEvent) {
            writer.write(event.toJson())
            writer.write("\n")
            writer.flush()
        }
    }

    private val logcatSink = DiagSink { e ->
        val priority = when (e.level) {
            DiagLevel.DEBUG -> Log.DEBUG
            DiagLevel.INFO -> Log.INFO
            DiagLevel.WARN -> Log.WARN
            DiagLevel.ERROR -> Log.ERROR
        }
        Log.println(priority, "YuE2Diag", "[${e.step}/${e.phase}] ${e.message}${e.durationMs?.let { " (${it} ms)" } ?: ""} ${Json.write(e.data)}")
    }

    public val diagnostics: Diagnostics = Diagnostics(FanOutSink(listOf(fileSink, memory, logcatSink)), sessionId)

    /** What the last session looked like: did it end in the middle of a step? */
    public data class PreviousSession(val id: String, val events: Int, val unfinishedSteps: List<String>, val crashes: Int) {
        val endedCleanly: Boolean get() = unfinishedSteps.isEmpty() && crashes == 0
    }

    public fun sessionFiles(): List<File> =
        dir.listFiles { f -> f.name.startsWith("session-") && f.name.endsWith(".jsonl") }?.sortedBy { it.name } ?: emptyList()

    public fun previousSession(): PreviousSession? {
        val file = sessionFiles().lastOrNull { it != sessionFile } ?: return null
        val events = readEvents(file)
        return PreviousSession(
            id = file.name.removePrefix("session-").removeSuffix(".jsonl"),
            events = events.size,
            unfinishedSteps = Diagnostics.unfinishedSteps(events),
            crashes = events.count { it.step == "crash" },
        )
    }

    public fun readEvents(file: File): List<DiagEvent> = file.readLines().mapNotNull { line ->
        try {
            val o = JSONObject(line)
            DiagEvent(
                timeMillis = o.optLong("t"),
                seq = o.optLong("seq"),
                session = o.optString("session"),
                step = o.optString("step"),
                phase = DiagPhase.valueOf(o.optString("phase", "LOG")),
                level = DiagLevel.valueOf(o.optString("level", "INFO")),
                message = o.optString("msg"),
            )
        } catch (t: Throwable) {
            null // a line cut short by a crash
        }
    }

    /** Deletes the oldest session files beyond [keepSessions]. */
    public fun prune() {
        val files = sessionFiles()
        files.dropLast(keepSessions).forEach { it.delete() }
    }

    /**
     * Text to paste into a chat or an issue: the current session, preceded by the previous one
     * when it did not end cleanly, cut to [maxChars] from the start (the newest lines are kept).
     */
    public fun textForSharing(maxChars: Int = 150_000): String {
        val parts = ArrayList<String>()
        val prev = previousSession()
        if (prev != null && !prev.endedCleanly) {
            File(dir, "session-${prev.id}.jsonl").takeIf { it.exists() }?.let {
                parts += "# previous session ${prev.id} (did not end cleanly: unfinished=${prev.unfinishedSteps}, crashes=${prev.crashes})\n" + it.readText()
            }
        }
        parts += "# current session $sessionId\n" + sessionFile.readText()
        val text = parts.joinToString("\n")
        return if (text.length <= maxChars) text else "# (cut to the last $maxChars characters)\n" + text.takeLast(maxChars)
    }

    /** A zip of every kept session file plus [extraFiles] (name -> content). */
    public fun exportZip(extraFiles: Map<String, String> = emptyMap()): File {
        exportDir.listFiles()?.forEach { it.delete() }
        val zip = File(exportDir, "yue2-diagnostics-$sessionId.zip")
        ZipOutputStream(FileOutputStream(zip)).use { out ->
            for (f in sessionFiles()) {
                out.putNextEntry(ZipEntry("sessions/${f.name}"))
                f.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
            for ((name, content) in extraFiles) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return zip
    }

    /** Records an uncaught exception before the process dies, then lets the default handler run. */
    public fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                diagnostics.error("crash", "Uncaught ${error.javaClass.name} on ${thread.name}", Diagnostics.errorData(error))
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
