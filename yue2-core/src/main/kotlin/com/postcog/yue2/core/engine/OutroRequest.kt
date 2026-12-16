package com.postcog.yue2.core.engine

import com.postcog.yue2.core.TextLines
import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.AbcScore
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.protocol.SongRequest

/** A request cut to the last sung section of its score and everything after it. */
internal class OutroRequest(val request: SongRequest, val startSeconds: Double) {
    companion object {
        private val LYRIC_HEADER = Regex("(?m)^(?=[ \\t]*\\[[^\\]\\n]+\\][ \\t]*\\r?$)")

        private fun word(s: String) = s.filter { it.isLetter() }.lowercase()

        /**
         * Null when the score has no `% section` comments before its last sung note, the piece cannot
         * stand alone (a tie crosses the cut), or the lyrics have no matching last section.
         */
        fun of(request: SongRequest, score: AbcScore, lastSungSeconds: Double): OutroRequest? {
            val lines = TextLines.lines(score.text)
            val bars = score.voice("Vocal").bars
            fun seconds(bar: Int) = (bars[bar].start * 60).toDouble() / score.bpm
            var meter = lines[2]
            var key = lines[7]
            var bar = 0
            var cut: Cut? = null
            var sectionsFromCut = 0
            var vocal = false
            for (i in 8 until lines.size) {
                val line = lines[i]
                when {
                    line.startsWith("% ") -> if (!lines[i - 1].startsWith("% ")) {
                        if (seconds(bar) < lastSungSeconds) {
                            cut = Cut(i, word(line.substring(2)), seconds(bar), meter, key)
                            sectionsFromCut = 0
                        }
                        sectionsFromCut++
                    }
                    line.startsWith("V: ") -> vocal = line == "V: Vocal"
                    line.startsWith("M:") -> meter = line
                    line.startsWith("K:") -> key = line
                    score.musicLines[i] != null && vocal -> bar += line.dropLast(1).split("|").sumOf {
                        val b = it.trim()
                        if (b.length == 2 && b[0] == 'Z') b[1].digitToInt() else 1
                    }
                }
            }
            val c = cut ?: return null
            val header = lines.subList(0, 8).toMutableList().also { it[2] = c.meter; it[7] = c.key }
            val abc = (header + lines.subList(c.line, lines.size)).joinToString("\n", postfix = if (score.text.endsWith("\n")) "\n" else "")
            try { NativeAbc.parse(abc) } catch (_: AbcException) { return null }

            val blocks = LYRIC_HEADER.split(request.lyrics).filter { it.isNotBlank() }
            val from = blocks.indexOfLast { b ->
                val name = word(b.trimStart().substringBefore(']'))
                b.trimStart().startsWith("[") && c.name.isNotEmpty() && name.contains(c.name) && b.substringAfter(']').isNotBlank()
            }
            // The sections after it may be missing from the lyrics, but not the other way round
            if (from < 0 || blocks.size - from > sectionsFromCut) return null
            return OutroRequest(request.copy(lyrics = blocks.drop(from).joinToString(""), abc = abc), c.seconds)
        }

        private class Cut(val line: Int, val name: String, val seconds: Double, val meter: String, val key: String)
    }
}
