package com.postcog.yue2.runtime.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.postcog.yue2.core.diag.Diagnostics
import com.postcog.yue2.core.engine.EngineLineRedactor
import com.postcog.yue2.core.engine.EndingPlan
import com.postcog.yue2.core.engine.EngineOptions
import com.postcog.yue2.core.engine.EngineProgress
import com.postcog.yue2.core.engine.EngineProgressParser
import com.postcog.yue2.core.engine.EngineRequest
import com.postcog.yue2.core.engine.EngineStage
import com.postcog.yue2.core.engine.EngineTimings
import com.postcog.yue2.core.engine.ComputeDevice
import com.postcog.yue2.core.engine.NpuMemoryCheck
import com.postcog.yue2.core.engine.NpuSessions
import com.postcog.yue2.core.engine.SongFault
import com.postcog.yue2.core.engine.SongFix
import com.postcog.yue2.core.protocol.SongRequest
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** What a finished job produced, as reported by the engine. */
public data class EngineResult(
    val ok: Boolean,
    val stage: String?,
    val error: String?,
    val audio: File?,
    val score: File?,
    val replay: File?,
    val seconds: Double,
    val truncated: Boolean,
    val scoreGenerated: Boolean,
    val raw: String,
    /** Device the engine ran on ("HTP0" for the Hexagon NPU, "CPU"); null when it failed before choosing. */
    val device: String? = null,
    /** Per-stage timings from the engine's own lines (see [EngineTimings]). */
    val timings: Map<String, Any?> = emptyMap(),
    val timingSummary: String = "",
    /** Set when a FLAC job's conversion failed; [audio] is then the WAV yue2.cpp wrote. */
    val flacError: String? = null,
    /** Seconds faded out at the end because the length cap cut the song ([truncated]). */
    val fadedSeconds: Double = 0.0,
    /** Where the song left its score; [faultsFixed] says whether those parts were drawn again. */
    val faults: List<SongFault> = emptyList(),
    val faultsFixed: Boolean = false,
    /** Seconds the engine rested because the phone was hot. */
    val restedSeconds: Double = 0.0,
) {
    public companion object {
        internal fun parse(json: String): EngineResult {
            val o = try { JSONObject(json) } catch (e: Exception) {
                return EngineResult(false, "result", "unreadable engine result", null, null, null, 0.0, false, false, json)
            }
            fun file(key: String) = o.optString(key, "").takeIf { it.isNotEmpty() }?.let(::File)
            return EngineResult(
                ok = o.optBoolean("ok"),
                stage = o.optString("stage", "").ifEmpty { null },
                error = o.optString("error", "").ifEmpty { null },
                audio = file("audio"), score = file("score"), replay = file("replay"),
                seconds = o.optDouble("seconds", 0.0),
                truncated = o.optBoolean("truncated"),
                scoreGenerated = o.optBoolean("score_generated"),
                raw = json,
                device = o.optString("device", "").ifEmpty { null },
                flacError = o.optString("flac_error", "").ifEmpty { null },
                fadedSeconds = o.optDouble("faded_s", 0.0),
                faults = o.optJSONArray("faults")?.let { f ->
                    (0 until f.length()).map { i -> f.getJSONObject(i).let { SongFault(it.getString("kind"), it.getDouble("at")) } }
                }.orEmpty(),
                faultsFixed = o.optBoolean("faults_fixed"),
                restedSeconds = o.optDouble("rested_s", 0.0),
            )
        }

        internal fun died(stage: String) = EngineResult(
            false, stage, "the engine process ended without a result (crash, out of memory, or killed by Android)",
            null, null, null, 0.0, false, false, "",
        )
    }
}

public interface EngineListener {
    public fun onProgress(progress: EngineProgress) {}
    /** Every engine stderr line, already redacted of song text. */
    public fun onLine(line: String) {}
    public fun onFinished(result: EngineResult)
}

/**
 * Runs one generation in [Yue2EngineService]'s process. All callbacks arrive on the main thread.
 * Every step goes to [diag]: bind, the request summary (sizes and hashes, never song text), each
 * engine line, progress stage changes, the result, or the engine process dying.
 */
public class Yue2EngineClient(private val context: Context, private val diag: Diagnostics) {
    private val main = Handler(Looper.getMainLooper())
    private var connection: ServiceConnection? = null
    private var service: Messenger? = null
    private var listener: EngineListener? = null
    private var lastStage: EngineStage? = null
    private var startedAt = 0L
    private var cancelRequested = false
    private var timings = EngineTimings()
    private var monitor = EngineMonitor(context)
    private val sampler = object : Runnable {
        override fun run() {
            if (connection == null) return
            try {
                diag.info("engine.sample", lastStage?.label ?: "starting", linkedMapOf<String, Any?>(
                    "stage" to lastStage?.name, "elapsed_ms" to System.currentTimeMillis() - startedAt) + monitor.sample())
            } catch (e: Exception) {
                diag.warn("engine.sample", "sample failed", mapOf("error" to e.toString()))
            }
            main.postDelayed(this, SAMPLE_MS)
        }
    }

    public val running: Boolean get() = connection != null

    public fun generate(
        request: SongRequest,
        options: EngineOptions,
        model: File,
        vae: File,
        outBase: File,
        listener: EngineListener,
        fix: SongFix? = null,
    ) {
        check(connection == null) { "a job is already running" }
        val maxSeq = EngineRequest.maxSeq(request, options)
        val json = EngineRequest.toJson(request, options)
        val ending = EndingPlan.of(request, options)
        outBase.parentFile?.mkdirs()
        this.listener = listener
        lastStage = null
        timings = EngineTimings()
        monitor = EngineMonitor(context)
        startedAt = System.currentTimeMillis()
        diag.info("engine.request", "job submitted", linkedMapOf(
            "cot" to request.cot.name.lowercase(), "seed" to request.seed,
            "style_chars" to request.style.length, "lyrics_chars" to request.lyrics.length,
            "abc_chars" to (request.abc?.length ?: 0), "abc_sha256" to request.abc?.let(::sha256),
            "duration_s" to options.durationSeconds, "steps" to options.steps, "format" to options.outputFormat, "cpu_threads" to options.cpuThreads, "device" to options.device.wire, "power_mode" to options.powerMode.wire, "npu_sessions" to options.npuSessions.wire,
            "end_with_score" to options.endWithScore, "faults" to options.faults.wire, "heat" to options.heat.wire, "fix" to fix?.let { if (it.newEnding) "new_ending" else "faults" }, "end_start_frame" to ending?.startFrame, "end_stop_frame" to ending?.stopFrame, "outro_start_frame" to ending?.outroStartFrame,
            "outro_from_frame" to ending?.outroFromFrame, "rest_frames" to ending?.restFrames, "section_checks" to (ending?.sections?.size ?: 0), "outro_abc_chars" to (ending?.outroRequest?.abc?.length ?: 0),
            "max_seq" to maxSeq, "kv_mb_est" to EngineRequest.kvMegabytes(maxSeq),
            "model" to model.name, "model_bytes" to model.length(), "vae" to vae.name, "vae_bytes" to vae.length(),
        ))
        var splitLayer = 0
        if (options.device != ComputeDevice.CPU) {
            val mem = NpuMemoryCheck.plan(request, options, model.length())
            val longest = if (mem.fits) null else NpuMemoryCheck.longestFittingSeconds(request, options, model.length())
            val data = mem.toMap() + ("longest_fitting_s" to longest)
            if (mem.fits) {
                splitLayer = mem.splitLayer
                diag.info("engine.preflight", if (mem.sessions == 2) "fits two NPU sessions" else "fits the NPU memory window", data)
            } else {
                // Refused rather than started: past the window ggml-hexagon cannot map the cache, and
                // falling back to the CPU would turn minutes into hours without being asked.
                val sessions = if (options.npuSessions == NpuSessions.ONE) " NPU sessions: Automatic allows a second session." else ""
                val hint = (if (longest != null && longest > 0) "Use $longest s or less, a smaller model (Q5_K_M), or Device: CPU only."
                else "Use a smaller model (Q5_K_M) or Device: CPU only.") + sessions
                diag.warn("engine.preflight", "over the NPU memory window; job not started", data)
                val refused = EngineResult(false, "preflight", "This song ${mem.describe()}. $hint",
                    null, null, null, 0.0, false, false, "")
                diag.error("engine.result", "generation failed", mapOf("ok" to false, "stage" to "preflight"))
                this.listener = null
                main.post { listener.onFinished(refused) }
                return
            }
        }
        run(EngineProtocol.MSG_GENERATE, Bundle().apply {
            putString(EngineProtocol.KEY_REQUEST, json)
            putString(EngineProtocol.KEY_MODEL, model.absolutePath)
            putString(EngineProtocol.KEY_VAE, vae.absolutePath)
            putString(EngineProtocol.KEY_OUT_BASE, outBase.absolutePath)
            putInt(EngineProtocol.KEY_MAX_SEQ, maxSeq)
            putInt(EngineProtocol.KEY_THREADS, options.cpuThreads)
            putString(EngineProtocol.KEY_DEVICE, options.device.wire)
            putString(EngineProtocol.KEY_POWER_MODE, options.powerMode.wire)
            putBoolean(EngineProtocol.KEY_FLAC, EngineRequest.flacOutput(options))
            putInt(EngineProtocol.KEY_SPLIT_LAYER, splitLayer)
            putInt(EngineProtocol.KEY_END_START, ending?.startFrame ?: 0)
            putInt(EngineProtocol.KEY_END_STOP, ending?.stopFrame ?: 0)
            putInt(EngineProtocol.KEY_OUTRO_START, ending?.outroStartFrame ?: 0)
            putString(EngineProtocol.KEY_OUTRO_REQUEST, ending?.redrawJson(options, fix) ?: "")
            putInt(EngineProtocol.KEY_OUTRO_FROM, ending?.outroFromFrame ?: 0)
            putInt(EngineProtocol.KEY_REST, ending?.restFrames ?: 0)
            putString(EngineProtocol.KEY_HEAT, options.heat.wire)
        })
    }

    /**
     * Writes the ABC score of a recording (WAV or MP3) to [out], on the CPU. [sheetSage] needs MERT beside
     * it. The result holds the score file and the recording's length.
     */
    public fun transcribe(audio: File, sheetSage: File, out: File, cpuThreads: Int, listener: EngineListener) {
        check(connection == null) { "a job is already running" }
        out.parentFile?.mkdirs()
        this.listener = listener
        lastStage = null
        timings = EngineTimings()
        monitor = EngineMonitor(context)
        startedAt = System.currentTimeMillis()
        diag.info("engine.transcribe", "job submitted", linkedMapOf(
            "audio_bytes" to audio.length(), "audio_ext" to audio.extension, "cpu_threads" to cpuThreads, "model" to sheetSage.name))
        run(EngineProtocol.MSG_TRANSCRIBE, Bundle().apply {
            putString(EngineProtocol.KEY_MODEL, sheetSage.absolutePath)
            putString(EngineProtocol.KEY_AUDIO, audio.absolutePath)
            putString(EngineProtocol.KEY_OUT_BASE, out.absolutePath)
            putInt(EngineProtocol.KEY_THREADS, cpuThreads)
        })
    }

    /** Starts the engine process and gives it one job. */
    private fun run(message: Int, job: Bundle) {
        cancelRequested = false
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                diag.info("engine.bind", "engine process connected")
                monitor.sample() // primes the CPU counter
                main.postDelayed(sampler, SAMPLE_MS)
                val m = Messenger(binder).also { service = it }
                m.send(Message.obtain(null, message).apply {
                    replyTo = Messenger(incoming)
                    data = job
                })
            }

            override fun onServiceDisconnected(name: ComponentName) = engineDied()
            override fun onBindingDied(name: ComponentName) = engineDied()
            override fun onNullBinding(name: ComponentName) = finish(EngineResult.died("bind"))
        }
        connection = conn
        val bound = context.bindService(Intent(context, Yue2EngineService::class.java), conn, Context.BIND_AUTO_CREATE)
        diag.info("engine.bind", if (bound) "binding engine process" else "bindService refused", mapOf("bound" to bound))
        if (!bound) finish(EngineResult(false, "bind", "Android refused to start the engine service", null, null, null, 0.0, false, false, ""))
    }

    public fun cancel() {
        cancelRequested = true
        diag.info("engine.cancel", "cancel requested", mapOf("stage" to lastStage?.name))
        try { service?.send(Message.obtain(null, EngineProtocol.MSG_CANCEL)) } catch (_: Exception) {}
    }

    private val incoming = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                EngineProtocol.MSG_LINE -> onLine(msg.data.getString(EngineProtocol.KEY_LINE).orEmpty())
                EngineProtocol.MSG_RESULT -> finish(EngineResult.parse(msg.data.getString(EngineProtocol.KEY_RESULT).orEmpty()))
            }
        }
    }

    private fun onLine(raw: String) {
        val line = EngineLineRedactor.redact(raw)
        diag.debug("engine.line", line)
        timings.add(line)
        listener?.onLine(line)
        when {
            line.startsWith("[Placement]") -> diag.info("engine.placement", line)
            line.startsWith("[Checkpoint]") -> diag.info("engine.checkpoint", line)
            line.startsWith("[Ending]") -> diag.info("engine.ending", line)
            line.startsWith("[FLAC] FAILED") -> diag.warn("engine.flac", line)
            line.startsWith("[FLAC]") -> diag.info("engine.flac", line)
            line.startsWith("[Engine] FALLBACK") -> diag.warn("engine.fallback", line)
            line.startsWith("[Engine] device") || line.startsWith("[Engine] NPU required") ||
                line.startsWith("ggml-hex:") -> diag.info("engine.device", line)
        }
        val p = EngineProgressParser.parse(line) ?: return
        if (p.stage != lastStage) {
            diag.info("engine.stage", p.stage.label, mapOf("stage" to p.stage.name,
                "elapsed_ms" to System.currentTimeMillis() - startedAt))
            lastStage = p.stage
        }
        if (p.problem) diag.warn("engine.problem", line)
        listener?.onProgress(p)
    }

    private fun engineDied() {
        if (connection == null) return
        if (cancelRequested) diag.info("engine.died", "engine process ended after a cancel")
        else diag.error("engine.died", "engine process ended mid-job", mapOf("last_stage" to lastStage?.name,
            "elapsed_ms" to System.currentTimeMillis() - startedAt))
        finish(if (cancelRequested) EngineResult(false, "cancelled", "cancelled", null, null, null, 0.0, false, false, "")
        else EngineResult.died(lastStage?.name?.lowercase() ?: "start"))
    }

    private fun finish(raw: EngineResult) {
        val conn = connection ?: return
        main.removeCallbacks(sampler)
        runCatching { diag.info("engine.sample", "final", linkedMapOf<String, Any?>("stage" to lastStage?.name) + monitor.sample()) }
        connection = null
        val result = raw.copy(timings = timings.toMap(), timingSummary = timings.summary())
        diag.info("engine.timing", "stage timings", result.timings)
        service = null
        try { context.unbindService(conn) } catch (_: Exception) {}
        val data = linkedMapOf<String, Any?>("ok" to result.ok, "elapsed_ms" to System.currentTimeMillis() - startedAt,
            "device" to result.device, "audio_seconds" to result.seconds, "truncated" to result.truncated, "faded_s" to result.fadedSeconds, "score_generated" to result.scoreGenerated,
            "audio_bytes" to result.audio?.length(), "audio_ext" to result.audio?.extension, "flac_error" to result.flacError, "faults" to result.faults.map { "${it.kind}@${it.seconds}" }, "faults_fixed" to result.faultsFixed, "rested_s" to result.restedSeconds, "stage" to result.stage, "error" to result.error)
        if (result.ok) diag.info("engine.result", "generation finished", data)
        else diag.error("engine.result", "generation failed", data)
        val l = listener
        listener = null
        main.post { l?.onFinished(result) }
    }

    private companion object {
        const val SAMPLE_MS = 30_000L
        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
