package com.postcog.yue2.runtime.studio

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import com.postcog.yue2.core.diag.Diagnostics
import com.postcog.yue2.core.engine.EngineOptions
import com.postcog.yue2.core.engine.EngineProgress
import com.postcog.yue2.core.engine.CoolDown
import com.postcog.yue2.core.engine.HeatMode
import com.postcog.yue2.core.engine.SongFix
import com.postcog.yue2.core.models.ModelAsset
import com.postcog.yue2.core.models.ModelManifest
import com.postcog.yue2.core.protocol.SongRequest
import com.postcog.yue2.runtime.engine.EngineListener
import com.postcog.yue2.runtime.engine.EngineResult
import com.postcog.yue2.runtime.engine.RecordingDecoder
import com.postcog.yue2.runtime.engine.Yue2EngineClient
import com.postcog.yue2.runtime.library.SongLibrary
import com.postcog.yue2.runtime.models.ModelInstaller
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * YuE2 on a phone, for any host app: models (download, import, verify), songs (start, queue, pause, continue, cancel),
 * scores from recordings, and the song library, with heat handling and checkpoints. Lives as long as the host's
 * process, so a job outlives any screen. Listeners are called on the main thread. The host supplies storage, keeps the
 * process alive in the background and may hold jobs back ([Yue2Host]). [snapshot] is the state in plain data.
 * API version: [Yue2Api.VERSION].
 */
class Yue2Studio(private val app: Context, private val diag: Diagnostics, private val host: Yue2Host) {
    val installer = ModelInstaller(File(host.storageDir, "models"), diag)
    val outputs = File(host.storageDir, "outputs").apply { mkdirs() }
    val library = SongLibrary(outputs)
    private val engine = Yue2EngineClient(app, diag)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()

    data class Transfer(val label: String, val phase: String, val done: Long, val total: Long, val error: String? = null, val finished: Boolean = false)
    data class Generation(
        val stage: String, val fraction: Double?, val startedAt: Long, val lines: List<String>,
        val result: EngineResult? = null,
        /** A recording being written down as a score, not a song being made. */
        val transcription: Boolean = false,
        /** What the engine last said about resting because of heat, or null at full speed. */
        val heat: String? = null,
        /** A song that can be paused: not a speed test or a transcription. */
        val pausable: Boolean = false,
        /** The user asked for a pause; with a result, whether the song is paused now. */
        val paused: Boolean = false,
    )

    @Volatile var transfer: Transfer? = null
        private set
    @Volatile private var transferCancel = false
    var generation: Generation? = null
        private set

    val transferRunning get() = transfer?.finished == false
    /** A recording is being decoded, before the engine starts. */
    @Volatile private var decoding = false
    @Volatile private var decodeCancel = false
    val generationRunning get() = engine.running || decoding

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private var notifyPosted = false
    private fun changed() {
        if (notifyPosted) return
        notifyPosted = true
        main.postDelayed({ notifyPosted = false; listeners.toList().forEach { it() }; keepAlive() }, 250)
    }

    // ---- Models ----------------------------------------------------------------------------

    private fun runTransfer(label: String, block: (ModelInstaller.Progress, ModelInstaller.Cancel) -> String) {
        if (transferRunning) return
        transferCancel = false
        transfer = Transfer(label, "starting", 0, -1)
        keepAlive()
        changed()
        io.execute {
            transfer = try {
                val msg = block(
                    { phase, done, total -> transfer = Transfer(label, if (phase == ModelInstaller.Phase.HASH) "checking SHA-256" else "copying", done, total); changed() },
                    { transferCancel },
                )
                Transfer(label, msg, 0, -1, finished = true)
            } catch (e: ModelInstaller.Cancelled) {
                Transfer(label, "cancelled (a download resumes where it stopped)", 0, -1, finished = true)
            } catch (e: Exception) {
                Transfer(label, "failed", 0, -1, error = e.message ?: e.javaClass.simpleName, finished = true)
            }
            main.post { changed(); keepAlive() }
        }
    }

    fun download(asset: ModelAsset) = runTransfer("Download ${asset.fileName}") { p, c ->
        installer.download(asset, progress = p, cancel = c); "installed and verified"
    }

    fun verify(asset: ModelAsset) = runTransfer("Verify ${asset.fileName}") { p, c ->
        installer.verify(asset, p, c); "verified"
    }

    fun import(uri: Uri) = runTransfer("Import file") { p, c ->
        val size = app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
        val asset = app.contentResolver.openInputStream(uri)!!.use { installer.import(it, size, p, c) }
        "imported ${asset.fileName}, verified"
    }

    fun cancelTransfer() {
        diag.info("model.cancel", "transfer cancel requested", mapOf("label" to transfer?.label))
        transferCancel = true
    }

    fun delete(asset: ModelAsset) {
        if (transferRunning || generationRunning) return
        installer.delete(asset)
        changed()
    }

    // ---- Generation ------------------------------------------------------------------------

    fun generate(request: SongRequest, options: EngineOptions, backbone: ModelAsset, vae: ModelAsset, speedTest: Boolean = false,
                 fix: SongFix? = null, versionOf: String? = null, resume: String? = null): String? {
        if (generationRunning) return "a song is already being generated"
        host.admit(Yue2JobKind.SONG)?.let { return it }
        if (transferRunning) return "wait for the model transfer to finish"
        if (!installer.installed(backbone)) return "${backbone.fileName} is not installed and verified"
        if (!installer.installed(vae)) return "${vae.fileName} is not installed and verified"
        val stamp = resume ?: library.newId()
        if (!speedTest) try {
            library.openJob(stamp, SongLibrary.Job(request, options, backbone.id, fix, versionOf))
        } catch (e: Exception) {
            return "the song's folder cannot be written (${e.javaClass.simpleName})"
        }
        val outBase = File(File(outputs, stamp), "song")
        val started = SystemClock.elapsedRealtime()
        generation = Generation("starting", null, started, emptyList(), pausable = !speedTest)
        keepAlive()
        changed()
        engine.generate(request, options, installer.file(backbone), installer.file(vae), outBase, object : EngineListener {
            override fun onProgress(progress: EngineProgress) {
                generation = generation?.copy(stage = progress.stage.label, fraction = progress.fraction)
                changed()
            }

            override fun onLine(line: String) {
                generation = generation?.let {
                    val heat = if (line.startsWith("[Heat]")) line.removePrefix("[Heat] ").trim().takeUnless { l -> "full speed" in l } else it.heat
                    it.copy(lines = (it.lines + line).takeLast(12), heat = heat)
                }
                changed()
            }

            override fun onFinished(result: EngineResult) {
                val paused = generation?.paused == true && result.stage == "cancelled"
                generation = generation?.copy(stage = if (result.ok) "done" else "failed", result = result, paused = paused)
                if (paused) queueHeld = true
                main.post { checkQueue() }
                try {
                    if (result.ok) library.record(stamp, SongLibrary.Info(
                        title = if (speedTest) "Speed test" else (if (fix == null) "" else if (fix.newEnding) "New ending: " else "Fixed: ") + request.style.trim().take(48), seconds = result.seconds,
                        backbone = backbone.fileName, device = result.device.orEmpty(), steps = options.steps,
                        endedItself = !result.truncated, speedTest = speedTest,
                        faults = result.faults, faultsFixed = result.faultsFixed, versionOf = versionOf,
                        scoreGenerated = result.scoreGenerated, madeInSeconds = (SystemClock.elapsedRealtime() - started) / 1000.0,
                        restedSeconds = result.restedSeconds,
                    ))
                    // Anything else that stopped with a checkpoint stays as an unfinished song
                    if (result.ok || speedTest || result.stage == "nothing_to_fix" || !(paused || library.hasCheckpoint(stamp))) library.closeJob(stamp)
                } catch (e: Exception) {
                    diag.warn("library.record", "could not write the song's details", mapOf("id" to stamp, "error" to e.javaClass.simpleName))
                }
                changed()
                if (result.ok) Thread({
                    embedRecipe(stamp)
                    keepAlive()
                }, "yue2-tags").start() else keepAlive()
            }
        }, fix)
        return null
    }

    // ---- Queue ------------------------------------------------------------------------------

    /** Set by a pause, so the next song does not start while the user needs the phone. */
    @Volatile var queueHeld = false
        private set
    /** Why the host holds the next queued song back ([Yue2Host.admit]), or null. */
    @Volatile var queueHostWait: String? = null
        private set
    /** Why the last queued song could not start, or null. */
    var queueNote: String? = null
        private set
    private val queueTick = Runnable { checkQueue() }

    /** Songs in the queue waiting to start, and not held. */
    val waiting get() = !queueHeld && library.queued().isNotEmpty()
    /** The keep-alive service stays while anything runs or waits. */
    val keepAlive get() = busy || waiting

    /** Android's thermal status (0 none) and the battery temperature in °C (NaN when unknown). */
    fun heatNow(): Pair<Int, Double> {
        val status = if (android.os.Build.VERSION.SDK_INT >= 29) app.getSystemService(android.os.PowerManager::class.java).currentThermalStatus else 0
        val battery = app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 } ?: Double.NaN
        return status to battery
    }

    /** Puts a song in the queue; it starts when no other job runs and the phone is cool ([CoolDown]). */
    fun enqueue(request: SongRequest, options: EngineOptions, backbone: ModelAsset, fix: SongFix? = null, versionOf: String? = null): String? {
        if (!installer.installed(backbone)) return "${backbone.fileName} is not installed and verified"
        if (!installer.installed(ModelManifest.VAE_F32)) return "${ModelManifest.VAE_F32.fileName} is not installed and verified"
        val id = try {
            library.newId().also { library.openJob(it, SongLibrary.Job(request, options, backbone.id, fix, versionOf), queued = true) }
        } catch (e: Exception) {
            return "the song's folder cannot be written (${e.javaClass.simpleName})"
        }
        diag.info("queue.add", "song queued", mapOf("id" to id, "queued" to library.queued().size, "fix" to (fix != null)))
        queueHeld = false
        queueNote = null
        keepAlive()
        checkQueue()
        changed()
        return null
    }

    fun removeQueued(id: String) {
        library.closeJob(id)
        diag.info("queue.remove", "song taken out of the queue", mapOf("id" to id))
        changed()
        keepAlive()
    }

    /** Lets the queue go on after a pause, or holds it. */
    fun holdQueue(hold: Boolean) {
        queueHeld = hold
        if (!hold) { queueNote = null; keepAlive(); checkQueue() }
        changed()
        keepAlive()
    }

    /**
     * Starts the next queued song when nothing runs and the phone is cool, or [now] at once whatever the heat; looks again every
     * 30 s while songs wait.
     */
    fun checkQueue(now: String? = null) {
        main.removeCallbacks(queueTick)
        val queue = library.queued()
        if (queue.isEmpty()) return
        val (status, battery) = heatNow()
        val ready = !busy && (now != null || (!queueHeld && CoolDown.cool(status, battery)))
        val hostWait = if (ready) host.admit(Yue2JobKind.SONG) else null
        if (hostWait != queueHostWait) { queueHostWait = hostWait; changed() }
        if (ready && hostWait == null) {
            val (id, job) = queue.firstOrNull { it.first == now } ?: queue.first()
            diag.info("queue.start", if (now != null) "queued song started by hand" else "the phone is cool: next queued song",
                mapOf("id" to id, "thermal_status" to status, "battery_c" to battery, "left" to queue.size - 1))
            val model = ModelManifest.BACKBONES.firstOrNull { it.id == job.backbone }
            val err = if (model == null) "its model is unknown" else
                generate(job.request, job.options, model, ModelManifest.VAE_F32, fix = job.fix, versionOf = job.versionOf, resume = id)
            if (err != null) {
                // Not a loop of failures: the queue waits for the user
                queueHeld = true
                queueNote = err
                diag.warn("queue.start", "queued song did not start", mapOf("id" to id, "reason" to err))
            } else {
                queueHeld = false
            }
            changed()
        }
        if (library.queued().isNotEmpty()) main.postDelayed(queueTick, 30_000)
    }

    /** Goes on with an unfinished song from its last checkpoint, under today's [heat] setting. */
    fun resume(id: String, heat: HeatMode): String? {
        val song = library.unfinished().firstOrNull { it.id == id } ?: return "this song can no longer be continued"
        queueHeld = false
        val model = ModelManifest.BACKBONES.firstOrNull { it.id == song.job.backbone } ?: return "its model is unknown"
        diag.info("library.resume", "continuing an unfinished song", mapOf("id" to id, "music_s" to song.musicSeconds,
            "music_done" to song.musicDone, "sound_steps" to song.soundSteps))
        return generate(song.job.request, song.job.options.copy(heat = heat), model, ModelManifest.VAE_F32,
            fix = song.job.fix, versionOf = song.job.versionOf, resume = id)
    }

    /** Puts what the song was made from into its audio file ([SongLibrary.embed]); takes a moment for a large file. */
    fun embedRecipe(id: String) {
        try {
            if (library.embed(id)) diag.info("library.tags", "the song's inputs were written into its file", mapOf("id" to id))
        } catch (e: Exception) {
            diag.warn("library.tags", "could not write the song's inputs into its file", mapOf("id" to id, "error" to e.javaClass.simpleName))
        }
    }

    /**
     * Stops the song after the step it is in and frees its memory and the NPU; [resume] goes on with it. In its
     * last moments, when no step is left to stop at, the song finishes instead.
     */
    fun pauseGeneration() {
        val g = generation?.takeIf { it.pausable && !it.paused && engine.running } ?: return
        generation = g.copy(paused = true)
        diag.info("engine.pause", "pause requested", mapOf("stage" to g.stage))
        engine.cancel()
        changed()
    }

    fun cancelGeneration() {
        decodeCancel = true
        if (engine.running) engine.cancel()
    }

    // ---- Scores from recordings ------------------------------------------------------------

    /**
     * Writes the ABC score of a recording with the SheetSage2 transcriber. The score is kept in the
     * outputs folder under scores/. Returns why it did not start, or null.
     */
    fun transcribe(recording: Uri, cpuThreads: Int): String? {
        if (generationRunning) return "another job is already running"
        host.admit(Yue2JobKind.SCORE_FROM_RECORDING)?.let { return it }
        if (transferRunning) return "wait for the model transfer to finish"
        ModelManifest.TRANSCRIBER.firstOrNull { !installer.installed(it) }
            ?.let { return "${it.fileName} is not installed and verified (section 3)" }
        decoding = true
        decodeCancel = false
        generation = Generation("Reading the recording", null, SystemClock.elapsedRealtime(), emptyList(), transcription = true)
        keepAlive()
        changed()
        val wav = File(app.cacheDir, "recording.wav")
        val out = File(File(outputs, "scores"), SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".abc")
        io.execute {
            val error = try {
                diag.step("transcribe.decode") { put("seconds", RecordingDecoder.toWav(app, recording, wav) { decodeCancel }) }
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            main.post {
                decoding = false
                if (error != null || decodeCancel) {
                    wav.delete()
                    transcriptionDone(EngineResult(false, if (decodeCancel) "cancelled" else "recording", error ?: "cancelled",
                        null, null, null, 0.0, false, false, ""))
                } else {
                    engine.transcribe(wav, installer.file(ModelManifest.SHEETSAGE2_Q8_0), out, cpuThreads, transcriptionListener(wav))
                }
            }
        }
        return null
    }

    private fun transcriptionListener(wav: File) = object : EngineListener {
        override fun onProgress(progress: EngineProgress) {
            generation = generation?.copy(stage = progress.stage.label, fraction = progress.fraction)
            changed()
        }

        override fun onLine(line: String) {
            generation = generation?.let { it.copy(lines = (it.lines + line).takeLast(12)) }
            changed()
        }

        override fun onFinished(result: EngineResult) {
            wav.delete()
            transcriptionDone(result)
        }
    }

    private fun transcriptionDone(result: EngineResult) {
        generation = generation?.copy(stage = if (result.ok) "done" else "failed", result = result)
        changed()
        keepAlive()
    }

    init {
        // A queue left from before the app was closed goes on
        main.post { if (waiting) { keepAlive(); checkQueue() } }
    }

    /** Everything a host shows, at one moment, as plain data. */
    data class Snapshot(
        val apiVersion: Int,
        val transfer: Transfer?,
        /** The current or last job: a song or a score from a recording. */
        val generation: Generation?,
        val running: Boolean,
        /** Songs waiting to start, oldest first: folder id and job. */
        val queued: List<Pair<String, SongLibrary.Job>>,
        val queueHeld: Boolean,
        val queueNote: String?,
        val queueHostWait: String?,
        /** Paused, cancelled or interrupted songs that can go on. */
        val unfinished: List<SongLibrary.UnfinishedSong>,
        val thermalStatus: Int,
        val batteryC: Double,
    )

    fun snapshot(): Snapshot {
        val (status, battery) = heatNow()
        return Snapshot(Yue2Api.VERSION, transfer, generation, generationRunning, library.queued(), queueHeld, queueNote, queueHostWait,
            if (generationRunning) emptyList() else library.unfinished(), status, battery)
    }

    private var kept = false

    /**
     * Tells the host whether the process must stay alive, and the one-line status, when either changes. Idle counts only
     * after [IDLE_MS]: a queued song starting goes from one job to the next, and a foreground service stopped in between
     * may not be started again while the host is in the background.
     */
    private fun keepAlive(settled: Boolean = false) {
        main.removeCallbacks(idleCheck)
        if (!keepAlive && kept && !settled) { main.postDelayed(idleCheck, IDLE_MS); return }
        val active = keepAlive
        val status = statusLine()
        if (active == kept && (!active || status == keptStatus)) return
        if (active != kept) diag.info("keep_alive", if (active) "work started: keep the app alive" else "idle: let the app rest",
            mapOf("running" to generationRunning, "transfer" to transferRunning, "queued" to library.queued().size, "held" to queueHeld))
        kept = active
        keptStatus = status
        host.keepAlive(active, status)
    }
    private var keptStatus = ""
    private val idleCheck = Runnable { keepAlive(settled = true) }
    private companion object { const val IDLE_MS = 2_000L }

    /** One line for the keep-alive notification. */
    fun statusLine(): String = when {
        generationRunning -> generation?.let { g ->
            if (g.paused) "Pausing" else (if (g.transcription) "Score from a recording: " else "Generating: ") + g.stage + (g.fraction?.let { " ${(it * 100).toInt()}%" } ?: "")
        } ?: "Generating"
        transferRunning -> transfer?.let { t ->
            t.label + if (t.total > 0) " ${t.done * 100 / t.total}%" else ""
        } ?: "Transferring"
        waiting -> "${library.queued().size} song(s) in the queue, waiting for the phone to cool"
        else -> "Idle"
    }

    val busy get() = generationRunning || transferRunning
}
