package com.postcog.yue2.core.engine

import com.postcog.yue2.core.Rational
import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.math.ceil

/**
 * Where a song with a supplied score should end, in music-token frames (25 a second). Past the last
 * sung note the model often goes back to an earlier chorus instead of ending: its end token stays
 * far too unlikely to be drawn. From [startFrame] the engine raises that token's score, and raises
 * it more from [scoreEndFrame] (patch yue2-end-push), so the song ends near the end of its score.
 */
public data class EndingPlan(val startFrame: Int, val scoreEndFrame: Int) {
    public companion object {
        /** The push never starts earlier than this before the score's end. */
        public const val MAX_LEAD_SECONDS: Double = 16.0

        /** Null when off, without a score, or when the length cap comes before the score's end. */
        public fun of(request: SongRequest, options: EngineOptions): EndingPlan? {
            if (!options.endWithScore) return null
            val score = try { NativeAbc.parse(request.abc ?: return null) } catch (_: AbcException) { return null }
            fun seconds(quarters: Rational) = (quarters * 60).toDouble() / score.bpm
            val end = score.nominalSeconds
            if (options.durationSeconds <= end) return null
            val lastSung = score.voice("Vocal").notes.maxOfOrNull { seconds(it.onset + it.duration) } ?: end
            val start = maxOf(lastSung, end - MAX_LEAD_SECONDS).coerceAtMost(end)
            return EndingPlan(ceil(start * EngineRequest.FRAME_RATE).toInt(), ceil(end * EngineRequest.FRAME_RATE).toInt())
        }
    }
}
