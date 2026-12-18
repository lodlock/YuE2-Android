package com.postcog.yue2.runtime.library

import com.postcog.yue2.core.engine.ComputeDevice
import com.postcog.yue2.core.engine.EngineOptions
import com.postcog.yue2.core.engine.FaultMode
import com.postcog.yue2.core.engine.HeatMode
import com.postcog.yue2.core.engine.NpuPowerMode
import com.postcog.yue2.core.engine.NpuSessions
import com.postcog.yue2.core.engine.SongFault
import com.postcog.yue2.core.engine.SongFix
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import com.postcog.yue2.core.song.AudioTags
import com.postcog.yue2.core.song.SongTags
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The songs the engine has finished, one folder each under the app's outputs folder:
 * `song.<mp3|wav|flac>`, `song.abc` (the score), `song.json` (yue2.cpp's replay request: style,
 * lyrics, score, seeds and the music tokens) and `info.json` (written by [record]). Songs made
 * before info.json existed are listed too. The folder is the record; there is no separate index.
 *
 * While a song is being made its folder holds `job.json` (everything needed to start the job again) and the
 * engine's checkpoints (`song.*.ckpt`, see yue2_checkpoint.h). A folder that still has them afterwards is an
 * unfinished song ([unfinished]): starting the same job with the same folder goes on from the last checkpoint.
 */
public class SongLibrary(private val root: File) {
    /** Job settings that the replay request does not hold. */
    public data class Info(
        val title: String,
        val seconds: Double,
        val backbone: String,
        val device: String,
        val steps: Int,
        val endedItself: Boolean,
        val speedTest: Boolean = false,
        /** Where the song left its score, and whether those parts were drawn again. */
        val faults: List<SongFault> = emptyList(),
        val faultsFixed: Boolean = false,
        /** The song this one is a new version of. */
        val versionOf: String? = null,
        /** Whether the model wrote the score itself; null for songs made before this was kept. */
        val scoreGenerated: Boolean? = null,
        /** How long the last run of its job took, and how much of it was rest for heat. */
        val madeInSeconds: Double? = null,
        val restedSeconds: Double = 0.0,
        /** Tags the user set, besides [title]; null: none yet. Their title is [title]. */
        val tags: SongTags? = null,
    ) {
        /** The tags the song's file carries, title included. */
        public fun songTags(): SongTags = (tags ?: SongTags(title)).copy(title = title)
    }

    public data class SavedSong(val id: String, val audio: File, val score: File?, val seconds: Double, val info: Info?)

    /** What "use as base" loads back into the song and generate sections. */
    public data class Base(val request: SongRequest, val durationSeconds: Double?, val tokens: String = "")

    /** Everything a job was started with. */
    public data class Job(val request: SongRequest, val options: EngineOptions, val backbone: String, val fix: SongFix?, val versionOf: String?)

    /** How far an unfinished song got: [musicSeconds] of music written, [soundSteps] flow steps done. */
    public data class UnfinishedSong(val id: String, val job: Job, val musicSeconds: Double, val musicDone: Boolean, val soundSteps: Int)

    /** Writes the job's file; [queued] marks a song that waits for its turn ([queued]) and has not started. */
    public fun openJob(id: String, job: Job, queued: Boolean = false) {
        val dir = folder(id).apply { mkdirs() }
        val o = job.options
        val json = JSONObject()
            .put("style", job.request.style).put("lyrics", job.request.lyrics).put("cot", job.request.cot.wire)
            .put("seed", job.request.seed).putOpt("abc", job.request.abc).putOpt("cfg_scale", job.request.cfgScale)
            .put("duration", o.durationSeconds).put("steps", o.steps).put("format", o.outputFormat).put("threads", o.cpuThreads)
            .put("device", o.device.wire).put("power_mode", o.powerMode.wire).put("npu_sessions", o.npuSessions.wire)
            .put("end_with_score", o.endWithScore).put("faults", o.faults.wire).put("heat", o.heat.wire)
            .put("backbone", job.backbone).putOpt("version_of", job.versionOf)
        job.fix?.let { json.put("fix", JSONObject().put("tokens", it.tokens).put("new_ending", it.newEnding).put("variant", it.variant)) }
        val temp = dir.resolve("$JOB.tmp")
        temp.writeText(json.toString())
        check(temp.renameTo(dir.resolve(JOB))) { "cannot write the job file" }
        if (queued) dir.resolve(QUEUED).writeText("") else dir.resolve(QUEUED).delete()
    }

    /** Songs waiting in the queue, in the order they were added. */
    public fun queued(): List<Pair<String, Job>> = root.listFiles { f -> f.isDirectory && ID.matches(f.name) && f.resolve(QUEUED).isFile }.orEmpty()
        .sortedBy { it.name }.mapNotNull { dir -> readJob(dir)?.let { dir.name to it } }

    /** A folder name for a new song that no other song has; the folder is made at once. */
    @Synchronized
    public fun newId(now: Long = System.currentTimeMillis()): String {
        val format = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
        var t = now
        while (root.resolve(format.format(java.util.Date(t))).exists()) t += 1000
        return format.format(java.util.Date(t)).also { root.resolve(it).mkdirs() }
    }

    /** The job is over for good: removes its job file and checkpoints, and the folder if nothing else is in it. */
    public fun closeJob(id: String) {
        val dir = folder(id)
        dir.listFiles { f -> f.name.startsWith(JOB) || f.name.contains(".ckpt") }.orEmpty().forEach { it.delete() }
        if (dir.isDirectory && dir.list().isNullOrEmpty()) dir.delete()
    }

    /** Whether the engine has saved anything of this job that it could go on from. */
    public fun hasCheckpoint(id: String): Boolean =
        folder(id).let { d -> d.resolve(JOB).isFile && CHECKPOINTS.any { d.resolve("song.$it.ckpt").isFile } }

    /** Songs whose job was paused, cancelled, failed, or lost its process, newest first. Before the first checkpoint nothing is made yet. */
    public fun unfinished(): List<UnfinishedSong> = root.listFiles { f -> f.isDirectory && ID.matches(f.name) }.orEmpty()
        .sortedByDescending { it.name }
        .filterNot { it.resolve(QUEUED).isFile }
        .mapNotNull { dir ->
            val job = readJob(dir) ?: return@mapNotNull null
            val music = dir.resolve("song.music.ckpt")
            val head = checkpointHead(music)
            UnfinishedSong(dir.name, job, (head?.second ?: 0L) / 4 / 25.0, head != null && head.first != 0L,
                checkpointHead(dir.resolve("song.sound.ckpt"))?.first?.toInt() ?: 0)
        }

    /** The first header value and the data size of a checkpoint (yue2_checkpoint_write), or null. */
    private fun checkpointHead(file: File): Pair<Long, Long>? = try {
        val bytes = ByteArray(36)
        file.inputStream().use { s -> var n = 0; while (n < 36) { val r = s.read(bytes, n, 36 - n); require(r > 0); n += r } }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN) // magic 4, key 8, header count 8, data bytes 8, header
        require(b.getInt(0) == 0x314b4359)
        b.getLong(28) to b.getLong(20)
    } catch (_: Exception) {
        null
    }

    private fun readJob(dir: File): Job? = try {
        val o = JSONObject(dir.resolve(JOB).readText())
        val cot = Cot.entries.first { it.wire == o.getString("cot") }
        Job(
            SongRequest(o.getString("style"), o.getString("lyrics"), cot, o.getLong("seed"),
                if (o.has("abc")) o.getString("abc") else null, if (o.has("cfg_scale")) o.getDouble("cfg_scale") else null),
            EngineOptions(o.getDouble("duration"), o.getInt("steps"), o.getString("format"), o.getInt("threads"),
                ComputeDevice.fromWire(o.getString("device")), NpuPowerMode.fromWire(o.getString("power_mode")),
                NpuSessions.fromWire(o.getString("npu_sessions")), o.getBoolean("end_with_score"),
                FaultMode.fromWire(o.getString("faults")), HeatMode.fromWire(o.getString("heat"))),
            o.getString("backbone"),
            o.optJSONObject("fix")?.let { SongFix(it.getString("tokens"), it.getBoolean("new_ending"), it.getInt("variant")) },
            o.optString("version_of", "").ifEmpty { null },
        )
    } catch (_: Exception) {
        null
    }

    public fun record(id: String, info: Info) {
        folder(id).resolve(INFO).writeText(
            JSONObject().put("title", info.title).put("seconds", info.seconds).put("backbone", info.backbone)
                .put("device", info.device).put("steps", info.steps).put("ended_itself", info.endedItself)
                .put("speed_test", info.speedTest)
                .put("faults", JSONArray(info.faults.map { JSONObject().put("kind", it.kind).put("at", it.seconds) }))
                .put("faults_fixed", info.faultsFixed).putOpt("version_of", info.versionOf)
                .putOpt("score_generated", info.scoreGenerated).putOpt("made_in_s", info.madeInSeconds).put("rested_s", info.restedSeconds)
                .putOpt("tags", info.tags?.let(::tagsJson)).toString(),
        )
    }

    /** Every folder that holds audio and no unfinished job, newest first (folder names are timestamps). */
    public fun list(): List<SavedSong> = root.listFiles { f -> f.isDirectory && ID.matches(f.name) }.orEmpty()
        .sortedByDescending { it.name }
        .filterNot { it.resolve(JOB).isFile } // audio half written
        .mapNotNull { dir ->
            val audio = AUDIO.map { dir.resolve("song.$it") }.firstOrNull { it.isFile && it.length() > 0 } ?: return@mapNotNull null
            val info = readInfo(dir)
            SavedSong(dir.name, audio, dir.resolve("song.abc").takeIf { it.isFile }, info?.seconds ?: secondsFromTokens(dir), info)
        }

    /** The song's own inputs, or null when its replay request is missing or unreadable. */
    public fun base(id: String): Base? = try {
        baseOf(JSONObject(folder(id).resolve(REPLAY).readText()))
    } catch (_: Exception) {
        null
    }

    /** The inputs in a [recipe] read back from a song file, or null. */
    public fun baseFromRecipe(recipe: String): Base? = try {
        baseOf(JSONObject(recipe).getJSONObject("request"))
    } catch (_: Exception) {
        null
    }

    /**
     * Everything a song was made from, as one JSON object: `request` is yue2.cpp's replay request (style, lyrics, score,
     * seeds, steps and the music tokens), `details` the app's own record (backbone, device, faults, ...).
     */
    public fun recipe(id: String): String = JSONObject().put("format", "yue2-android-recipe").put("version", 1)
        .put("request", JSONObject(folder(id).resolve(REPLAY).readText()))
        .put("details", folder(id).resolve(INFO).takeIf { it.isFile }?.let { JSONObject(it.readText()) } ?: JSONObject())
        .toString()

    /**
     * Writes the tags, lyrics and [recipe] into the song's audio file. Without [again] only once: returns false when they
     * were there already.
     */
    @Synchronized
    public fun embed(id: String, again: Boolean = false): Boolean {
        val song = list().firstOrNull { it.id == id } ?: return false
        if (!again && song.audio.inputStream().use(AudioTags::read) != null) return false
        val base = base(id) ?: return false
        AudioTags.write(song.audio, song.info?.songTags() ?: SongTags(base.request.style.take(48)), base.request.lyrics, recipe(id))
        return true
    }

    /** The song's title, as the list shows it. */
    public fun title(song: SavedSong): String = song.info?.title?.takeIf { it.isNotBlank() } ?: base(song.id)?.request?.style?.trim()?.take(48).orEmpty()

    /** Renames the song and sets its other tags, in its record and in its audio file. */
    @Synchronized
    public fun retag(id: String, tags: SongTags) {
        val song = list().firstOrNull { it.id == id } ?: throw IllegalArgumentException("no such song")
        require(tags.title.isNotBlank()) { "a song needs a title" }
        require(tags.custom.keys.all(SongTags::validKey)) { "not a field name of your own" }
        val info = song.info ?: Info("", song.seconds, "", "", 0, endedItself = false)
        record(id, info.copy(title = tags.title.trim(), tags = tags.copy(title = "")))
        embed(id, again = true)
    }

    private fun tagsJson(t: SongTags): JSONObject = JSONObject().apply {
        SongTags.FIELDS.drop(1).forEach { f -> f.get(t).takeIf { it.isNotBlank() }?.let { put(f.vorbis.lowercase(), it) } }
        if (t.custom.isNotEmpty()) put("custom", JSONObject().apply { t.custom.forEach { (k, v) -> put(k, v) } })
    }

    private fun tagsOf(o: JSONObject): SongTags {
        fun s(f: String) = o.optString(f, "")
        return SongTags("", s("artist"), s("album"), s("albumartist"), s("tracknumber"), s("discnumber"), s("date"), s("genre"),
            s("composer"), s("comment"), o.optJSONObject("custom")?.let { c -> c.keys().asSequence().associateWith { c.getString(it) } }.orEmpty())
    }

    private fun baseOf(o: JSONObject): Base {
        val cot = Cot.entries.firstOrNull { it.wire == o.optString("cot", Cot.FULL.wire) } ?: Cot.FULL // yue2.cpp omits defaults
        val abc = o.optString("abc", "").takeIf { it.isNotBlank() && cot != Cot.OFF }
        return Base(
            SongRequest(o.getString("style"), o.getString("lyrics"), cot, seed = o.optLong("lm_seed", 831001), abc = abc),
            o.optDouble("duration", 0.0).takeIf { it > 0 },
            o.optString("semantic_tokens", ""),
        )
    }

    /** Removes a song and everything stored with it. */
    public fun delete(id: String): Boolean = folder(id).deleteRecursively()

    private fun folder(id: String): File {
        require(ID.matches(id)) { "not a song id" }
        return root.resolve(id)
    }

    private fun readInfo(dir: File): Info? = try {
        val o = JSONObject(dir.resolve(INFO).readText())
        Info(o.optString("title"), o.getDouble("seconds"), o.optString("backbone"), o.optString("device"), o.optInt("steps"),
            o.optBoolean("ended_itself"), o.optBoolean("speed_test"),
            o.optJSONArray("faults")?.let { f ->
                (0 until f.length()).map { i -> f.getJSONObject(i).let { SongFault(it.getString("kind"), it.getDouble("at")) } }
            }.orEmpty(),
            o.optBoolean("faults_fixed"), o.optString("version_of", "").ifEmpty { null },
            if (o.has("score_generated")) o.getBoolean("score_generated") else null,
            if (o.has("made_in_s")) o.getDouble("made_in_s") else null, o.optDouble("rested_s", 0.0),
            o.optJSONObject("tags")?.let(::tagsOf))
    } catch (_: Exception) {
        null
    }

    /** One music token is one frame, 25 a second; the tokens are a comma-separated list. */
    private fun secondsFromTokens(dir: File): Double = try {
        val t = JSONObject(dir.resolve(REPLAY).readText()).optString("semantic_tokens", "")
        if (t.isBlank()) 0.0 else (t.count { it == ',' } + 1) / 25.0
    } catch (_: Exception) {
        0.0
    }

    private companion object {
        val ID = Regex("\\d{8}-\\d{6}")
        val AUDIO = listOf("flac", "wav", "mp3")
        val CHECKPOINTS = listOf("score", "music", "sound")
        const val JOB = "job.json"
        const val QUEUED = "job.json.queued" // closeJob removes it with the job
        const val INFO = "info.json"
        const val REPLAY = "song.json"
    }
}
