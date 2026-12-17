package com.postcog.yue2.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.postcog.yue2.core.Samples
import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.MidiFile
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.diag.Json
import com.postcog.yue2.core.preflight.Severity
import com.postcog.yue2.core.preflight.SongPreflight
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.song.AudioTags
import com.postcog.yue2.runtime.DeviceProbe
import com.postcog.yue2.runtime.DiagnosticsStore
import com.postcog.yue2.runtime.NpuProbe
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * The test bench: device check, song input with ABC checks, and diagnostics export. Every
 * action is a diagnostics step, so the exported log shows what was done and what came of it.
 */
class MainActivity : Activity() {
    private val store: DiagnosticsStore get() = (application as LabApp).store
    private val diag get() = store.diagnostics
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var deviceOut: TextView
    private lateinit var cotSpinner: Spinner
    private lateinit var seedIn: EditText
    private lateinit var styleIn: EditText
    private lateinit var lyricsIn: EditText
    private lateinit var abcIn: EditText
    private lateinit var songOut: TextView
    private lateinit var diagOut: TextView

    private lateinit var engine: EngineSections
    internal lateinit var player: PlayerBar
    private var lastDeviceReport: Map<String, Any?>? = null

    private val prefs by lazy { getSharedPreferences("song", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "YuE2 Lab"
        setContentView(buildUi())
        restoreInputs()
        refreshDiagStatus()
        diag.info("ui", "Main screen shown")
    }

    override fun onResume() {
        super.onResume()
        engine.onResume()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::engine.isInitialized) engine.onTouch()
    }

    override fun onPause() {
        super.onPause()
        saveInputs()
        engine.onPause()
    }

    override fun onDestroy() {
        engine.onDestroy()
        worker.shutdown()
        super.onDestroy()
    }

    // ---- UI construction -------------------------------------------------------------------

    internal fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    internal fun heading(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    }

    internal fun note(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        alpha = 0.75f
    }

    internal fun output() = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextIsSelectable(true)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        setBackgroundColor(0x11000000)
    }

    internal fun input(hint: String, lines: Int, mono: Boolean = false, wrap: Boolean = true) = EditText(this).apply {
        this.hint = hint
        minLines = lines
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if (mono) typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (mono) 12f else 15f)
        if (!wrap) setHorizontallyScrolling(true)
    }

    internal fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    internal fun row(vararg views: View) = FlowRow(this, dp(4)).apply {
        views.forEach { addView(it) }
    }

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(32))
        }
        col.addView(note("Build ${BuildConfig.BUILD_NUMBER} (${BuildConfig.GIT_SHA}) · ${BuildConfig.VERSION_NAME}\nSession ${store.sessionId}"))

        col.addView(heading("1. Device check"))
        col.addView(note("Reads the chip, memory and NPU (Hexagon) capabilities. Nothing runs on the NPU yet."))
        col.addView(row(button("Run device check") { runDeviceCheck() }))
        deviceOut = output().also { col.addView(it) }

        col.addView(heading("2. Song"))
        col.addView(note("Mode: full = follow your ABC melody and chords; melody = follow a chord-free ABC; off = no score."))
        cotSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, Cot.entries.map { it.wire })
            setSelection(Cot.FULL.ordinal)
        }
        seedIn = input("Seed", 1).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("831001") }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(cotSpinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(seedIn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        styleIn = input("Style: genre, instruments, voice, language, tempo", 2).also { col.addView(it) }
        lyricsIn = input("Lyrics with [Verse] / [Chorus] tags", 6).also { col.addView(it) }
        col.addView(row(button("Open lyrics file") { pick(REQ_LYRICS) }))
        abcIn = input("ABC score (YuE2 native two-voice format)", 8, mono = true, wrap = false).also { col.addView(it) }
        col.addView(row(
            button("Open ABC file") { pick(REQ_ABC) },
            button("Score from a recording…") { pickRecording() },
            button("Load sample song") { loadSample() },
        ))
        col.addView(row(
            button("Play / stop melody") { playMelody(abcIn.text.toString()) },
            button("Song file made here…") { pickSong() },
        ))
        col.addView(note("Play melody: hear the score on simple instruments before the song is made: the vocal line as a flute, the " +
            "instrument line as a piano, the chords as strings. It runs on your phone's own synthesizer at once, without the model."))
        col.addView(note("Score from a recording: listens to a song file on your phone and writes its melody and chords as ABC, " +
            "to use as a base. Needs the two optional files in section 3."))
        col.addView(row(
            button("Check song") { checkSong() },
            button("Strip chords (for melody mode)") { stripChords() },
            button("Show prompt") { showPrompt() },
        ))
        songOut = output().also { col.addView(it) }

        engine = EngineSections(this, {
            EngineSections.SongInput(styleIn.text.toString(), lyricsIn.text.toString(), currentCot(), currentSeed(), abcIn.text.toString())
        }, ::loadRequest, ::loadScore, ::loadLyrics)
        engine.build(col)

        col.addView(heading("6. Diagnostics"))
        col.addView(note("Every step above is logged. Send the log back so we can see what happened on your phone."))
        col.addView(row(
            button("Copy log") { copyLog() },
            button("Share log file") { shareLog() },
            button("Save to Downloads") { saveLogToDownloads() },
        ))
        col.addView(row(button("Show recent events") { showRecentEvents() }))
        diagOut = output().also { col.addView(it) }

        player = PlayerBar(this, diag)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(this@MainActivity).apply { addView(col) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(player.view)
            setOnApplyWindowInsetsListener { v, insets ->
                // Target SDK 35+ draws edge to edge: keep content clear of the system bars and keyboard.
                val bars = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                } else {
                    null
                }
                if (bars != null) v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
    }

    // ---- Device check ----------------------------------------------------------------------

    private fun runDeviceCheck() {
        deviceOut.text = "Checking…"
        worker.execute {
            val text = try {
                val npu = diag.step("npu_probe") {
                    NpuProbe.query().also { r ->
                        put("fastrpc_available", r.fastRpcAvailable)
                        put("hexagon_arch", r.hexagonArch)
                        put("unsigned_pd", r.unsignedPd)
                        put("hmx_reported", r.hmxReported)
                        put("hvx_contexts", r.hvxContexts)
                        put("vtcm_bytes", r.vtcmBytes)
                        put("error", r.error)
                    }
                }
                val report = diag.step("device_probe") {
                    DeviceProbe.collect(this@MainActivity, npu).also { r ->
                        put("report", r.data)
                        put("verdict", r.verdict)
                    }
                }
                lastDeviceReport = report.data
                report.verdict.joinToString("\n") + "\n\n" + pretty(report.data)
            } catch (t: Throwable) {
                "Device check failed: $t"
            }
            runOnUiThread {
                deviceOut.text = text
                refreshDiagStatus()
            }
        }
    }

    private fun pretty(map: Map<String, Any?>): String = map.entries.joinToString("\n") { (k, v) ->
        when (v) {
            is Map<*, *> -> "$k:\n" + v.entries.joinToString("\n") { (k2, v2) -> "  $k2: ${Json.write(v2)}" }
            else -> "$k: ${Json.write(v)}"
        }
    }

    // ---- Song ------------------------------------------------------------------------------

    private fun currentCot() = Cot.entries[cotSpinner.selectedItemPosition]

    private fun currentSeed(): Long? = seedIn.text.toString().trim().toLongOrNull()

    private fun sha(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    private fun inputSummary() = linkedMapOf<String, Any?>(
        "cot" to currentCot().wire,
        "seed" to seedIn.text.toString(),
        "style_chars" to styleIn.text.length,
        "lyrics_chars" to lyricsIn.text.length,
        "lyrics_sha" to sha(lyricsIn.text.toString()),
        "abc_chars" to abcIn.text.length,
        "abc_sha" to sha(abcIn.text.toString()),
    )

    private fun checkSong() {
        val text = try {
            diag.step("song_check", inputSummary()) {
                val seed = currentSeed() ?: throw IllegalArgumentException("Seed must be a whole number")
                val result = SongPreflight.check(
                    style = styleIn.text.toString(),
                    lyrics = lyricsIn.text.toString(),
                    cot = currentCot(),
                    seed = seed,
                    abc = abcIn.text.toString(),
                )
                put("summary", result.summary())
                val lines = ArrayList<String>()
                lines += if (result.ok) "✅ Ready: nothing blocks generation" else "❌ Not ready: fix the errors below"
                for (f in result.findings) {
                    val mark = when (f.severity) {
                        Severity.ERROR -> "❌"
                        Severity.WARNING -> "⚠️"
                        Severity.INFO -> "ℹ️"
                    }
                    lines += "$mark ${f.message}"
                }
                val l = result.lyrics
                lines += "Lyrics: ${l.sections.joinToString { "[${it.tag}] ${it.lines.size}" }} · ${l.sungLineCount} lines · ${l.wordCount} words"
                lines.joinToString("\n")
            }
        } catch (e: IllegalArgumentException) {
            "❌ ${e.message}"
        }
        songOut.text = text
        refreshDiagStatus()
    }

    private fun stripChords() {
        val source = abcIn.text.toString()
        val text = try {
            diag.step("abc_strip_chords", mapOf("abc_sha" to sha(source))) {
                val stripped = NativeAbc.stripChords(source)
                put("result_sha", sha(stripped))
                abcIn.setText(stripped)
                cotSpinner.setSelection(Cot.MELODY.ordinal)
                "Chords removed; the melody was checked note for note and is unchanged. Mode set to melody."
            }
        } catch (e: AbcException) {
            "❌ Could not strip chords: ${e.message}"
        }
        songOut.text = text
        refreshDiagStatus()
    }

    private fun showPrompt() {
        val text = try {
            diag.step("prompt_preview", inputSummary()) {
                val result = SongPreflight.check(
                    styleIn.text.toString(), lyricsIn.text.toString(), currentCot(), currentSeed() ?: 0, abcIn.text.toString(),
                )
                val req = result.request ?: throw IllegalArgumentException(result.findings.firstOrNull()?.message ?: "invalid request")
                put("prompt_chars", req.text().length)
                "The model reads this text, then " +
                    (if (req.abc != null) "your ABC score, then sings it:" else if (req.cot == Cot.OFF) "goes straight to audio:" else "writes its own score:") +
                    "\n\n" + req.text()
            }
        } catch (e: IllegalArgumentException) {
            "❌ ${e.message}"
        }
        songOut.text = text
    }

    private fun loadRequest(r: com.postcog.yue2.core.protocol.SongRequest) {
        styleIn.setText(r.style)
        lyricsIn.setText(r.lyrics)
        abcIn.setText(r.abc.orEmpty())
        cotSpinner.setSelection(r.cot.ordinal)
        seedIn.setText(r.seed.toString())
        songOut.text = "Loaded from My songs. Tap “Check song”."
    }

    private fun loadScore(abc: String) {
        abcIn.setText(abc)
        cotSpinner.setSelection(Cot.FULL.ordinal)
        songOut.text = "Score loaded. Tap “Check song”."
    }

    private fun loadLyrics(lyrics: String) {
        lyricsIn.setText(lyrics)
        songOut.text = "Lyrics loaded. Tap “Check song”."
    }

    private fun pickRecording() {
        diag.info("file_pick", "Opening file picker", mapOf("for" to "recording"))
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }, REQ_RECORDING)
    }

    /** Plays the score as MIDI on the phone's synthesizer. */
    internal fun playMelody(abc: String) {
        val score = try {
            NativeAbc.parse(abc)
        } catch (e: AbcException) {
            songOut.text = "❌ This score cannot be played: ${e.message}"
            return toast("The score has a mistake, so it cannot be played: ${e.message}")
        }
        if (score.voices.values.all { it.notes.isEmpty() && it.chords.isEmpty() }) return toast("The score has no notes.")
        val file = java.io.File(cacheDir, "melody-${sha(abc)}.mid")
        cacheDir.listFiles { f -> f.name.startsWith("melody-") && f != file }?.forEach { it.delete() }
        if (!file.isFile) file.writeBytes(MidiFile.of(score))
        player.toggle(file)
    }

    private fun pickSong() {
        diag.info("file_pick", "Opening file picker", mapOf("for" to "song"))
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }, REQ_SONG)
    }

    /** Loads the inputs a song made by this app carries in its file. */
    private fun loadSongFile(uri: Uri) {
        worker.execute {
            val recipe = runCatching { contentResolver.openInputStream(uri)!!.use(AudioTags::read) }.getOrNull()
            val base = recipe?.let { (application as LabApp).jobs.library.baseFromRecipe(it) }
            diag.info("song_file", if (base == null) "no inputs found" else "inputs loaded", mapOf("recipe_chars" to recipe?.length))
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (base == null) songOut.text = "❌ This file does not carry a YuE2 Lab song's inputs. Only songs saved or shared by this app do."
                else { loadRequest(base.request); songOut.text = "Style, lyrics, score, mode and seed loaded from the file. Tap “Check song”." }
            }
        }
    }

    private fun loadSample() {
        diag.step("load_sample") {
            styleIn.setText(Samples.STYLE)
            lyricsIn.setText(Samples.LYRICS)
            abcIn.setText(Samples.ABC)
            cotSpinner.setSelection(Cot.FULL.ordinal)
        }
        songOut.text = "Sample loaded. Tap “Check song”."
    }

    internal fun pickModelFile() {
        diag.info("file_pick", "Opening file picker", mapOf("for" to "model"))
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }, REQ_MODEL)
    }

    private fun pick(requestCode: Int) {
        diag.info("file_pick", "Opening file picker", mapOf("for" to if (requestCode == REQ_ABC) "abc" else "lyrics"))
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*" // .abc files rarely have a registered type
        }
        startActivityForResult(intent, requestCode)
    }

    @Deprecated("Framework Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            diag.info("file_pick", "Picker closed without a file")
            return
        }
        if (requestCode == REQ_MODEL) {
            diag.info("file_pick", "model file chosen", mapOf("name" to displayName(uri)))
            (application as LabApp).jobs.import(uri)
            return
        }
        if (requestCode == REQ_SONG) {
            loadSongFile(uri)
            return
        }
        if (requestCode == REQ_RECORDING) {
            engine.transcribe(uri)
            return
        }
        try {
            val text = diag.step("file_read", mapOf("for" to if (requestCode == REQ_ABC) "abc" else "lyrics")) {
                put("name", displayName(uri))
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                put("bytes", bytes.size)
                require(bytes.size <= 2_000_000) { "File is larger than 2 MB" }
                String(bytes, Charsets.UTF_8).removePrefix("\uFEFF").also { put("sha", sha(it)) }
            }
            if (requestCode == REQ_ABC) abcIn.setText(text) else lyricsIn.setText(text)
            songOut.text = "Loaded ${displayName(uri)}. Tap “Check song”."
        } catch (t: Throwable) {
            songOut.text = "❌ Could not read the file: ${t.message}"
        }
        refreshDiagStatus()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun saveInputs() {
        prefs.edit()
            .putInt("cot", cotSpinner.selectedItemPosition)
            .putString("seed", seedIn.text.toString())
            .putString("style", styleIn.text.toString())
            .putString("lyrics", lyricsIn.text.toString())
            .putString("abc", abcIn.text.toString())
            .apply()
    }

    private fun restoreInputs() {
        cotSpinner.setSelection(prefs.getInt("cot", Cot.FULL.ordinal).coerceIn(0, Cot.entries.size - 1))
        prefs.getString("seed", null)?.let { seedIn.setText(it) }
        styleIn.setText(prefs.getString("style", ""))
        lyricsIn.setText(prefs.getString("lyrics", ""))
        abcIn.setText(prefs.getString("abc", ""))
    }

    // ---- Diagnostics -----------------------------------------------------------------------

    private fun refreshDiagStatus() {
        val prev = runCatching { store.previousSession() }.getOrNull()
        val events = store.memory.snapshot()
        diagOut.text = buildString {
            append("This session: ${events.size} events, ${events.count { it.level.name == "ERROR" }} errors\n")
            append("Log file: ${store.sessionFile.name}\n")
            append(
                when {
                    prev == null -> "Previous session: none"
                    prev.endedCleanly -> "Previous session: ended cleanly"
                    else -> "Previous session: did NOT end cleanly (unfinished: ${prev.unfinishedSteps}, crashes: ${prev.crashes}); it is included in the log you send"
                },
            )
        }
    }

    private fun extraFiles(): Map<String, String> = buildMap {
        put("build.json", Json.write(linkedMapOf("version" to BuildConfig.VERSION_NAME, "build" to BuildConfig.BUILD_NUMBER, "commit" to BuildConfig.GIT_SHA)))
        lastDeviceReport?.let { put("device.json", Json.write(it)) }
    }

    private fun copyLog() {
        diag.info("diag_export", "Copy log to clipboard")
        val text = store.textForSharing()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("YuE2 Lab diagnostics", text))
        toast("Log copied (${text.length / 1024} KB). Paste it into the chat.")
        refreshDiagStatus()
    }

    private fun shareLog() {
        try {
            val zip = diag.step("diag_export", mapOf("as" to "share_zip")) {
                store.exportZip(extraFiles()).also { put("bytes", it.length()) }
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.files", zip)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "YuE2 Lab diagnostics ${store.sessionId}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "Share diagnostics"))
        } catch (t: Throwable) {
            toast("Could not share: ${t.message}")
        }
        refreshDiagStatus()
    }

    private fun saveLogToDownloads() {
        if (Build.VERSION.SDK_INT < 29) {
            toast("Needs Android 10+; use Share instead")
            return
        }
        try {
            val name = diag.step("diag_export", mapOf("as" to "downloads")) {
                val zip = store.exportZip(extraFiles())
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, zip.name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(uri)!!.use { out -> zip.inputStream().use { it.copyTo(out) } }
                put("name", zip.name)
                zip.name
            }
            toast("Saved to Downloads: $name")
        } catch (t: Throwable) {
            toast("Could not save: ${t.message}")
        }
        refreshDiagStatus()
    }

    private fun showRecentEvents() {
        val lines = store.memory.snapshot().takeLast(60).joinToString("\n") { e ->
            "${e.seq} ${e.level.name.first()} ${e.step}/${e.phase}${e.durationMs?.let { " ${it}ms" } ?: ""} ${e.message}"
        }
        AlertDialog.Builder(this)
            .setTitle("Recent events")
            .setMessage(lines.ifEmpty { "(none)" })
            .setPositiveButton("Close", null)
            .show()
    }

    internal fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val REQ_ABC = 1
        const val REQ_LYRICS = 2
        const val REQ_MODEL = 3
        const val REQ_RECORDING = 4
        const val REQ_SONG = 5
    }
}
