package com.postcog.yue2.core.engine

import com.postcog.yue2.core.TextLines
import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.AbcScore
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.math.ceil

/** The `% section` parts of a score, each with the meter and key in force where it starts. */
internal class ScoreSection(
    val line: Int, val endLine: Int, val name: String, val start: Double, val end: Double, val sung: Boolean,
    private val meter: String, private val key: String,
) {
    /** The score's header and its lines from this section to [lastLine], or null when that is no valid score. */
    fun abc(score: AbcScore, lastLine: Int = endLine): String? {
        val lines = TextLines.lines(score.text)
        val header = lines.subList(0, 8).toMutableList().also { it[2] = meter; it[7] = key }
        val text = (header + lines.subList(line, lastLine)).joinToString("\n", postfix = if (lines.last().isEmpty() && lastLine == lines.size) "" else "\n")
        return text.takeIf { valid(it) }
    }

    companion object {
        private val LYRIC_HEADER = Regex("(?m)^(?=[ \\t]*\\[[^\\]\\n]+\\][ \\t]*\\r?$)")

        val TOKEN = Regex("\"[^\"]*\"|[_^=]*[A-Ga-g][,']*|-")

        /** Rests for the notes, with the same lengths and chords. */
        fun rest(music: String): String =
            TOKEN.replace(music) { if (it.value[0] == '"') it.value else if (it.value == "-") "" else "z" }

        /** [abc] with nothing to sing; null when that is no valid score. */
        fun unsung(abc: String): String? {
            var vocal = false
            return TextLines.lines(abc).mapIndexed { i, line ->
                if (line.startsWith("V: ")) vocal = line == "V: Vocal"
                if (i > 8 && vocal && line.endsWith("|")) rest(line) else line
            }.joinToString("\n").takeIf { valid(it) }
        }

        fun valid(abc: String): Boolean = try { NativeAbc.parse(abc); true } catch (_: AbcException) { false }

        fun word(s: String): String = s.filter { it.isLetter() }.lowercase()

        /** The lyrics cut before each `[Section]` line. */
        fun lyricBlocks(lyrics: String): List<String> = LYRIC_HEADER.split(lyrics).filter { it.isNotBlank() }
        fun blockName(block: String): String =
            if (block.trimStart().startsWith("[")) word(block.trimStart().substringBefore(']')) else ""
        fun blockWords(block: String): String = block.substringAfter(']').trim()

        fun of(score: AbcScore): List<ScoreSection> {
            val lines = TextLines.lines(score.text)
            val vocalVoice = score.voice("Vocal")
            fun at(bar: Int) = if (bar < vocalVoice.bars.size) (vocalVoice.bars[bar].start * 60).toDouble() / score.bpm else score.nominalSeconds
            val onsets = vocalVoice.notes.map { (it.onset * 60).toDouble() / score.bpm }
            class Open(val line: Int, val name: String, val start: Double, val meter: String, val key: String)
            val open = mutableListOf<Open>()
            var meter = lines[2]
            var key = lines[7]
            var bar = 0
            var vocal = false
            for (i in 8 until lines.size) {
                val line = lines[i]
                when {
                    line.startsWith("% ") -> if (!lines[i - 1].startsWith("% ")) open += Open(i, word(line.substring(2)), at(bar), meter, key)
                    line.startsWith("V: ") -> vocal = line == "V: Vocal"
                    line.startsWith("M:") -> meter = line
                    line.startsWith("K:") -> key = line
                    score.musicLines[i] != null && vocal -> bar += bars(line).sumOf { barCount(it) }
                }
            }
            return open.mapIndexed { k, o ->
                val end = open.getOrNull(k + 1)?.start ?: score.nominalSeconds
                ScoreSection(o.line, open.getOrNull(k + 1)?.line ?: lines.size, o.name, o.start, end,
                    onsets.any { it >= o.start - 1e-6 && it < end - 1e-6 }, o.meter, o.key)
            }
        }

        fun bars(line: String): List<String> = line.dropLast(1).split("|")
        fun barCount(bar: String): Int = bar.trim().let { if (it.length == 2 && it[0] == 'Z') it[1].digitToInt() else 1 }
    }
}

/**
 * One sung section as a request of its own, for asking the model which words a stretch of the song sings: a take
 * that skipped or repeated a section fits an earlier section's words better than its own. Frames are music tokens.
 */
public data class SectionCheck(
    val request: SongRequest,
    val fromFrame: Int,
    val toFrame: Int,
    /** Where to draw again when this section went wrong: half a second before it and any instrumental part leading to it. */
    val backFrame: Int,
    /** Sections with the same words (a repeated chorus) share a number: they cannot be told apart. */
    val words: Int,
    /** [request] with no words and nothing to sing: music that fits it better was played without its vocal. */
    val unsung: SongRequest? = null,
) {
    internal companion object {
        private const val LEAD_SECONDS = 0.5

        /** Empty when the sung sections of the score and the lyrics do not pair up one to one by name. */
        fun of(request: SongRequest, score: AbcScore): List<SectionCheck> {
            val sections = ScoreSection.of(score)
            val sung = sections.filter { it.sung }
            val blocks = ScoreSection.lyricBlocks(request.lyrics).filter { ScoreSection.blockWords(it).isNotEmpty() }
            if (sung.size != blocks.size) return emptyList()
            fun frames(s: Double) = ceil(s * EngineRequest.FRAME_RATE).toInt()
            val texts = blocks.map { ScoreSection.blockWords(it).lowercase().filter { c -> c.isLetterOrDigit() } }
            return sung.mapIndexed { k, s ->
                val name = ScoreSection.blockName(blocks[k])
                if (s.name.isEmpty() || !name.contains(s.name)) return emptyList()
                val abc = s.abc(score) ?: return emptyList()
                val lead = sections.subList(0, sections.indexOf(s)).takeLastWhile { !it.sung }.firstOrNull() ?: s
                SectionCheck(request.copy(lyrics = blocks[k].trim(), abc = abc), frames(s.start), frames(s.end),
                    frames(lead.start - LEAD_SECONDS).coerceAtLeast(1), texts.indexOf(texts[k]),
                    ScoreSection.unsung(abc)?.let { request.copy(lyrics = blocks[k].trim().lines().first(), abc = it) })
            }
        }
    }
}
