package com.postcog.yue2.runtime.library

import com.postcog.yue2.core.engine.SongFault
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import com.postcog.yue2.core.song.AudioTags
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The songs the engine has finished, one folder each under the app's outputs folder:
 * `song.<mp3|wav|flac>`, `song.abc` (the score), `song.json` (yue2.cpp's replay request: style,
 * lyrics, score, seeds and the music tokens) and `info.json` (written by [record]). Songs made
 * before info.json existed are listed too. The folder is the record; there is no separate index.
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
    )

    public data class SavedSong(val id: String, val audio: File, val score: File?, val seconds: Double, val info: Info?)

    /** What "use as base" loads back into the song and generate sections. */
    public data class Base(val request: SongRequest, val durationSeconds: Double?, val tokens: String = "")

    public fun record(id: String, info: Info) {
        folder(id).resolve(INFO).writeText(
            JSONObject().put("title", info.title).put("seconds", info.seconds).put("backbone", info.backbone)
                .put("device", info.device).put("steps", info.steps).put("ended_itself", info.endedItself)
                .put("speed_test", info.speedTest)
                .put("faults", JSONArray(info.faults.map { JSONObject().put("kind", it.kind).put("at", it.seconds) }))
                .put("faults_fixed", info.faultsFixed).putOpt("version_of", info.versionOf).toString(),
        )
    }

    /** Every folder that holds audio, newest first (folder names are timestamps). */
    public fun list(): List<SavedSong> = root.listFiles { f -> f.isDirectory && ID.matches(f.name) }.orEmpty()
        .sortedByDescending { it.name }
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

    /** Writes title, lyrics and [recipe] into the song's audio file, once. Returns false when they were there already. */
    @Synchronized
    public fun embed(id: String): Boolean {
        val song = list().firstOrNull { it.id == id } ?: return false
        if (song.audio.inputStream().use(AudioTags::read) != null) return false
        val base = base(id) ?: return false
        AudioTags.write(song.audio, song.info?.title ?: base.request.style.take(48), base.request.lyrics, recipe(id))
        return true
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

    /** Removes the folder of a job that failed or was cancelled before it wrote anything. */
    public fun discardIfEmpty(id: String) {
        val dir = folder(id)
        if (dir.isDirectory && dir.list().isNullOrEmpty()) dir.delete()
    }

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
            o.optBoolean("faults_fixed"), o.optString("version_of", "").ifEmpty { null })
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
        const val INFO = "info.json"
        const val REPLAY = "song.json"
    }
}
