package com.postcog.yue2.lab

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.engine.ComputeDevice
import com.postcog.yue2.core.engine.CoolDown
import com.postcog.yue2.core.engine.EndingPlan
import com.postcog.yue2.core.engine.FaultMode
import com.postcog.yue2.core.engine.HeatMode
import com.postcog.yue2.core.engine.SongFault
import com.postcog.yue2.core.engine.SongFix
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
    private val loadScore: (String) -> Unit,
    private val loadLyrics: (String) -> Unit,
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
    private lateinit var endBox: android.widget.CheckBox
    private lateinit var faultSpinner: Spinner
    private lateinit var heatSpinner: Spinner
    private lateinit var estimateOut: TextView
    private lateinit var progress: ProgressBar
    private lateinit var pauseButton: android.widget.Button
    private lateinit var queueCol: LinearLayout
    private lateinit var queueOut: TextView
    private var queueShown: List<String>? = null
    private lateinit var genOut: TextView
    private lateinit var linesOut: TextView
    private lateinit var resultRow: View
    private lateinit var scoreRow: View
    private lateinit var libraryCol: LinearLayout
    private var libraryShown: List<String>? = null
    private var touchedAt = 0L
    private var dimmed = false
    private var libraryAll = false
    private val refresh: () -> Unit = { render() }
    private val tick = Runnable { render() }

    fun build(col: LinearLayout) {
        col.addView(a.heading("3. Models"))
        col.addView(a.note(
            "Model files are downloaded only when you tap Download, from ${ModelManifest.SOURCE.repo} at a fixed " +
                "revision (${ModelManifest.SOURCE.revision.take(10)}), and are accepted only if their SHA-256 matches. " +
                "You can also import a file you already have. Weights: ${ModelManifest.SOURCE.license}. You need one backbone and the VAE; the two " +
                "optional files are only for getting a score from a recording.",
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
        heatSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, HeatMode.entries.map { it.label })
            setSelection(HeatMode.fromWire(prefs.getString("heat", null)).ordinal)
        }
        col.addView(labelled("When the phone gets hot", heatSpinner))
        col.addView(a.note("⚠️ Making songs is heavy work for a phone, and it gets hot, above all with several songs in a row, songs over " +
            "three minutes, or while charging. Heat also ages the battery. Let the phone cool between songs, take it out of its case, " +
            "and unplug it if you can. With the first two choices the engine rests between steps when Android reports heat, and pauses " +
            "at “severe” until it has cooled, so a song can take longer. The music does not change.\n" +
            "Waiting pays off: on the test phone a 3:54 song took 8 minutes from cool, and over 10 when started right after another. " +
            "While it rests the screen dims; touch it to light it up, or turn it off: the song goes on."))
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
        endBox = android.widget.CheckBox(a).apply {
            text = "End the song with the score"
            isChecked = prefs.getBoolean("end_with_score", true)
        }.also { col.addView(it) }
        faultSpinner = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, FaultMode.entries.map { it.label })
            setSelection(FaultMode.fromWire(prefs.getString("faults", null)).ordinal)
        }
        col.addView(labelled("If it sings in the outro, or skips or repeats a section", faultSpinner))
        col.addView(a.note("For a song with your own ABC: after the last sung note, helps the model finish instead of going " +
            "back to an earlier chorus. Needs a duration longer than the score; “Use score length” sets one."))
        col.addView(a.row(
            a.button("Generate") { generate() },
            a.button("Add to queue") { generate(queue = true) },
            a.button("Pause") { pauseOrContinue() }.also { pauseButton = it },
            a.button("Quick speed test") { speedTest() },
            a.button("Cancel") { jobs.cancelGeneration() },
        ))
        col.addView(a.note("Add to queue: the song waits its turn and starts by itself when no other song runs and the phone is cool " +
            "(Android reports no heat and the battery is at ${CoolDown.BATTERY_C.toInt()} °C or less). Keep the phone on; you can " +
            "use other apps. A pause holds the queue until you continue."))
        queueOut = a.note("").also { col.addView(it) }
        queueCol = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }.also { col.addView(it) }
        col.addView(a.note("Pause stops the song after the step it is in (up to about 20 s) and frees the phone's memory and the NPU for other apps. " +
            "You can close the app; “Continue” goes on later. What is written stays, though the rest can turn out a little differently than it " +
            "would have without the pause."))
        col.addView(a.note("Quick speed test: the built-in sample, 5 s of audio, 8 steps, with the device and threads chosen above. " +
            "A few minutes; compare devices and thread counts with it before a long song."))
        progress = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        col.addView(progress)
        genOut = a.output().also { col.addView(it) }
        linesOut = a.output().apply { textSize = 10f }.also { col.addView(it) }
        resultRow = a.row(
            a.button("Play / stop") { playOrStop() },
            a.button("Share audio") { shareResult { it.audio } },
        ).also { col.addView(it) }
        scoreRow = a.row(a.button("Show score (ABC)") { jobs.generation?.result?.score?.let(::showScore) }).also { col.addView(it) }

        col.addView(a.heading("5. My songs"))
        col.addView(a.note("Every finished song is kept here until you delete it. “Details” shows everything it was made from: style, lyrics, score, " +
            "seed, model and settings. “Edit tags” renames it and sets artist, album, track, genre and fields of your own, in the app and in the file. “Use in app” loads them back into sections 2 and 4, so Generate makes it again, or a variation if you change something. “Lyrics” shows the words it was given and “Score” the ABC it was sung from, yours or the one the model wrote; " +
            "for a song made without a score it offers to write one down from the audio. “Fix / new ending” makes another version of a song that has a score and " +
            "keeps this one. Each audio file carries its lyrics, score, seed and settings, so " +
            "“Song file made here” in section 2 can load them back; whoever you share it with can read them too. Uninstalling the app removes these songs; “Save to Music” makes a copy that stays."))
        libraryCol = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }.also { col.addView(it) }
    }

    fun onResume() { jobs.listen(refresh); render() }
    fun onPause() {
        jobs.unlisten(refresh)
        genOut.removeCallbacks(tick)
        prefs.edit()
            .putString("backbone", backbone().id)
            .putString("duration", durationIn.text.toString())
            .putString("steps", stepsIn.text.toString())
            .putBoolean("end_with_score", endBox.isChecked)
            .putString("faults", faults().wire)
            .putString("heat", heat().wire)
            .putString("format", FORMATS[formatSpinner.selectedItemPosition])
            .putInt("threads", THREADS[threadsSpinner.selectedItemPosition])
            .putString("device", device().wire)
            .putString("power_mode", powerMode().wire)
            .putString("npu_sessions", sessions().wire)
            .apply()
    }
    fun onDestroy() = a.player.stop()

    private fun labelled(label: String, v: View) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(a.note(label)); addView(v)
    }

    private fun deviceName(d: String?) = when (d) { "HTP0" -> "the NPU (HTP0)"; "HTP0+HTP1" -> "the NPU (two sessions, HTP0+HTP1)"; null -> "?"; else -> d }

    private fun device() = ComputeDevice.entries[deviceSpinner.selectedItemPosition]

    private fun powerMode() = NpuPowerMode.entries[powerSpinner.selectedItemPosition]

    private fun sessions() = NpuSessions.entries[sessionsSpinner.selectedItemPosition]

    private fun heat() = HeatMode.entries[heatSpinner.selectedItemPosition]

    private fun faults() = FaultMode.entries[faultSpinner.selectedItemPosition]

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
        val waiting = if (running) emptyList() else jobs.library.unfinished()
        pauseButton.text = if (waiting.isEmpty()) "Pause" else "Continue"
        pauseButton.isEnabled = if (running) g?.pausable == true && !g.paused else waiting.isNotEmpty() && !jobs.transferRunning
        if (running) a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Keeps the clock going while a hot phone pauses and no line arrives
        genOut.removeCallbacks(tick)
        if (running) genOut.postDelayed(tick, 1000) else if (jobs.library.queued().isNotEmpty()) genOut.postDelayed(tick, 10_000)
        dim(running && g?.heat != null && SystemClock.elapsedRealtime() - touchedAt > LIT_MS)
        progress.progress = ((g?.fraction ?: 0.0) * 1000).toInt()
        progress.isIndeterminate = running && g?.fraction == null
        val last = g?.result
        genOut.text = when {
            g == null -> "Nothing generated yet." + if (waiting.isEmpty()) "" else "\n⏸ A song is not finished: “Continue” goes on with it."
            running -> (if (g.paused) "⏸ Pausing after this step… " else "⏳ ") + "${g.stage} · ${elapsed(g.startedAt)}" + (g.fraction?.let { " · ${(it * 100).toInt()}% of this stage" } ?: "") +
                (g.heat?.let { "\n🌡️ Heat: $it." } ?: "")
            last?.ok == true && g.transcription ->
                "✅ Score written in ${elapsed(g.startedAt)} from ${"%.1f".format(last.seconds)} s of audio: tap “Show score”. " +
                    "It is the transcriber's best guess, so check it by ear."
            last?.ok == true -> last.let { r ->
                "✅ Done in ${elapsed(g.startedAt)}: ${"%.1f".format(r.seconds)} s of audio on ${deviceName(r.device)}" +
                    (if (r.truncated) "\nThe length cap came before the model ended the song" +
                        (if (r.fadedSeconds > 0) "; the last ${"%.0f".format(r.fadedSeconds)} s fade out." else ".") +
                        " A longer duration lets it reach its own ending." else "\nThe model ended the song itself.") +
                    faultText(r.faults, r.faultsFixed) +
                    (if (r.restedSeconds >= 1) "\n🌡️ The engine rested ${"%.0f".format(r.restedSeconds)} s because the phone was hot. " +
                        "Let it cool before the next song, and that one will be faster." else "") +
                    (if (r.scoreGenerated) "\nThe model wrote its own score: tap “Show score” to see, copy or reuse it." else "") +
                    (if (r.timingSummary.isNotEmpty()) "\n\n" + r.timingSummary else "")
            }
            g.result?.stage == "nothing_to_fix" -> "✅ The checks found nothing to fix. No new song was made. “Fix / new ending” can still draw a new ending."
            g.paused -> "⏸ Paused. The phone's memory is free again. “Continue” goes on with the song, also after you close the app."
            else -> (if (g.result?.stage == "cancelled") "⏹ Cancelled." else "❌ Failed at ${g.result?.stage}: ${g.result?.error}") +
                (if (waiting.isEmpty()) "" else "\n⏸ What was made so far is kept: “Continue” goes on from there.")
        }
        linesOut.text = g?.lines?.joinToString("\n").orEmpty()
        val done = g?.result?.takeIf { it.ok }
        resultRow.visibility = if (done?.audio != null) View.VISIBLE else View.GONE
        scoreRow.visibility = if (done?.score != null) View.VISIBLE else View.GONE
        // While a song runs the list is left alone, except that an unfinished song it was continued from leaves it
        renderQueue()
        if (!running || libraryShown.orEmpty().any { ' ' in it }) renderLibrary()
    }

    // ---- My songs --------------------------------------------------------------------------

    private fun renderLibrary(force: Boolean = false) {
        val songs = jobs.library.list()
        val unfinished = if (jobs.generationRunning) emptyList() else jobs.library.unfinished()
        val ids = unfinished.map { "${it.id} ${it.musicSeconds} ${it.soundSteps}" } + songs.map { it.id }
        if (!force && ids == libraryShown) return
        libraryShown = ids
        libraryCol.removeAllViews()
        for (u in unfinished) {
            libraryCol.addView(TextView(a).apply {
                text = "⏸ Not finished · ${dateOf(u.id)} · ${u.job.request.style.trim().take(48)}\n" + when {
                    u.soundSteps > 0 -> "music written, sound step ${u.soundSteps} of ${u.job.options.steps}"
                    u.musicDone -> "music written"
                    u.musicSeconds > 0 -> "%.0f s of music written".format(u.musicSeconds)
                    jobs.library.hasCheckpoint(u.id) -> "part of its score written"
                    else -> "stopped before any music was written"
                }
                setPadding(0, a.dp(10), 0, 0)
            })
            libraryCol.addView(a.row(
                a.button("Continue") { offerResume(u.id) },
                a.button("Delete") { confirmDeleteSong(u.id, dateOf(u.id)) },
            ))
        }
        if (songs.isEmpty()) libraryCol.addView(a.note("No songs yet."))
        for (s in if (libraryAll) songs else songs.take(LIBRARY_FIRST)) {
            val date = dateOf(s.id)
            val sec = s.seconds.toInt()
            val details = listOfNotNull("%d:%02d".format(sec / 60, sec % 60), s.audio.extension,
                s.info?.backbone?.removePrefix("YuE2-3B-")?.removeSuffix(".gguf"),
                s.info?.let { if (it.endedItself) "ended itself" else "cut at the length cap" })
            libraryCol.addView(TextView(a).apply {
                text = listOfNotNull(date, s.info?.title, s.info?.tags?.artist?.takeIf { it.isNotBlank() }).joinToString(" · ") + "\n" + details.joinToString(" · ") +
                    faultText(s.info?.faults.orEmpty(), s.info?.faultsFixed == true)
                setPadding(0, a.dp(10), 0, 0)
            })
            libraryCol.addView(a.row(
                a.button("Play / stop") { a.player.toggle(s.audio) },
                a.button("Details") { showDetails(s) },
                a.button("Edit tags") { editTags(s) },
                a.button("Use in app") { useAsBase(s.id) },
                a.button("Score") {
                    val score = s.score
                    if (score != null) showScore(score) else offerTranscription(s.audio)
                },
                a.button("Lyrics") { showLyrics(s.id) },
                *(if (s.score != null && s.info?.speedTest != true) arrayOf(a.button("Fix / new ending") { offerFix(s) }) else emptyArray()),
                a.button("Save to Music") { withRecipe(s.id) { saveToMusic(s) } },
                a.button("Share") { withRecipe(s.id) { share(s.audio) } },
                a.button("Delete") { confirmDeleteSong(s.id, date) },
            ))
        }
        if (songs.size > LIBRARY_FIRST) libraryCol.addView(a.button(
            if (libraryAll) "Show fewer" else "Show all ${songs.size} songs") { libraryAll = !libraryAll; renderLibrary(force = true) })
    }

    private fun renderQueue() {
        val queue = jobs.library.queued()
        val (status, battery) = jobs.heatNow()
        val heat = "now: ${THERMAL.getOrElse(status) { "status $status" }}" + (if (battery.isNaN()) "" else ", battery %.1f °C".format(battery))
        queueOut.text = when {
            queue.isEmpty() -> "The queue is empty."
            jobs.queueNote != null -> "⏸ The queue stopped: ${jobs.queueNote}. Remove that song or tap “Start now”."
            jobs.queueHeld -> "⏸ The queue is on hold since the pause ($heat)."
            jobs.queueHostWait != null -> "🕒 ${queue.size} in the queue, waiting: ${jobs.queueHostWait}."
            jobs.generationRunning -> "🕒 ${queue.size} in the queue: the next starts after this song, once the phone is cool."
            else -> "🕒 ${queue.size} in the queue, waiting for the phone to cool ($heat)."
        }
        val ids = queue.map { it.first } + listOf(jobs.queueHeld.toString())
        if (ids == queueShown) return
        queueShown = ids
        queueCol.removeAllViews()
        queue.forEachIndexed { i, (id, job) ->
            val sec = job.options.durationSeconds.toInt()
            val fix = job.fix
            queueCol.addView(a.note("${i + 1}. ${job.request.style.trim().take(48)} · up to %d:%02d".format(sec / 60, sec % 60) +
                (if (fix != null) (if (fix.newEnding) " · new ending" else " · fix") else "")))
            queueCol.addView(a.row(
                a.button("Start now") { if (!warnIfHot(heat()) { jobs.checkQueue(now = id) }) jobs.checkQueue(now = id); render() },
                a.button("Remove") { jobs.removeQueued(id); render() },
            ))
        }
        if (queue.isNotEmpty() && jobs.queueHeld) queueCol.addView(a.button("Let the queue go on") { jobs.holdQueue(false); render() })
    }

    private fun dateOf(id: String) = "${id.substring(0, 4)}-${id.substring(4, 6)}-${id.substring(6, 8)} ${id.substring(9, 11)}:${id.substring(11, 13)}"

    /** The button beside Generate: pauses the running song, or goes on with the latest unfinished one. */
    private fun pauseOrContinue() {
        if (jobs.generationRunning) jobs.pauseGeneration() else jobs.library.unfinished().firstOrNull()?.let { offerResume(it.id) }
        render()
    }

    private fun offerResume(id: String) {
        if (!warnIfHot(heat()) { resume(id) }) resume(id)
    }

    private fun resume(id: String) {
        askNotifications()
        val err = jobs.resume(id, heat())
        a.toast(if (err != null) "Not started: $err" else "Going on. Progress appears in section 4.")
        if (err == null) a.player.stop()
        render()
    }

    /** A dark screen while a hot phone rests. Only this window's brightness, so no permission is needed; a touch lights it for a while. */
    private fun dim(on: Boolean) {
        if (on == dimmed) return
        dimmed = on
        a.window.attributes = a.window.attributes.apply {
            screenBrightness = if (on) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    fun onTouch() {
        touchedAt = SystemClock.elapsedRealtime()
        dim(false)
    }

    /** Songs made before the app wrote their inputs into the file get them now. */
    private fun withRecipe(id: String, then: () -> Unit) {
        Thread({ jobs.embedRecipe(id); a.runOnUiThread { if (!a.isDestroyed) then() } }, "yue2-tags").start()
    }

    // ---- Scores ----------------------------------------------------------------------------

    /** Shows a score that can be copied, shared, or put into section 2. */
    private fun showScore(file: File) {
        val abc = try { file.readText() } catch (e: Exception) {
            a.toast("Could not read the score: ${e.message}")
            return
        }
        diag.info("score.show", "score shown", mapOf("abc_chars" to abc.length))
        showText("Score (ABC)", abc, wrap = false, onShare = { share(file) }, a.button("Play melody") { a.playMelody(abc) }) {
            loadScore(abc)
            a.toast("Score loaded into section 2. Style and lyrics are unchanged.")
        }
    }

    /** The words a song was asked to sing, which the model mostly follows. */
    private fun showLyrics(id: String) {
        val lyrics = jobs.library.base(id)?.request?.lyrics ?: return a.toast("This song's inputs were not stored.")
        if (lyrics.isBlank()) return a.toast("This song was made without lyrics.")
        diag.info("lyrics.show", "lyrics shown", mapOf("lyrics_chars" to lyrics.length))
        showText("Lyrics", lyrics, wrap = true, onShare = {
            a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, lyrics)
            }, "Lyrics"))
        }) {
            loadLyrics(lyrics)
            a.toast("Lyrics loaded into section 2. Style and score are unchanged.")
        }
    }

    private fun showText(title: String, body: String, wrap: Boolean, onShare: () -> Unit, vararg extra: View,
                         useLabel: String = "Use in section 2", onUse: () -> Unit) {
        val text = a.output().apply { text = body; setHorizontallyScrolling(!wrap) }
        val buttons = a.row(
            a.button("Copy") {
                a.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText(title, body))
                a.toast("$title copied")
            },
            a.button("Share") { onShare() },
            *extra,
        )
        android.app.AlertDialog.Builder(a)
            .setTitle(title)
            .setView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(a.dp(16), a.dp(8), a.dp(16), 0)
                addView(buttons)
                addView(android.widget.ScrollView(a).apply { addView(text) })
            })
            .setPositiveButton(useLabel) { _, _ -> onUse() }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---- New versions ----------------------------------------------------------------------

    private fun faultText(faults: List<SongFault>, fixed: Boolean) =
        faults.joinToString("") { (if (fixed) "\n🔧 Fixed: " else "\n⚠️ ") + it.describe() } +
            (if (faults.isNotEmpty() && !fixed) "\n“Fix / new ending” makes a corrected version and keeps this one." else "")

    private fun offerFix(s: com.postcog.yue2.runtime.library.SongLibrary.SavedSong) {
        val base = jobs.library.base(s.id)
        if (base == null || base.tokens.isBlank()) return a.toast("This song's music was not stored, so it cannot be changed.")
        android.app.AlertDialog.Builder(a)
            .setTitle("Make a new version")
            .setMessage("“Fix” checks the song against its score and makes it again from the first part that went wrong. “New ending” " +
                "keeps the song up to its last sung line and plays another outro. The new version is a song of its own; this one stays.")
            .setPositiveButton("Fix") { _, _ -> startFix(s, base, false) }
            .setNeutralButton("New ending") { _, _ -> startFix(s, base, true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startFix(s: com.postcog.yue2.runtime.library.SongLibrary.SavedSong, base: com.postcog.yue2.runtime.library.SongLibrary.Base, newEnding: Boolean) {
        val score = try { NativeAbc.parse(base.request.abc.orEmpty()) } catch (_: AbcException) { null }
            ?: return a.toast("This song's score cannot be read, so there is nothing to check it against.")
        val current = options() ?: return
        // As the song was made, with room for an ending; its device settings are today's
        val duration = maxOf(base.durationSeconds ?: 0.0, SongPreflight.lengthCapForScore(score.nominalSeconds.toDouble()).toDouble())
        val opt = current.copy(durationSeconds = duration, steps = s.info?.steps?.takeIf { it > 0 } ?: current.steps, endWithScore = true)
        val plan = EndingPlan.of(base.request, opt)
        if (newEnding && (plan == null || plan.outroStartFrame == 0)) return a.toast("This song's score has no instrumental outro to play again.")
        // Another song runs or waits: this one waits its turn
        if (jobs.generationRunning || jobs.library.queued().isNotEmpty()) return queueFix(s, base, opt, newEnding)
        if (warnIfHot(opt.heat, queue = { queueFix(s, base, opt, newEnding) }) { launchFix(s, base, opt, newEnding) }) return
        launchFix(s, base, opt, newEnding)
    }

    private fun queueFix(s: com.postcog.yue2.runtime.library.SongLibrary.SavedSong, base: com.postcog.yue2.runtime.library.SongLibrary.Base,
                         opt: EngineOptions, newEnding: Boolean) {
        val model = ModelManifest.BACKBONES.firstOrNull { it.fileName == s.info?.backbone } ?: backbone()
        val err = jobs.enqueue(base.request, opt, model, SongFix(base.tokens, newEnding, (System.currentTimeMillis() / 1000 % 100_000).toInt()), s.id)
        diag.info("library.fix", if (err == null) "new version queued" else "not queued", mapOf("id" to s.id, "new_ending" to newEnding, "reason" to err))
        a.toast(err?.let { "Not added: $it" } ?: "Added to the queue (section 4). It starts when the phone is free and cool.")
        render()
    }

    private fun launchFix(s: com.postcog.yue2.runtime.library.SongLibrary.SavedSong, base: com.postcog.yue2.runtime.library.SongLibrary.Base,
                          opt: EngineOptions, newEnding: Boolean) {
        val model = ModelManifest.BACKBONES.firstOrNull { it.fileName == s.info?.backbone } ?: backbone()
        askNotifications()
        val err = jobs.generate(base.request, opt, model, ModelManifest.VAE_F32,
            fix = SongFix(base.tokens, newEnding, (System.currentTimeMillis() / 1000 % 100_000).toInt()), versionOf = s.id)
        diag.info("library.fix", if (err == null) "new version started" else "not started",
            mapOf("id" to s.id, "new_ending" to newEnding, "known_faults" to (s.info?.faults?.size ?: 0), "reason" to err))
        a.toast(if (err != null) "Not started: $err" else "Started. Progress appears in section 4.")
        if (err == null) a.player.stop()
        render()
    }

    private fun offerTranscription(audio: File) {
        android.app.AlertDialog.Builder(a)
            .setMessage("This song was made without a score. Write one down from its audio? It runs on the CPU and takes several minutes.")
            .setPositiveButton("Write score") { _, _ -> transcribe(android.net.Uri.fromFile(audio)) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Starts writing the score of a recording; the result appears in section 4. */
    fun transcribe(recording: android.net.Uri) {
        askNotifications()
        val err = jobs.transcribe(recording, THREADS[threadsSpinner.selectedItemPosition])
        if (err != null) {
            diag.warn("transcribe", "not started", mapOf("reason" to err))
            a.toast("Not started: $err")
        } else {
            a.player.stop()
            a.toast("Started. Progress and the score appear in section 4.")
        }
        render()
    }

    private fun showDetails(s: com.postcog.yue2.runtime.library.SongLibrary.SavedSong) {
        val details = com.postcog.yue2.runtime.library.SongDetails.of(s.id, s.info, jobs.library.base(s.id), s.audio.extension)
        val text = com.postcog.yue2.runtime.library.SongDetails.text(details)
        diag.info("library.details", "song details shown", mapOf("id" to s.id, "items" to details.size))
        val play = a.button("Play / stop") { a.player.toggle(s.audio) }
        val score = jobs.library.base(s.id)?.request?.abc
        showText("Song details", text, wrap = true, onShare = {
            a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }, "Song details"))
        }, play, *(if (score != null) arrayOf(a.button("Play melody") { a.playMelody(score) }) else emptyArray()),
            useLabel = "Use in app") { useAsBase(s.id) }
    }

    /** Title, artist, album and the other usual tags, plus fields of the user's own. Saved in the record and the audio file. */
    private fun editTags(s: com.postcog.yue2.runtime.library.SongLibrary.SavedSong) {
        val now = s.info?.songTags() ?: com.postcog.yue2.core.song.SongTags(jobs.library.title(s))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(16), a.dp(8), a.dp(16), 0) }
        val fields = com.postcog.yue2.core.song.SongTags.FIELDS.associateWith { f ->
            a.input(f.label, if (f.vorbis == "COMMENT") 3 else 1).apply {
                if (f.vorbis != "COMMENT") { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS; isSingleLine = true }
                if (f.vorbis in setOf("TRACKNUMBER", "DISCNUMBER", "DATE")) inputType = InputType.TYPE_CLASS_DATETIME
                setText(f.get(now))
            }.also { col.addView(labelled(f.label, it)) }
        }
        col.addView(a.note("Your own fields: a name (letters, digits, spaces, _ . -) and a value. Leave the name empty to remove one."))
        val custom = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }.also { col.addView(it) }
        fun addRow(k: String, v: String) {
            custom.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(a.input("Name", 1).apply { inputType = InputType.TYPE_CLASS_TEXT; isSingleLine = true; setText(k) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(a.input("Value", 1).apply { setText(v) }, LinearLayout.LayoutParams(0, -2, 2f))
            })
        }
        now.custom.forEach { (k, v) -> addRow(k, v) }
        col.addView(a.button("Add field") { addRow("", "") })
        col.addView(a.note("The tags go into this app's copy of the song. A copy saved to Music or shared earlier keeps its old tags: save or share it again."))
        val dialog = android.app.AlertDialog.Builder(a)
            .setTitle("Edit tags")
            .setView(android.widget.ScrollView(a).apply { addView(col) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pairs = (0 until custom.childCount).map { i ->
                val row = custom.getChildAt(i) as LinearLayout
                (row.getChildAt(0) as EditText).text.toString().trim() to (row.getChildAt(1) as EditText).text.toString()
            }.filter { it.first.isNotEmpty() }
            fun value(f: com.postcog.yue2.core.song.SongTags.Field) = fields.getValue(f).text.toString().trim()
            val byLabel = com.postcog.yue2.core.song.SongTags.FIELDS.associate { it.vorbis to value(it) }
            val bad = pairs.map { it.first }.firstOrNull { !com.postcog.yue2.core.song.SongTags.validKey(it) }
            when {
                byLabel.getValue("TITLE").isEmpty() -> a.toast("The song needs a title.")
                bad != null -> a.toast("“$bad” cannot be a field name: use letters, digits, spaces, _ . or -, and not a name above.")
                pairs.map { it.first.lowercase() }.toSet().size < pairs.size -> a.toast("Each field name can be used once.")
                else -> {
                    val tags = com.postcog.yue2.core.song.SongTags(byLabel.getValue("TITLE"), byLabel.getValue("ARTIST"), byLabel.getValue("ALBUM"),
                        byLabel.getValue("ALBUMARTIST"), byLabel.getValue("TRACKNUMBER"), byLabel.getValue("DISCNUMBER"), byLabel.getValue("DATE"),
                        byLabel.getValue("GENRE"), byLabel.getValue("COMPOSER"), byLabel.getValue("COMMENT"), pairs.toMap())
                    dialog.dismiss()
                    Thread({
                        val error = runCatching { jobs.library.retag(s.id, tags) }.exceptionOrNull()
                        diag.info("library.tags", if (error == null) "tags saved" else "tags not saved",
                            mapOf("id" to s.id, "fields" to tags.filled().size, "own_fields" to tags.custom.size, "error" to error?.javaClass?.simpleName))
                        a.runOnUiThread {
                            if (a.isDestroyed) return@runOnUiThread
                            a.toast(if (error == null) "Saved" else "Not saved: ${error.message}")
                            renderLibrary(force = true)
                        }
                    }, "yue2-tags").start()
                }
            }
        }
    }

    private fun useAsBase(id: String) {
        val base = jobs.library.base(id) ?: return a.toast("This song's inputs were not stored.")
        val info = jobs.library.list().firstOrNull { it.id == id }?.info
        android.app.AlertDialog.Builder(a)
            .setMessage("Replace the style, lyrics, score, mode and seed in section 2, and the length, flow steps and model in section 4, with this song's?")
            .setPositiveButton("Replace") { _, _ ->
                loadSong(base.request)
                base.durationSeconds?.let { durationIn.setText(ceil(it).toInt().toString()) }
                info?.steps?.takeIf { it > 0 }?.let { stepsIn.setText(it.toString()) }
                ModelManifest.BACKBONES.indexOfFirst { it.fileName == info?.backbone }.takeIf { it >= 0 }?.let { backboneSpinner.setSelection(it) }
                diag.info("library.base", "song loaded as base", mapOf("id" to id))
                a.toast("Loaded into sections 2 and 4. Generate makes it again; change something for a variation.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteSong(id: String, date: String) {
        android.app.AlertDialog.Builder(a)
            .setMessage("Delete the song from $date? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                a.player.stop()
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
            endWithScore = endBox.isChecked,
            faults = faults(),
            heat = heat(),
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

    private fun generate(queue: Boolean = false) {
        val result = preflight()
        if (!result.ok || result.request == null) {
            genOut.text = "❌ The song is not ready: tap “Check song” in section 2."
            diag.warn("generate", "blocked by preflight", mapOf("summary" to result.summary()))
            return
        }
        val opt = options() ?: return
        estimate()
        if (queue) {
            val err = jobs.enqueue(result.request!!, opt, backbone())
            diag.info("generate.queue", if (err == null) "added to the queue" else "not added", mapOf("reason" to err))
            a.toast(err?.let { "Not added: $it" } ?: "Added to the queue. It starts when the phone is cool.")
            askNotifications()
            render()
            return
        }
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
        if (jobs.generationRunning) return enqueueNow(request, opt)
        if (warnIfHot(opt.heat, queue = { enqueueNow(request, opt) }) { launch(request, opt) }) return
        launch(request, opt)
    }

    private fun enqueueNow(request: SongRequest, opt: EngineOptions) {
        val err = jobs.enqueue(request, opt, backbone())
        a.toast(err?.let { "Not added: $it" } ?: "Added to the queue. It starts when the phone is free and cool.")
        render()
    }

    /** Android's thermal status is moderate or worse: says so, and runs [go] if the user still wants to, or [queue] to let it wait. */
    private fun warnIfHot(mode: HeatMode, queue: (() -> Unit)? = null, go: () -> Unit): Boolean {
        val status = if (Build.VERSION.SDK_INT >= 29) a.getSystemService(android.os.PowerManager::class.java).currentThermalStatus else 0
        if (status < android.os.PowerManager.THERMAL_STATUS_MODERATE || jobs.generationRunning) return false
        diag.info("generate.heat_warning", "the phone is hot before the start", mapOf("thermal_status" to status, "heat" to mode.wire))
        android.app.AlertDialog.Builder(a)
            .setTitle("The phone is hot")
            .setMessage("Android reports heat, probably from an earlier song. Waiting ten minutes or so is better for the phone. " +
                (if (mode == HeatMode.FULL) "The heat setting is “full speed”, so it will get hotter." else "If you start now, the engine will rest along the way, so the song takes longer."))
            .setPositiveButton("Start anyway") { _, _ -> go() }
            .apply { if (queue != null) setNeutralButton("Add to queue") { _, _ -> queue() } }
            .setNegativeButton(if (queue != null) "Cancel" else "Wait", null)
            .show()
        return true
    }

    private fun launch(request: SongRequest, opt: EngineOptions) {
        askNotifications()
        val err = jobs.generate(request, opt, backbone(), ModelManifest.VAE_F32)
        if (err != null) {
            genOut.text = "❌ $err"
            diag.warn("generate", "not started", mapOf("reason" to err))
        }
        a.player.stop()
        render()
    }

    private fun speedTest() {
        val threads = THREADS[threadsSpinner.selectedItemPosition]
        val req = SongRequest(com.postcog.yue2.core.Samples.STYLE, com.postcog.yue2.core.Samples.LYRICS,
            com.postcog.yue2.core.protocol.Cot.FULL, abc = com.postcog.yue2.core.Samples.ABC)
        val opt = EngineOptions(durationSeconds = 5.0, steps = 8, outputFormat = "mp3", cpuThreads = threads, device = device(),
            powerMode = powerMode(), npuSessions = sessions(), heat = HeatMode.FULL) // a measurement: no rests
        diag.info("speed_test", "quick speed test", mapOf("cpu_threads" to threads, "device" to device().wire,
            "power_mode" to powerMode().wire, "npu_sessions" to sessions().wire, "backbone" to backbone().id))
        val err = jobs.generate(req, opt, backbone(), ModelManifest.VAE_F32, speedTest = true)
        if (err != null) genOut.text = "❌ $err"
        a.player.stop()
        render()
    }

    private fun playOrStop() { jobs.generation?.result?.audio?.let { a.player.toggle(it) } }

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
        /** How long a touch keeps the screen lit while the engine rests. */
        const val LIT_MS = 20_000L
        val THERMAL = listOf("no heat", "light", "moderate", "severe", "critical", "emergency", "shutdown")
        /** Songs listed before "Show all". */
        const val LIBRARY_FIRST = 8
    }
}
