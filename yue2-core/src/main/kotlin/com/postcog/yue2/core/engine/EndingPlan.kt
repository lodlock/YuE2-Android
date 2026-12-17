package com.postcog.yue2.core.engine

import com.postcog.yue2.core.Rational
import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.diag.Json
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
public data class EndingPlan(
    val startFrame: Int,
    val stopFrame: Int,
    /** Where the score stops singing for good, when at least [MIN_OUTRO_SECONDS] follow; else 0. */
    val outroStartFrame: Int = 0,
    /**
     * The request cut to its last sung section and what follows, for drawing a singing outro again
     * without an earlier chorus in the model's memory, and the frame where that section starts.
     * Null when the score or the lyrics cannot be cut there ([OutroRequest]).
     */
    val outroRequest: SongRequest? = null,
    val outroFromFrame: Int = 0,
    /** [outroRequest] with nothing left to sing in its last bars, for lyrics that end before the score's last note. */
    val restedRequest: SongRequest? = null,
    /** The sung sections, for checking that each one sings its own words; empty when score and lyrics do not pair up. */
    val sections: List<SectionCheck> = emptyList(),
    /**
     * The longest rest in the score's vocal before its last note, at least [MIN_REST_SECONDS]. When a song goes
     * much longer than this without singing, the engine draws it again from there.
     */
    val restFrames: Int = 0,
) {
    /** [outroRequest], [restedRequest] and [sections] for the engine, and what to do with them (yue2_redraw_plan.h). */
    public fun redrawJson(options: EngineOptions, fix: SongFix? = null): String {
        fun json(r: SongRequest?) = r?.let { EngineRequest.toJson(it, options) } ?: ""
        return Json.write(linkedMapOf(
            "ask" to (fix == null && options.faults == FaultMode.ASK),
            "redo" to fix?.tokens.orEmpty(), "new_ending" to (fix?.newEnding ?: false), "variant" to (fix?.variant ?: 0),
            "outro" to json(outroRequest), "rested" to json(restedRequest),
            "sections" to sections.map {
                linkedMapOf("request" to json(it.request), "from" to it.fromFrame, "to" to it.toFrame, "back" to it.backFrame, "words" to it.words,
                    "unsung" to json(it.unsung))
            },
        ))
    }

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

        /** A shorter outro is not checked for singing (the engine needs 2.5 s to notice it). */
        public const val MIN_OUTRO_SECONDS: Double = 4.0

        public const val MIN_REST_SECONDS: Double = 4.0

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
            val outro = if (stop - lastSung >= MIN_OUTRO_SECONDS) lastSung else 0.0
            fun frames(s: Double) = s * EngineRequest.FRAME_RATE
            var sungTo = 0.0
            var longestRest = MIN_REST_SECONDS
            for (n in score.voice("Vocal").notes) {
                longestRest = maxOf(longestRest, seconds(n.onset) - sungTo)
                sungTo = maxOf(sungTo, seconds(n.onset + n.duration))
            }
            val short = if (outro > 0) OutroRequest.of(request, score, lastSung) else null
            return EndingPlan(
                ceil(frames(start)).toInt(), floor(frames(stop)).toInt(), ceil(frames(outro)).toInt(),
                short?.request, short?.let { ceil(frames(it.startSeconds)).toInt() } ?: 0,
                restFrames = ceil(frames(longestRest)).toInt(), restedRequest = short?.rested,
                sections = SectionCheck.of(request, score),
            )
        }
    }
}
