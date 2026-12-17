package com.postcog.yue2.core.preflight

import com.postcog.yue2.core.abc.AbcException
import com.postcog.yue2.core.abc.AbcScore
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.lyrics.LyricsCheck
import com.postcog.yue2.core.lyrics.LyricsReport
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.math.ceil

public enum class Severity { ERROR, WARNING, INFO }

public data class Finding(val severity: Severity, val code: String, val message: String)

public data class PreflightResult(
    val request: SongRequest?,
    val score: AbcScore?,
    val lyrics: LyricsReport,
    val findings: List<Finding>,
) {
    /** True when nothing blocks generation (warnings are allowed). */
    val ok: Boolean get() = request != null && findings.none { it.severity == Severity.ERROR }

    public fun summary(): Map<String, Any?> = linkedMapOf(
        "ok" to ok,
        "cot" to request?.cot?.wire,
        "seed" to request?.seed,
        "guidance" to request?.guidance,
        "abc" to score?.let {
            linkedMapOf(
                "sha256" to it.sha256,
                "bpm" to it.bpm,
                "measures" to it.measureCount,
                "nominal_seconds" to it.nominalSeconds,
                "vocal_notes" to it.voice("Vocal").notes.size,
                "ins_notes" to it.voice("Ins").notes.size,
                "chords" to it.voice("Vocal").chords.size,
                "keys" to it.voice("Vocal").keys.map { k -> k.key },
            )
        },
        "lyrics" to linkedMapOf(
            "sections" to lyrics.sections.map { "${it.tag} (${it.lines.size})" },
            "sung_lines" to lyrics.sungLineCount,
            "words" to lyrics.wordCount,
        ),
        "findings" to findings.map { linkedMapOf("severity" to it.severity, "code" to it.code, "message" to it.message) },
    )
}

/**
 * Checks a song before any model is loaded: the request (as upstream YuE2 validates it), the
 * supplied ABC against the native dialect, the lyrics' structure, and whether ABC, mode and
 * style agree with each other.
 */
public object SongPreflight {
    private val BPM_IN_STYLE = Regex("(?i)\\b(\\d{2,3})\\s*bpm\\b")
    private val ENDING_TAG = Regex("(?i).*\\b(outro|ending|end|coda|fade.?out)\\b.*")

    /**
     * Length cap for a song with a score: the score's nominal length plus room for the model's
     * own outro and end token (the larger of 20 s and 15 %). yue2.cpp's duration is a cap, and
     * a cap at the score's length cut a 162.6 s song mid-phrase on the phone (build 16).
     */
    public fun lengthCapForScore(nominalSeconds: Double): Int =
        ceil(nominalSeconds + maxOf(20.0, 0.15 * nominalSeconds)).toInt().coerceIn(1, 600)

    public fun check(
        style: String,
        lyrics: String,
        cot: Cot,
        seed: Long,
        abc: String?,
        cfgScale: Double? = null,
        id: String = "song",
    ): PreflightResult {
        val findings = ArrayList<Finding>()
        val abcText = abc?.takeIf { it.isNotBlank() }

        val request = try {
            SongRequest(style, lyrics, cot, seed, abcText, cfgScale, id)
        } catch (e: IllegalArgumentException) {
            findings.add(Finding(Severity.ERROR, "request", e.message ?: "invalid request"))
            null
        }

        var score: AbcScore? = null
        if (abcText != null) {
            try {
                score = NativeAbc.parse(abcText)
            } catch (e: AbcException) {
                findings.add(Finding(Severity.ERROR, "abc", "ABC is not in YuE2's native dialect: ${e.message}"))
            }
        }

        if (style.isBlank()) findings.add(Finding(Severity.WARNING, "style", "Style is empty; describe genre, instruments, voice, language and tempo"))

        val lyricsReport = LyricsCheck.analyze(lyrics)
        lyricsReport.warnings.forEach { findings.add(Finding(Severity.WARNING, "lyrics", it)) }
        if (lyricsReport.instrumentalSections.isNotEmpty()) {
            findings.add(
                Finding(
                    Severity.INFO, "lyrics_instrumental",
                    "Instrumental sections without words: ${lyricsReport.instrumentalSections.joinToString { "[$it]" }}",
                ),
            )
        }

        val last = lyricsReport.sections.lastOrNull()
        if (last != null && !ENDING_TAG.matches(last.tag)) {
            findings.add(
                Finding(
                    Severity.INFO, "lyrics_ending",
                    "The lyrics end with [${last.tag}]. An [Outro] section (with matching bars in the ABC) gives the model an ending to play; without one it may repeat the last sections until the length cap.",
                ),
            )
        }

        if (score != null) {
            if (cot == Cot.MELODY && score.hasChords) {
                findings.add(
                    Finding(
                        Severity.WARNING, "abc_mode",
                        "Melody mode does not remove chord symbols by itself. Strip chords for a melody-only condition, or use full mode to keep the harmony.",
                    ),
                )
            }
            if (cot == Cot.FULL && !score.hasChords) {
                findings.add(
                    Finding(
                        Severity.WARNING, "abc_mode",
                        "Full mode expects chord symbols in the Vocal voice; this ABC has none. Melody mode fits a chord-free score.",
                    ),
                )
            }
            if (score.voice("Vocal").notes.isEmpty() && lyricsReport.sungLineCount > 0) {
                findings.add(Finding(Severity.WARNING, "abc_vocal", "The Vocal voice has no notes, but the lyrics have words to sing: the song will probably come out instrumental. Move the melody to sing from V: Ins to V: Vocal"))
            }
            BPM_IN_STYLE.find(style)?.groupValues?.get(1)?.toIntOrNull()?.let { styleBpm ->
                if (styleBpm != score.bpm) {
                    findings.add(Finding(Severity.WARNING, "tempo", "Style says $styleBpm BPM but the ABC's Q: is ${score.bpm}; keep them consistent"))
                }
            }
            findings.add(
                Finding(
                    Severity.INFO, "abc_summary",
                    "%d measures, %.1f s at %d BPM, %d sung notes, %d chord symbols".format(
                        score.measureCount, score.nominalSeconds, score.bpm,
                        score.voice("Vocal").notes.size, score.voice("Vocal").chords.size,
                    ),
                ),
            )
        } else if (abcText == null && cot != Cot.OFF) {
            findings.add(Finding(Severity.INFO, "abc_plan", "No ABC supplied: YuE2 will plan its own ${cot.wire} score"))
        }
        return PreflightResult(request, score, lyricsReport, findings)
    }
}
