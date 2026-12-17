package com.postcog.yue2.runtime.engine

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.Process
import android.os.RemoteException
import android.util.Log
import com.postcog.yue2.core.audio.FlacEncoder
import com.postcog.yue2.core.engine.HeatGovernor
import com.postcog.yue2.core.engine.HeatMode
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hosts yue2.cpp in its own process (`:yue2engine`, declared in this library's manifest).
 *
 * yue2.cpp ends the process on some fatal paths (exit/abort), and a generation holds gigabytes;
 * running it here keeps the app alive when that happens and lets the memory go back to the system
 * when the job ends: the client unbinds, the service is destroyed, and this process ends itself.
 * One job at a time. The protocol is in [EngineProtocol].
 */
public class Yue2EngineService : Service() {
    private val busy = AtomicBoolean(false)
    @Volatile private var jobRan = false
    @Volatile private var transcribing = false

    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                EngineProtocol.MSG_GENERATE -> start(msg.data, msg.replyTo)
                EngineProtocol.MSG_TRANSCRIBE -> transcribe(msg.data, msg.replyTo)
                // The transcriber has no cancel point: end this process, which holds nothing worth keeping
                EngineProtocol.MSG_CANCEL -> if (transcribing) Process.killProcess(Process.myPid()) else if (NativeEngine.loadError == null) NativeEngine.nativeCancel()
                else -> super.handleMessage(msg)
            }
        }
    })

    private fun transcribe(data: Bundle, reply: Messenger?) {
        if (reply == null) return
        if (!busy.compareAndSet(false, true)) {
            send(reply, EngineProtocol.MSG_RESULT, EngineProtocol.KEY_RESULT,
                """{"ok":false,"stage":"service","error":"engine is busy with another job"}""")
            return
        }
        jobRan = true
        transcribing = true
        Thread({
            val result = try {
                NativeEngine.loadError?.let { err -> """{"ok":false,"stage":"load_library","error":${quote(err)}}""" }
                    ?: NativeEngine.nativeTranscribe(
                        data.getString(EngineProtocol.KEY_MODEL)!!,
                        data.getString(EngineProtocol.KEY_AUDIO)!!,
                        data.getString(EngineProtocol.KEY_OUT_BASE)!!,
                        data.getInt(EngineProtocol.KEY_THREADS),
                    ) { line -> send(reply, EngineProtocol.MSG_LINE, EngineProtocol.KEY_LINE, String(line, Charsets.UTF_8)) }
            } catch (t: Throwable) {
                """{"ok":false,"stage":"service","error":${quote("${t.javaClass.simpleName}: ${t.message}")}}"""
            }
            send(reply, EngineProtocol.MSG_RESULT, EngineProtocol.KEY_RESULT, result)
            busy.set(false)
        }, "yue2-transcriber").apply { priority = Thread.MAX_PRIORITY }.start()
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun start(data: Bundle, reply: Messenger?) {
        if (reply == null) return
        if (!busy.compareAndSet(false, true)) {
            send(reply, EngineProtocol.MSG_RESULT, EngineProtocol.KEY_RESULT,
                """{"ok":false,"stage":"service","error":"engine is busy with another job"}""")
            return
        }
        jobRan = true
        watchHeat(HeatMode.fromWire(data.getString(EngineProtocol.KEY_HEAT)))
        val splitLayer = data.getInt(EngineProtocol.KEY_SPLIT_LAYER, 0)
        pointDspAtAppLibraries(data.getString(EngineProtocol.KEY_POWER_MODE), if (splitLayer > 0) 2 else 1)
        Thread({
            val result = try {
                NativeEngine.loadError?.let { err ->
                    """{"ok":false,"stage":"load_library","error":${quote(err)}}"""
                } ?: NativeEngine.nativeGenerate(
                    data.getString(EngineProtocol.KEY_REQUEST)!!,
                    data.getString(EngineProtocol.KEY_MODEL)!!,
                    data.getString(EngineProtocol.KEY_VAE)!!,
                    data.getString(EngineProtocol.KEY_OUT_BASE)!!,
                    data.getInt(EngineProtocol.KEY_MAX_SEQ),
                    data.getInt(EngineProtocol.KEY_THREADS),
                    data.getString(EngineProtocol.KEY_DEVICE) ?: "auto",
                    splitLayer,
                    data.getInt(EngineProtocol.KEY_END_START, 0),
                    data.getInt(EngineProtocol.KEY_END_STOP, 0),
                    data.getInt(EngineProtocol.KEY_OUTRO_START, 0),
                    data.getString(EngineProtocol.KEY_OUTRO_REQUEST) ?: "",
                    data.getInt(EngineProtocol.KEY_OUTRO_FROM, 0),
                    data.getInt(EngineProtocol.KEY_REST, 0),
                ) { line -> send(reply, EngineProtocol.MSG_LINE, EngineProtocol.KEY_LINE, String(line, Charsets.UTF_8)) }
            } catch (t: Throwable) {
                """{"ok":false,"stage":"service","error":${quote("${t.javaClass.simpleName}: ${t.message}")}}"""
            }.let { r ->
                if (data.getBoolean(EngineProtocol.KEY_FLAC)) toFlac(r) { line -> send(reply, EngineProtocol.MSG_LINE, EngineProtocol.KEY_LINE, line) } else r
            }
            send(reply, EngineProtocol.MSG_RESULT, EngineProtocol.KEY_RESULT, result)
            busy.set(false)
        }, "yue2-engine").apply { priority = Thread.MAX_PRIORITY }.start()
    }

    /** Lets the engine rest between steps when Android says the phone is hot. The process ends with the job, and the listener with it. */
    private fun watchHeat(mode: HeatMode) {
        if (Build.VERSION.SDK_INT < 29 || NativeEngine.loadError != null) return
        val governor = HeatGovernor(mode)
        NativeEngine.nativeRest(0)
        // Called at once with the current status, then on every change
        getSystemService(PowerManager::class.java).addThermalStatusListener(mainExecutor) { status ->
            NativeEngine.nativeRest(governor.restPercent(status))
        }
    }

    /**
     * The NPU half of ggml-hexagon (libggml-htp-v<arch>.so) ships in this app's native library
     * folder, which the app's manifest keeps extracted on disk. The FastRPC loader on the DSP side
     * finds it through these variables; ggml-hexagon reads GGML_HEXAGON_LIBHTP_DIR first.
     * The power mode is read once, when ggml-hexagon starts; each job runs in a fresh process, so
     * setting it here before the job applies it to that job. ggml-hexagon logs the mode it used.
     * The session count (GGML_HEXAGON_DEVICES) is read at the same moment: 2 opens HTP1 next to
     * HTP0 for a job split across two sessions.
     */
    private fun pointDspAtAppLibraries(powerMode: String?, sessions: Int) {
        val dir = applicationInfo.nativeLibraryDir
        try {
            android.system.Os.setenv("GGML_HEXAGON_LIBHTP_DIR", dir, true)
            android.system.Os.setenv("ADSP_LIBRARY_PATH", dir, true)
            android.system.Os.setenv("GGML_HEXAGON_POWER_MODE", powerMode ?: "burst", true)
            android.system.Os.setenv("GGML_HEXAGON_DEVICES", sessions.toString(), true)
        } catch (e: Exception) {
            Log.w(TAG, "setenv failed: ${e.message}")
        }
    }

    /**
     * Lossless WAV-to-FLAC step for flac16/flac24 jobs, on the engine's worker thread. On success
     * the result's "audio" points at the .flac and the WAV is deleted. On failure the WAV is kept,
     * the result says so in "flac_error", and a [FLAC] line names the reason: never a silent
     * format change.
     */
    private fun toFlac(result: String, line: (String) -> Unit): String {
        val o = try { JSONObject(result) } catch (_: Exception) { return result }
        val wav = o.optString("audio", "").takeIf { o.optBoolean("ok") && it.endsWith(".wav") }?.let(::File) ?: return result
        val t0 = System.nanoTime()
        return try {
            val wavBytes = wav.length()
            val flac = FlacEncoder.convertWav(wav, deleteWav = true)
            val ms = (System.nanoTime() - t0) / 1_000_000
            line("[FLAC] wrote ${flac.name}: ${flac.length()} B from $wavBytes B WAV " +
                "(${"%.1f".format(100.0 * flac.length() / wavBytes.coerceAtLeast(1))}%) in $ms ms")
            o.put("audio", flac.absolutePath)
            o.put("flac", JSONObject().put("wav_bytes", wavBytes).put("flac_bytes", flac.length()).put("ms", ms))
            o.toString()
        } catch (t: Throwable) {
            line("[FLAC] FAILED, keeping the WAV: ${t.javaClass.simpleName}: ${t.message}")
            o.put("flac_error", "${t.javaClass.simpleName}: ${t.message}")
            o.toString()
        }
    }

    private fun send(to: Messenger, what: Int, key: String, value: String) {
        try {
            to.send(Message.obtain(null, what).apply { data = Bundle().apply { putString(key, value) } })
        } catch (e: RemoteException) {
            Log.w(TAG, "client gone: ${e.message}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (jobRan) {
            // Release everything ggml allocated; a new job starts in a fresh process.
            if (busy.get() && NativeEngine.loadError == null) NativeEngine.nativeCancel()
            Process.killProcess(Process.myPid())
        }
    }

    private companion object {
        const val TAG = "YuE2Engine"
        fun quote(s: String): String = buildString {
            append('"')
            for (c in s) when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c < ' ' -> append(String.format("\\u%04x", c.code))
                else -> append(c)
            }
            append('"')
        }
    }
}

/** Messages between [Yue2EngineClient] and [Yue2EngineService]. */
internal object EngineProtocol {
    const val MSG_GENERATE = 1
    const val MSG_CANCEL = 2
    const val MSG_TRANSCRIBE = 3
    const val MSG_LINE = 10
    const val MSG_RESULT = 11

    const val KEY_REQUEST = "request"
    const val KEY_MODEL = "model"
    const val KEY_VAE = "vae"
    const val KEY_AUDIO = "audio"
    const val KEY_OUT_BASE = "out_base"
    const val KEY_MAX_SEQ = "max_seq"
    const val KEY_THREADS = "cpu_threads"
    const val KEY_DEVICE = "device"
    const val KEY_POWER_MODE = "power_mode"
    const val KEY_FLAC = "flac"
    const val KEY_SPLIT_LAYER = "split_layer"
    const val KEY_END_START = "end_start"
    const val KEY_END_STOP = "end_stop"
    const val KEY_OUTRO_START = "outro_start"
    const val KEY_OUTRO_REQUEST = "outro_request"
    const val KEY_OUTRO_FROM = "outro_from"
    const val KEY_REST = "rest"
    const val KEY_HEAT = "heat"
    const val KEY_LINE = "line"
    const val KEY_RESULT = "result"
}
