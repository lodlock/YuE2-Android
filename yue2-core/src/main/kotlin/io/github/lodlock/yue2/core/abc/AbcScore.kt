package io.github.lodlock.yue2.core.abc

import io.github.lodlock.yue2.core.Rational
import java.security.MessageDigest

/** Raised for notation outside the native dialect or a failed structural invariant. */
public class AbcException(message: String) : IllegalArgumentException(message)

public data class Meter(val numerator: Int, val denominator: Int) {
    override fun toString(): String = "$numerator/$denominator"
}

/** A sounding note after ties are merged. Times are in quarter notes. */
public data class Note(val onset: Rational, val pitch: Int, val duration: Rational)

public data class Bar(val start: Rational, val length: Rational, val meter: Meter)

public data class ChordEvent(val onset: Rational, val symbol: String)

public data class KeyEvent(val onset: Rational, val key: String)

public data class AbcVoice(
    val notes: List<Note>,
    val bars: List<Bar>,
    val chords: List<ChordEvent>,
    val keys: List<KeyEvent>,
    /** Total length in quarter notes. */
    val time: Rational,
)

public data class AbcScore(
    val text: String,
    /** The `L:` unit note length, e.g. 1/32. */
    val unit: Rational,
    /** Quarter-note tempo from `Q:1/4=`. */
    val bpm: Int,
    val voices: Map<String, AbcVoice>,
    /** Line index -> voice name, for every music line. */
    val musicLines: Map<Int, String>,
) {
    public fun voice(name: String): AbcVoice =
        voices[name] ?: throw AbcException("No voice named '$name'; native voices are ${NativeAbc.VOICES}")

    public val durationQuarters: Rational get() = voice("Vocal").time

    /** Length in seconds at the score's tempo. */
    public val nominalSeconds: Double get() = (durationQuarters * 60).toDouble() / bpm

    public val measureCount: Int get() = voice("Vocal").bars.size

    public val hasChords: Boolean get() = voices.values.any { it.chords.isNotEmpty() }

    /** SHA-256 of the UTF-8 text, as upstream's `inspect` reports it. */
    public val sha256: String
        get() = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** The same structure as upstream's `abc_tools.py inspect` JSON report. */
    public fun report(): Map<String, Any?> = linkedMapOf(
        "scope" to "native-dialect structural check; not native serializer reconstruction or audio verification",
        "sha256" to sha256,
        "bpm" to bpm,
        "unit_length" to unit.toString(),
        "duration_quarters" to durationQuarters.toString(),
        "nominal_duration_seconds" to nominalSeconds,
        "voices" to voices.mapValues { (_, v) ->
            linkedMapOf(
                "sounding_notes" to v.notes.size,
                "measures" to v.bars.size,
                "notes" to v.notes.map {
                    linkedMapOf(
                        "onset_quarters" to it.onset.toString(),
                        "midi_pitch" to it.pitch,
                        "duration_quarters" to it.duration.toString(),
                    )
                },
                "chords" to v.chords.map { listOf(it.onset.toString(), it.symbol) },
                "keys" to v.keys.map { listOf(it.onset.toString(), it.key) },
                "bars" to v.bars.map {
                    listOf(it.start.toString(), it.length.toString(), listOf(it.meter.numerator, it.meter.denominator))
                },
            )
        },
    )
}

public data class AbcComparison(
    val match: Boolean,
    val comparedVoices: List<String>,
    val tempoChangeAllowed: Boolean,
    val differences: List<String>,
) {
    public fun report(): Map<String, Any?> = linkedMapOf(
        "match" to match,
        "compared_voices" to comparedVoices,
        "tempo_change_allowed" to tempoChangeAllowed,
        "differences" to differences,
        "scope" to "exact symbolic melody and meter; no claim about generated audio or unchanged harmony",
    )
}
