package com.postcog.yue2.core.engine

import com.postcog.yue2.core.TextLines
import com.postcog.yue2.core.abc.AbcScore
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.math.ceil

/**
 * A request cut to the last sung section of its score and everything after it. [rested] is the same with nothing
 * left to sing in the section's last bars, for a take that sang its lyrics before the score's last note: with
 * notes left over, the model makes up a line for them.
 */
internal class OutroRequest(val request: SongRequest, val rested: SongRequest?, val startSeconds: Double) {
    companion object {
        private const val REST_SECONDS = 3.5
        private val TOKEN = Regex("\"[^\"]*\"|[_^=]*[A-Ga-g][,']*|-")

        /**
         * Null when the score has no `% section` comments before its last sung note, the piece cannot
         * stand alone (a tie crosses the cut), or the lyrics have no matching last section.
         */
        fun of(request: SongRequest, score: AbcScore, lastSungSeconds: Double): OutroRequest? {
            val sections = ScoreSection.of(score)
            val at = sections.indexOfLast { it.start < lastSungSeconds }
            if (at < 0) return null
            val cut = sections[at]
            val abc = cut.abc(score, TextLines.lines(score.text).size) ?: return null
            val blocks = ScoreSection.lyricBlocks(request.lyrics)
            val from = blocks.indexOfLast {
                cut.name.isNotEmpty() && ScoreSection.blockName(it).contains(cut.name) && it.substringAfter(']').isNotBlank()
            }
            // The sections after it may be missing from the lyrics, but not the other way round
            if (from < 0 || blocks.size - from > sections.size - at) return null
            val short = request.copy(lyrics = blocks.drop(from).joinToString(""), abc = abc)
            return OutroRequest(short, rested(abc, score.nominalSeconds / score.measureCount)?.let { short.copy(abc = it) }, cut.start)
        }

        /** [abc] with rests for the last sung bars of its vocal, [REST_SECONDS] rounded up; null when nothing would be left to sing. */
        private fun rested(abc: String, barSeconds: Double): String? {
            val lines = TextLines.lines(abc).toMutableList()
            var left = ceil(REST_SECONDS / barSeconds).toInt()
            var voice = ""
            val vocal = lines.indices.filter { i ->
                if (lines[i].startsWith("V: ")) voice = lines[i]
                i > 8 && voice == "V: Vocal" && lines[i].endsWith("|")
            }
            fun sings(bar: String) = TOKEN.findAll(bar).any { it.value[0] != '"' && it.value != "-" }
            var found = false
            for (i in vocal.asReversed()) {
                val bars = ScoreSection.bars(lines[i]).toMutableList()
                for (b in bars.indices.reversed()) {
                    if (!found && !sings(bars[b])) continue
                    found = true
                    if (left-- == 0) {
                        bars[b] = bars[b].trimEnd().removeSuffix("-")
                        lines[i] = bars.joinToString("|", postfix = "|")
                        return lines.joinToString("\n").takeIf { sings(bars[b]) && ScoreSection.valid(it) }
                    }
                    bars[b] = TOKEN.replace(bars[b]) { if (it.value[0] == '"') it.value else if (it.value == "-") "" else "z" }
                }
                lines[i] = bars.joinToString("|", postfix = "|")
            }
            return null
        }
    }
}
