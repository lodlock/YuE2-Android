package com.postcog.yue2.lab

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import com.postcog.yue2.core.engine.ComputeDevice
import com.postcog.yue2.core.engine.NpuMemoryCheck
import com.postcog.yue2.core.engine.NpuPowerMode
import com.postcog.yue2.core.engine.NpuSessions
import com.postcog.yue2.core.engine.EngineOptions
import com.postcog.yue2.core.engine.EngineRequest
import com.postcog.yue2.core.models.ModelAsset
import com.postcog.yue2.core.models.ModelManifest
import com.postcog.yue2.core.preflight.SongPreflight
import com.postcog.yue2.core.protocol.SongRequest
import com.postcog.yue2.runtime.models.ModelInstaller
import java.io.File
import kotlin.math.ceil

/**
 * Sections 3 (Models) and 4 (Generate) of the test bench. The song itself comes from section 2
 * through [songInput]; work runs in [Jobs] so it survives the screen.
 */
class EngineSections(
    private val a: MainActivity,
    private val songInput: () -> SongInput,
    private val loadSong: (SongRequest) -> Unit,
) {
    /** What section 2 holds; seed is null when it is not a whole number. */
    data class SongInput(val style: String, val lyrics: String, val cot: com.postcog.yue2.core.protocol.Cot, val seed: Long?, val abc: String)

    private val jobs get() = (a.application as LabApp).jobs
    private val diag get() = (a.application as LabApp).store.diagnostics
    private val prefs = a.getSharedPreferences("engine", 0)

    private val assetStatus = LinkedHashMap<ModelAsset, TextView>()
    private lateinit var transferOut: TextView
    private lateinit var freeOut: TextView
    private lateinit var backboneSpinner: Spinner
    private lateinit var durationIn: EditText
    private lateinit var stepsIn: EditText
    private lateinit var formatSpinner: Spinner
    private lateinit var threadsSpinner: Spinner
    private lateinit var deviceSpinner: Spinner
    private lateinit var powerSpinner: Spinner
    private lateinit var sessionsSpinner: Spinner
    private lateinit var estimateOut: TextView
    private lateinit var progress: ProgressBar
    private lateinit var genOut: TextView
    private lateinit var linesOut: TextView
    private lateinit var resultRow: View
    private lateinit var libraryCol: LinearLayout
    private var libraryShown: List<String>? = null
    private var libraryAll = false
    private var player: MediaPlayer? = null
    private var playing: File? = null
    private val refresh: () -> Unit = { render() }

    fun build(col: LinearLayout) {
        col.addView(a.heading("3. Models"))
        col.addView(a.note(
            "Model files are downloaded only when you tap Download, from ${ModelManifest.SOURCE.repo} at a fixed " +
                "revision (${ModelManifest.SOURCE.revision.take(10)}), and are accepted only if their SHA-256 matches. " +
                "You can also import a file you already have. Weights: ${ModelManifest.SOURCE.license}. You need one backbone and the VAE.",
        ))
        freeOut = a.note("").also { col.addView(it) }
        for (asset in ModelManifest.ALL) {
            col.addView(TextView(a).apply { text = asset.description; setPadding(0, a.dp(8), 0, 0) })
            assetStatus[asset] = a.note("").also { col.addView(it) }
            col.addView(a.row(
                a.button("Download") { askNotifications(); jobs.download(asset) },
                a.button("Verify") { jobs.verify(asset) },
                a.button("Delete") { confirmDelete(asset) },
            ))
        }
        col.addView(a.row(
            a.button("Import model file…") { a.pickModelFile() },
            a.button("Cancel transfer") { jobs.cancelTransfer() },
        ))
        transferOut = a.output().also { col.addView(it) }

        col.addView(a.heading("4. Generate"))
        col.addView(a.note(
            "Runs YuE2 on the phone. Device: Automatic tries the Snapdragon NPU and falls back to the CPU (the log and " +
                "result say which); NPU only fails instead of falling back. The result lists, per stage, how much ran on " +
                "the NPU. Try 20–30 seconds first. Duration caps how much " +
                "audio is made; a longer song is cut at that point. Keep the app open; the screen stays on while it works.",
        ))
        backboneSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, ModelManifest.BACKBONES.map { it.fileName })
            setSelection(ModelManifest.BACKBONES.indexOfFirst { it.id == prefs.getString("backbone", null) }.coerceAtLeast(0))
        }
        durationIn = a.input("Seconds", 1).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.getString("duration", "30")) }
        stepsIn = a.input("Steps", 1).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.getString("steps", "32")) }
        formatSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, FORMATS)
            setSelection(FORMATS.indexOf(prefs.getString("format", "mp3")).coerceAtLeast(0))
        }
        threadsSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, THREADS.map { if (it == 0) "auto (half)" else "$it" })
            setSelection(THREADS.indexOf(prefs.getInt("threads", 8)).coerceAtLeast(0))
        }
        deviceSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, ComputeDevice.entries.map { it.label })
            setSelection(ComputeDevice.fromWire(prefs.getString("device", null)).ordinal)
        }
        powerSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, NpuPowerMode.entries.map { it.label })
            setSelection(NpuPowerMode.fromWire(prefs.getString("power_mode", null)).ordinal)
        }
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(labelled("Device", deviceSpinner), LinearLayout.LayoutParams(0, -2, 1f))
            addView(labelled("NPU power", powerSpinner), LinearLayout.LayoutParams(0, -2, 1f))
        })
        col.addView(a.note("NPU power: Burst is fastest but a full song made the phone hot (thermal \"severe\" after about " +
            "five minutes). Sustained holds steadier clocks; Balanced runs coolest and slowest."))
        sessionsSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, NpuSessions.entries.map { it.label })
            setSelection(NpuSessions.fromWire(prefs.getString("npu_sessions", null)).ordinal)
        }
        col.addView(labelled("NPU sessions", sessionsSpinner))
        col.addView(a.note("One NPU session can hold about 3.2 GB. A longer song or a bigger model can use a second " +
            "session, with the model split between the two (new: the quick speed test with \"Two sessions\" tries it)."))
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(labelled("CPU threads", threadsSpinner), LinearLayout.LayoutParams(0, -2, 1f))
            addView(labelled("Backbone", backboneSpinner), LinearLayout.LayoutParams(0, -2, 2f))
        })
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(labelled("Duration (s)", durationIn), LinearLayout.LayoutParams(0, -2, 1f))
            addView(labelled("Flow steps", stepsIn), LinearLayout.LayoutParams(0, -2, 1f))
            addView(labelled("Format", formatSpinner), LinearLayout.LayoutParams(0, -2, 1f))
        })
        col.addView(a.row(
            a.button("Use score length") { useScoreLength() },
            a.button("Estimate memory") { estimate() },
        ))
        estimateOut = a.note("").also { col.addView(it) }
        col.addView(a.row(
            a.button("Generate") { generate() },
            a.button("Quick speed test") { speedTest() },
            a.button("Cancel") { jobs.cancelGeneration() },
        ))
        col.addView(a.note("Quick speed test: the built-in sample, 5 s of audio, 8 steps, with the device and threads chosen above. " +
            "A few minutes; compare devices and thread counts with it before a long song."))
        progress = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        col.addView(progress)
        genOut = a.output().also { col.addView(it) }
        linesOut = a.output().apply { textSize = 10f }.also { col.addView(it) }
        resultRow = a.row(
            a.button("Play / stop") { playOrStop() },
            a.button("Share audio") { shareResult { it.audio } },
            a.button("Share score (ABC)") { shareResult { it.score } },
        ).also { col.addView(it) }

        col.addView(a.heading("5. My songs"))
        col.addView(a.note("Every finished song is kept here until you delete it. “Use as base” loads its style, lyrics, " +
            "score and seed back into section 2. Uninstalling the app removes these songs; “Save to Music” makes a copy that stays."))
        libraryCol = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }.also { col.addView(it) }
    }

    fun onResume() { jobs.listen(refresh); render() }
    fun onPause() {
        jobs.unlisten(refresh)
        prefs.edit()
            .putString("backbone", backbone().id)
            .putString("duration", durationIn.text.toString())
            .putString("steps", stepsIn.text.toString())
            .putString("format", FORMATS[formatSpinner.selectedItemPosition])
            .putInt("threads", THREADS[threadsSpinner.selectedItemPosition])
            .putString("device", device().wire)
            .putString("power_mode", powerMode().wire)
            .putString("npu_sessions", sessions().wire)
            .apply()
    }
    fun onDestroy() { player?.release(); player = null }

    private fun labelled(label: String, v: View) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(a.note(label)); addView(v)
    }

    private fun deviceName(d: String?) = when (d) { "HTP0" -> "the NPU (HTP0)"; "HTP0+HTP1" -> "the NPU (two sessions, HTP0+HTP1)"; null -> "?"; else -> d }

    private fun device() = ComputeDevice.entries[deviceSpinner.selectedItemPosition]

    private fun powerMode() = NpuPowerMode.entries[powerSpinner.selectedItemPosition]

    private fun sessions() = NpuSessions.entries[sessionsSpinner.selectedItemPosition]

    private fun backbone() = ModelManifest.BACKBONES[backboneSpinner.selectedItemPosition]

    private fun gb(b: Long) = "%.2f GB".format(b / 1e9)

    private fun render() {
        val inst = jobs.installer
        freeOut.text = "Free space for models: ${gb(inst.freeBytes())}"
        for ((asset, tv) in assetStatus) {
            tv.text = when (val s = inst.status(asset)) {
                ModelInstaller.Status.Installed -> "✅ installed and verified (${gb(asset.sizeBytes)})"
                ModelInstaller.Status.Unverified -> "⚠️ present but not verified: tap Verify"
                is ModelInstaller.Status.Partial -> "⏸ ${gb(s.bytes)} of ${gb(asset.sizeBytes)} downloaded: tap Download to resume"
                ModelInstaller.Status.Missing -> "— not installed (${gb(asset.sizeBytes)})"
            }
        }
        transferOut.text = jobs.transfer?.let { t ->
            val pct = if (t.total > 0) " ${"%.1f".format(t.done * 100.0 / t.total)}% (${gb(t.done)} of ${gb(t.total)})" else ""
            "${t.label}: ${t.phase}$pct" + (t.error?.let { "\n❌ $it" } ?: "")
        } ?: "No transfer yet."

        val g = jobs.generation
        val running = jobs.generationRunning
        if (running) a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        progress.progress = ((g?.fraction ?: 0.0) * 1000).toInt()
        progress.isIndeterminate = running && g?.fraction == null
        genOut.text = when {
            g == null -> "Nothing generated yet."
            running -> "⏳ ${g.stage} · ${elapsed(g.startedAt)}" + (g.fraction?.let { " · ${(it * 100).toInt()}% of this stage" } ?: "")
            g.result?.ok == true -> g.result.let { r ->
                "✅ Done in ${elapsed(g.startedAt)}: ${"%.1f".format(r.seconds)} s of audio on ${deviceName(r.device)}" +
                    (if (r.truncated) "\nThe length cap came before the model ended the song" +
                        (if (r.fadedSeconds > 0) "; the last ${"%.0f".format(r.fadedSeconds)} s fade out." else ".") +
                        " A longer duration lets it reach its own ending." else "\nThe model ended the song itself.") +
                    (if (r.scoreGenerated) "\nThe model wrote its own score (Share score to see it)." else "") +
                    (if (r.timingSummary.isNotEmpty()) "\n\n" + r.timingSummary else "")
            }
            else -> "❌ Failed at ${g.result?.stage}: ${g.result?.error}"
        }
        linesOut.text = g?.lines?.joinToString("\n").orEmpty()
        resultRow.visibility = if (g?.result?.ok == true) View.VISIBLE else View.GONE
        if (!running) renderLibrary()
    }

    // ---- My songs --------------------------------------------------------------------------

    private fun renderLibrary(force: Boolean = false) {
        val songs = jobs.library.list()
        val ids = songs.map { it.id }
        if (!force && ids == libraryShown) return
        libraryShown = ids
        libraryCol.removeAllViews()
        if (songs.isEmpty()) libraryCol.addView(a.note("No songs yet."))
        for (s in if (libraryAll) songs else songs.take(LIBRARY_FIRST)) {
            val date = "${s.id.substring(0, 4)}-${s.id.substring(4, 6)}-${s.id.substring(6, 8)} ${s.id.substring(9, 11)}:${s.id.substring(11, 13)}"
            val sec = s.seconds.toInt()
            val details = listOfNotNull("%d:%02d".format(sec / 60, sec % 60), s.audio.extension,
                s.info?.backbone?.removePrefix("YuE2-3B-")?.removeSuffix(".gguf"),
                s.info?.let { if (it.endedItself) "ended itself" else "cut at the length cap" })
            libraryCol.addView(TextView(a).apply {
                text = listOfNotNull(date, s.info?.title).joinToString(" · ") + "\n" + details.joinToString(" · ")
                setPadding(0, a.dp(10), 0, 0)
            })
            libraryCol.addView(a.row(
                a.button("Play / stop") { playOrStop(s.audio) },
                a.button("Use as base") { useAsBase(s.id) },
                a.button("Save to Music") { saveToMusic(s) },
                a.button("Share") { share(s.audio) },
                a.button("Delete") { confirmDeleteSong(s.id, date) },
            ))
        }
        if (songs.size > LIBRARY_FIRST) libraryCol.addView(a.button(
            if (libraryAll) "Show fewer" else "Show all ${songs.size} songs") { libraryAll = !libraryAll; renderLibrary(force = true) })
    }

    private fun useAsBase(id: String) {
        val base = jobs.library.base(id) ?: return a.toast("This song's inputs were not stored.")
        android.app.AlertDialog.Builder(a)
            .setMessage("Replace the style, lyrics, score and seed in section 2 with this song's?")
            .setPositiveButton("Replace") { _, _ ->
                loadSong(base.request)
                base.durationSeconds?.let { durationIn.setText(ceil(it).toInt().toString()) }
                diag.info("library.base", "song loaded as base", mapOf("id" to id))
                a.toast("Loaded into section 2. Change what you like, then Generate.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteSong(id: String, date: String) {
        android.app.AlertDialog.Builder(a)
            .setMessage("Delete the song from $date? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                player?.release(); player = null
                diag.info("library.delete", "song deleted", mapOf("id" to id, "ok" to jobs.library.delete(id)))
                renderLibrary()
            }
            .setNegativeButton("Keep", null)
            .show()
    }

    private fun saveToMusic(s: com.postcog.yue2.runtime.library.SongLibrary.SavedSong) {
        if (Build.VERSION.SDK_INT < 29) return a.toast("Needs Android 10+; use Share instead")
        val resolver = a.contentResolver
        var uri: android.net.Uri? = null
        try {
            uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, android.content.ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "yue2-${s.id}.${s.audio.extension}")
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType(s.audio))
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/YuE2 Lab")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            })!!
            resolver.openOutputStream(uri)!!.use { out -> s.audio.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, android.content.ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            diag.info("library.export", "saved to Music", mapOf("id" to s.id, "bytes" to s.audio.length()))
            a.toast("Saved to Music/YuE2 Lab")
        } catch (e: Exception) {
            uri?.let { resolver.delete(it, null, null) }
            diag.error("library.export", "could not save to Music", mapOf("id" to s.id, "error" to e.javaClass.simpleName))
            a.toast("Could not save: ${e.message}")
        }
    }

    private fun elapsed(start: Long): String {
        val s = (SystemClock.elapsedRealtime() - start) / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun confirmDelete(asset: ModelAsset) {
        android.app.AlertDialog.Builder(a)
            .setMessage("Delete ${asset.fileName}? You would need to download or import it again.")
            .setPositiveButton("Delete") { _, _ -> jobs.delete(asset) }
            .setNegativeButton("Keep", null)
            .show()
    }

    private fun options(): EngineOptions? = try {
        EngineOptions(
            durationSeconds = durationIn.text.toString().trim().toDouble(),
            steps = stepsIn.text.toString().trim().toInt(),
            outputFormat = FORMATS[formatSpinner.selectedItemPosition],
            cpuThreads = THREADS[threadsSpinner.selectedItemPosition],
            device = device(),
            powerMode = powerMode(),
            npuSessions = sessions(),
        )
    } catch (e: Exception) {
        genOut.text = "❌ Duration must be 1–600 seconds and steps 1–200."
        null
    }

    private fun preflight() = songInput().let { SongPreflight.check(it.style, it.lyrics, it.cot, it.seed ?: -1, it.abc) }

    private fun useScoreLength() {
        val score = preflight().score ?: run { genOut.text = "No valid ABC score to measure."; return }
        val s = SongPreflight.lengthCapForScore(score.nominalSeconds.toDouble())
        durationIn.setText(s.toString())
        diag.info("generate.duration", "duration set from score", mapOf("seconds" to s, "score_nominal_s" to score.nominalSeconds))
        estimate()
    }

    private fun estimate(): SongRequest? {
        val result = preflight()
        val req = result.request ?: run { estimateOut.text = "Check the song first: it is not valid yet."; return null }
        val opt = options() ?: return null
        val seq = EngineRequest.maxSeq(req, opt)
        val mem = NpuMemoryCheck.plan(req, opt, backbone().sizeBytes)
        val npu = if (opt.device == ComputeDevice.CPU) "" else if (mem.fits) {
            if (mem.sessions == 2) "\nNPU: fits two sessions (split at layer ${mem.splitLayer}; new, not yet measured on a phone)."
            else "\nNPU: fits one session, ${mem.one.headroomMb} MB to spare."
        } else {
            val longest = NpuMemoryCheck.longestFittingSeconds(req, opt, backbone().sizeBytes)
            "\n⚠️ NPU: does not fit; the job will be refused. " +
                (if (longest > 0) "Up to $longest s fits with this model; " else "") + "Q5_K_M or CPU only also work."
        }
        estimateOut.text = "Context $seq tokens · ${mem.describe()}." + npu
        diag.info("generate.estimate", "memory estimate", mapOf("max_seq" to seq) + mem.toMap())
        return req
    }

    private fun generate() {
        val result = preflight()
        if (!result.ok || result.request == null) {
            genOut.text = "❌ The song is not ready: tap “Check song” in section 2."
            diag.warn("generate", "blocked by preflight", mapOf("summary" to result.summary()))
            return
        }
        val opt = options() ?: return
        estimate()
        if (opt.device != ComputeDevice.CPU && opt.powerMode == NpuPowerMode.BURST &&
            opt.durationSeconds >= LONG_SONG_S && charging()) {
            diag.info("generate.heat_warning", "long song on burst while charging", mapOf("duration_s" to opt.durationSeconds))
            android.app.AlertDialog.Builder(a)
                .setTitle("Long song while charging")
                .setMessage("Charging adds heat, and a full song on Burst made the phone hot and throttle. Unplug, or " +
                    "use Sustained power, for a cooler run.")
                .setPositiveButton("Use Sustained") { _, _ ->
                    powerSpinner.setSelection(NpuPowerMode.SUSTAINED.ordinal)
                    diag.info("generate.heat_warning", "switched to sustained")
                    start(result.request!!, opt.copy(powerMode = NpuPowerMode.SUSTAINED))
                }
                .setNeutralButton("Start on Burst") { _, _ ->
                    diag.info("generate.heat_warning", "kept burst")
                    start(result.request!!, opt)
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        start(result.request!!, opt)
    }

    private fun charging(): Boolean {
        val b = a.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        return (b?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    private fun start(request: SongRequest, opt: EngineOptions) {
        askNotifications()
        val err = jobs.generate(request, opt, backbone(), ModelManifest.VAE_F32)
        if (err != null) {
            genOut.text = "❌ $err"
            diag.warn("generate", "not started", mapOf("reason" to err))
        }
        player?.release(); player = null
        render()
    }

    private fun speedTest() {
        val threads = THREADS[threadsSpinner.selectedItemPosition]
        val req = SongRequest(com.postcog.yue2.core.Samples.STYLE, com.postcog.yue2.core.Samples.LYRICS,
            com.postcog.yue2.core.protocol.Cot.FULL, abc = com.postcog.yue2.core.Samples.ABC)
        val opt = EngineOptions(durationSeconds = 5.0, steps = 8, outputFormat = "mp3", cpuThreads = threads, device = device(),
            powerMode = powerMode(), npuSessions = sessions())
        diag.info("speed_test", "quick speed test", mapOf("cpu_threads" to threads, "device" to device().wire,
            "power_mode" to powerMode().wire, "npu_sessions" to sessions().wire, "backbone" to backbone().id))
        val err = jobs.generate(req, opt, backbone(), ModelManifest.VAE_F32, speedTest = true)
        if (err != null) genOut.text = "❌ $err"
        player?.release(); player = null
        render()
    }

    private fun playOrStop() = jobs.generation?.result?.audio?.let { playOrStop(it) } ?: Unit

    /** Stops what is playing; starts [f] unless it was the one playing. */
    private fun playOrStop(f: File) {
        val was = playing.takeIf { player != null }
        player?.let { it.release(); player = null; diag.info("playback", "stopped") }
        if (was == f) return
        playing = f
        try {
            player = MediaPlayer().apply {
                setDataSource(f.absolutePath)
                setOnCompletionListener { release(); player = null }
                prepare(); start()
            }
            diag.info("playback", "playing", mapOf("bytes" to f.length(), "format" to f.extension))
        } catch (e: Exception) {
            diag.error("playback", "could not play", mapOf("error" to e.toString()))
            genOut.text = "❌ Could not play: ${e.message}"
        }
    }

    private fun shareResult(pick: (com.postcog.yue2.runtime.engine.EngineResult) -> File?) {
        share(jobs.generation?.result?.let(pick)?.takeIf { it.isFile } ?: return)
    }

    private fun mimeType(f: File) =
        when (f.extension) { "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "flac" -> "audio/flac"; else -> "text/plain" }

    private fun share(f: File) {
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
        diag.info("share_output", "sharing output", mapOf("file" to f.name, "bytes" to f.length()))
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mimeType(f)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, f.name))
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("asked_notifications", false)
        ) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
        }
    }

    private companion object {
        val FORMATS = listOf("mp3", "wav16", "flac16", "flac24")
        val THREADS = listOf(0, 4, 6, 8)
        /** Songs this long or longer get the charging-heat warning on Burst. */
        const val LONG_SONG_S = 90.0
        /** Songs listed before "Show all". */
        const val LIBRARY_FIRST = 8
    }
}
