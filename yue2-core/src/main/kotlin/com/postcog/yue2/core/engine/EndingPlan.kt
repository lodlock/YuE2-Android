package com.postcog.yue2.core.engine

import com.postcog.yue2.core.Rational
import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Where a song with a supplied score should end, in music-token frames (25 a second). A song the
 * model finishes by itself stops within about a second of its score's end; when it misses that
 * moment it goes back to an earlier chorus. From [startFrame] the engine raises the end token's
 * score so it is drawn at the next good moment, and at [stopFrame] the song ends in any case
 * (patch yue2-end-push). Both come from the score, so they fit any tempo and length.
 */
public data class EndingPlan(val startFrame: Int, val stopFrame: Int) {
    public companion object {
        /** How long the model gets to pick the moment: up to the score's end, or after a song sung to its end. */
        public const val WINDOW_SECONDS: Double = 0.6

        /**
         * A score's last bar is often empty, and an earlier chorus came back inside it. Silence of up
         * to [MAX_SILENCE_SECONDS] at the end is cut to [RING_SECONDS] after the last note or
         * chord; a longer stretch counts as an instrumental outro and is kept.
         */
        public const val MAX_SILENCE_SECONDS: Double = 4.0
        public const val RING_SECONDS: Double = 1.2

        /** Null when off, without a score, or when the length cap comes before the score's end. */
        public fun of(request: SongRequest, options: EngineOptions): EndingPlan? {
            if (!options.endWithScore) return null
            val score = try { NativeAbc.parse(request.abc ?: return null) } catch (_: AbcException) { return null }
            fun seconds(quarters: Rational) = (quarters * 60).toDouble() / score.bpm
            val end = score.nominalSeconds
            if (options.durationSeconds <= end) return null
            val lastSung = score.voice("Vocal").notes.maxOfOrNull { seconds(it.onset + it.duration) } ?: end
            val lastWritten = score.voices.values.flatMap { v ->
                v.notes.map { seconds(it.onset + it.duration) } + v.chords.map { seconds(it.onset) }
            }.maxOrNull() ?: end
            val close = if (end - lastWritten <= MAX_SILENCE_SECONDS) minOf(end, lastWritten + RING_SECONDS) else end
            val start = maxOf(lastSung, close - WINDOW_SECONDS).coerceAtMost(end)
            val stop = maxOf(close, start + WINDOW_SECONDS)
            return EndingPlan(ceil(start * EngineRequest.FRAME_RATE).toInt(), floor(stop * EngineRequest.FRAME_RATE).toInt())
        }
    }
}
