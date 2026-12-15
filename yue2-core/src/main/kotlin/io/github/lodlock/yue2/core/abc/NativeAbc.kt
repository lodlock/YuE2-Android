/*
 * Kotlin port of `skills/yue2-music/scripts/abc_tools.py` from the YuE2 repository
 * (https://github.com/multimodal-art-projection/YuE), Copyright (c) 2026 the YuE2 authors,
 * licensed under the Apache License, Version 2.0. See NOTICE and third_party/YuE2-LICENSE.
 *
 * Changes from the original: translated to Kotlin; errors carry a structured location; the
 * command-line interface is replaced by a library API. The parsing rules, accepted dialect and
 * error conditions are kept identical so that a score accepted here is accepted upstream.
 */
package io.github.lodlock.yue2.core.abc

import io.github.lodlock.yue2.core.Rational
import io.github.lodlock.yue2.core.TextLines
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * The bounded two-voice ABC dialect that YuE2 writes and reads ("native ABC").
 *
 * A native score has a fixed 8-line header, then groups of one to four measures: a `V: Vocal`
 * line followed by a `V: Ins` line, optionally preceded by `% section` comments. Chord symbols
 * live in the Vocal voice. This is deliberately not a general ABC parser: anything outside the
 * dialect is rejected rather than guessed at.
 */
public object NativeAbc {
    public val VOICES: List<String> = listOf("Vocal", "Ins")
    public val VOICE_HEADER_LINES: List<String> = listOf(
        "V: Vocal clef=treble name=\"Vocal Melody\" snm=\"Vocal\"",
        "V: Ins clef=treble name=\"Ins Melody\" snm=\"Inst.\"",
    )
    public val DURATIONS: Set<Int> = setOf(1, 2, 3, 4, 6, 8, 12, 16, 24, 32, 48)
    public val CHORD_QUALITIES: List<String> = listOf(
        "", "m", "dim", "aug", "7", "maj7", "m7", "dim7", "m7b5",
        "sus4", "sus2", "6", "m6", "7sus4", "m(maj7)",
    )

    private const val PITCH_NAME = "[A-G](?:bb|##|b|#)?"
    internal val CHORD: Pattern = Pattern.compile(
        PITCH_NAME + "(?:" + CHORD_QUALITIES.joinToString("|") { Pattern.quote(it) } + ")(?:/" + PITCH_NAME + ")?",
    )
    internal val TOKEN: Pattern = Pattern.compile(
        "\"(?<chord>[^\"\\n]*)\"|\\[K:(?<key>[^\\]\\n]+)\\]|" +
            "(?<acc>\\^\\^|__|\\^|_|=)?(?<note>[A-Ga-gz])" +
            "(?<oct>[,']*)(?<duration>[0-9]*)(?<tie>-?)",
    )
    private val METER = Regex("([1-9][0-9]*)/([1-9][0-9]*)")
    private val UNIT = Regex("L:1/([1-9][0-9]*)")
    private val TEMPO = Regex("Q:1/4=([1-9][0-9]*)")
    private val REST_BARS = Regex("Z([2-4])?")

    private val NATURAL = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)
    private val KEYS: Map<String, Int> = buildMap {
        listOf("Cb", "Gb", "Db", "Ab", "Eb", "Bb", "F", "C", "G", "D", "A", "E", "B", "F#", "C#")
            .forEachIndexed { i, k -> put(k, i - 7) }
        listOf("Abm", "Ebm", "Bbm", "Fm", "Cm", "Gm", "Dm", "Am", "Em", "Bm", "F#m", "C#m", "G#m", "D#m", "A#m")
            .forEachIndexed { i, k -> put(k, i - 7) }
    }

    /** Keys the dialect accepts, for UI pickers and error messages. */
    public val SUPPORTED_KEYS: Set<String> get() = KEYS.keys

    /** Python's `repr()` of a string, so error texts match upstream's messages exactly. */
    internal fun pyRepr(s: String): String {
        val quote = if ('\'' in s && '"' !in s) '"' else '\''
        val sb = StringBuilder().append(quote)
        for (c in s) {
            when {
                c == '\\' -> sb.append("\\\\")
                c == quote -> sb.append('\\').append(c)
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' || c == '\u007F' -> sb.append("\\x%02x".format(c.code))
                else -> sb.append(c)
            }
        }
        return sb.append(quote).toString()
    }

    private fun fail(condition: Boolean, message: () -> String) {
        if (condition) throw AbcException(message())
    }

    /** Accidentals of a key signature: letter -> -1, 0 or +1. */
    public fun keyAccidentals(key: String): Map<Char, Int> {
        fail(key !in KEYS) { "Unsupported key ${pyRepr(key)}; use a standard major or minor K: field" }
        val count = KEYS.getValue(key)
        val result = NATURAL.keys.associateWith { 0 }.toMutableMap()
        val order = if (count > 0) "FCGDAEB" else "BEADGCF"
        for (letter in order.take(kotlin.math.abs(count))) result[letter] = if (count > 0) 1 else -1
        return result
    }

    private fun isPowerOfTwo(d: Int) = d and (d - 1) == 0

    public fun meterValue(text: String): Meter {
        val m = METER.matchEntire(text)
        fail(m == null) { "Unsupported meter ${pyRepr(text)}; write an explicit fraction" }
        val n = m!!.groupValues[1].toIntOrNull()
        val d = m.groupValues[2].toIntOrNull()
        fail(n == null || d == null || d > 1024 || !isPowerOfTwo(d)) { "Unsupported meter denominator ${m.groupValues[2]}" }
        return Meter(n!!, d!!)
    }

    private class VoiceState(var meter: Meter, var key: String) {
        var time: Rational = Rational.ZERO
        val notes = ArrayList<MutableNote>()
        val bars = ArrayList<Bar>()
        val chords = ArrayList<ChordEvent>()
        val keys = ArrayList<KeyEvent>()
        var pending: Pair<Int, Int>? = null // (sounding pitch, written pitch) of an open tie
    }

    private class MutableNote(val onset: Rational, val pitch: Int, var duration: Rational)

    private fun group(m: Matcher, name: String): String? = m.group(name)

    private fun parseBar(body: String, voice: VoiceState, unit: Rational, context: String) {
        val length = Rational.of(4L * voice.meter.numerator, voice.meter.denominator.toLong())
        val start = voice.time
        var offset = Rational.ZERO
        var local = HashMap<Char, Int>() // Native exporters propagate accidentals by letter, across octaves.
        if (body == "Z") {
            fail(voice.pending != null) { "$context: tie enters a full-measure rest" }
            offset = length
        } else {
            var cursor = 0
            val matcher = TOKEN.matcher(body)
            while (cursor < body.length) {
                if (body[cursor].isWhitespace()) {
                    cursor++
                    continue
                }
                matcher.region(cursor, body.length)
                fail(!matcher.lookingAt()) {
                    "$context: unsupported token at ${pyRepr(body.substring(cursor, minOf(body.length, cursor + 24)))}"
                }
                cursor = matcher.end()
                val chord = group(matcher, "chord")
                val key = group(matcher, "key")
                fail(offset >= length) { "$context: event after the measure end" }
                if (chord != null) {
                    fail(!CHORD.matcher(chord).matches()) { "$context: unsupported chord ${pyRepr(chord)}" }
                    voice.chords.add(ChordEvent(start + offset, chord))
                    continue
                }
                if (key != null) {
                    keyAccidentals(key)
                    voice.key = key
                    voice.keys.add(KeyEvent(start + offset, key))
                    local = HashMap()
                    continue
                }
                val note = group(matcher, "note")!![0]
                val acc = group(matcher, "acc")
                val octave = group(matcher, "oct") ?: ""
                val tie = group(matcher, "tie") ?: ""
                val durationText = group(matcher, "duration") ?: ""
                val units = if (durationText.isEmpty()) 1 else durationText.toIntOrNull() ?: -1
                fail(units !in DURATIONS) {
                    "$context: unsupported duration ${if (units < 0) durationText else units}; split it into tied supported lengths"
                }
                val duration = unit * units * 4
                fail(offset + duration > length) { "$context: note/rest exceeds meter duration" }
                fail(',' in octave && '\'' in octave) { "$context: mixed octave marks" }
                if (note == 'z') {
                    fail(acc != null || octave.isNotEmpty() || tie.isNotEmpty()) {
                        "$context: a rest cannot have accidentals, octave marks or ties"
                    }
                    fail(voice.pending != null) { "$context: tie enters a rest" }
                } else {
                    val letter = note.uppercaseChar()
                    var written = 60 + NATURAL.getValue(letter) + (if (note.isLowerCase()) 12 else 0)
                    written += 12 * (octave.count { it == '\'' } - octave.count { it == ',' })
                    var alteration = local[letter] ?: keyAccidentals(voice.key).getValue(letter)
                    if (acc != null) {
                        alteration = when (acc) {
                            "=" -> 0
                            "_" -> -1
                            "__" -> -2
                            "^" -> 1
                            else -> 2 // "^^"
                        }
                        local[letter] = alteration
                    }
                    var pitch = written + alteration
                    val pending = voice.pending
                    if (pending != null) {
                        val (oldPitch, oldWritten) = pending
                        // An unmarked continuation retains its tied accidental across a barline.
                        // It does not alter later untied notes in that bar.
                        if (acc == null && written == oldWritten) pitch = oldPitch
                        fail(pitch != oldPitch) { "$context: tie changes pitch from $oldPitch to $pitch" }
                        voice.notes.last().duration = voice.notes.last().duration + duration
                    } else {
                        fail(pitch !in 0..127) { "$context: pitch $pitch is outside MIDI range" }
                        voice.notes.add(MutableNote(start + offset, pitch, duration))
                    }
                    voice.pending = if (tie.isNotEmpty()) pitch to written else null
                }
                offset += duration
            }
        }
        fail(offset != length) { "$context: duration $offset quarter notes != meter duration $length" }
        voice.bars.add(Bar(start, length, voice.meter))
        voice.time = voice.time + length
    }

    /**
     * Parses and validates a native score. Fails closed: unsupported notation raises
     * [AbcException] instead of being given guessed timing.
     */
    public fun parse(text: String): AbcScore {
        val lines = TextLines.lines(text)
        fail(lines.size < 12) { "Incomplete native two-voice ABC" }
        fail(lines[0] != "X:1" || lines[1] != "T:") { "Expected native X:1 and blank T: header" }
        fail(!lines[2].startsWith("M:")) { "Missing header M:" }
        val meter = meterValue(lines[2].substring(2))
        val unitMatch = UNIT.matchEntire(lines[3])
        fail(unitMatch == null) { "Expected L:1/<power of two>, usually L:1/32" }
        val denominator = unitMatch!!.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
        fail(denominator > 1024 || !isPowerOfTwo(denominator)) { "Unsupported L: denominator" }
        val unit = Rational.of(1, denominator)
        val tempoMatch = TEMPO.matchEntire(lines[4])
        fail(tempoMatch == null) { "Expected integer quarter-note tempo Q:1/4=<BPM>" }
        val bpm = tempoMatch!!.groupValues[1].toIntOrNull()
        fail(bpm == null) { "Expected integer quarter-note tempo Q:1/4=<BPM>" }
        fail(lines.subList(5, 7) != VOICE_HEADER_LINES) { "Preserve native Vocal and Ins voice definitions" }
        fail(!lines[7].startsWith("K:")) { "Missing header K:" }
        val key = lines[7].substring(2)
        keyAccidentals(key)
        val voices = VOICES.associateWith { VoiceState(meter, key).also { v -> v.keys.add(KeyEvent(Rational.ZERO, key)) } }
        val musicLines = LinkedHashMap<Int, String>()
        var cursor = 8
        var groupIndex = 0
        while (cursor < lines.size) {
            while (cursor < lines.size && lines[cursor].startsWith("% ")) cursor++
            fail(cursor == lines.size) { "Dangling section comment without music" }
            groupIndex++
            val counts = ArrayList<Int>()
            for (name in VOICES) {
                val context = "group $groupIndex, $name"
                fail(cursor >= lines.size || lines[cursor] != "V: $name") { "$context: expected V: $name" }
                cursor++
                val voice = voices.getValue(name)
                val fields = HashSet<String>()
                while (cursor < lines.size && (lines[cursor].startsWith("M:") || lines[cursor].startsWith("K:"))) {
                    val fieldName = lines[cursor].substringBefore(':')
                    val value = lines[cursor].substringAfter(':')
                    fail(fieldName in fields) { "$context: duplicate $fieldName: field" }
                    fields.add(fieldName)
                    if (fieldName == "M") {
                        voice.meter = meterValue(value)
                    } else {
                        keyAccidentals(value)
                        voice.key = value
                        voice.keys.add(KeyEvent(voice.time, value))
                    }
                    cursor++
                }
                fail(cursor >= lines.size) { "$context: missing music line" }
                val line = lines[cursor]
                fail(!line.endsWith("|")) { "$context: music line must end with a plain barline" }
                musicLines[cursor] = name
                cursor++
                val bars = ArrayList<String>()
                for (raw in line.dropLast(1).split("|")) {
                    val bar = raw.trim()
                    fail(bar.isEmpty()) { "$context: empty measure or unsupported double/repeat barline" }
                    val rest = REST_BARS.matchEntire(bar)
                    if (rest != null) {
                        val n = rest.groupValues[1].ifEmpty { "1" }.toInt()
                        repeat(n) { bars.add("Z") }
                    } else {
                        bars.add(bar)
                    }
                }
                fail(bars.size !in 1..4) { "$context: expected 1–4 measures after expanding Z rests" }
                counts.add(bars.size)
                for (bar in bars) parseBar(bar, voice, unit, "$context, bar ${voice.bars.size + 1}")
            }
            fail(counts[0] != counts[1]) { "group $groupIndex: voices have different measure counts" }
        }
        for ((name, voice) in voices) fail(voice.pending != null) { "$name: unresolved tie at end of score" }
        val vocal = voices.getValue("Vocal")
        val ins = voices.getValue("Ins")
        fail(ins.chords.isNotEmpty()) { "Native chord symbols belong in Vocal, not Ins" }
        fail(vocal.bars != ins.bars) { "Voice meter/time grids differ" }
        fail(vocal.keys != ins.keys) { "Voice key-change timelines differ" }
        return AbcScore(
            text = text,
            unit = unit,
            bpm = bpm!!,
            voices = voices.mapValues { (_, v) ->
                AbcVoice(
                    notes = v.notes.map { Note(it.onset, it.pitch, it.duration) },
                    bars = v.bars.toList(),
                    chords = v.chords.toList(),
                    keys = v.keys.toList(),
                    time = v.time,
                )
            },
            musicLines = musicLines,
        )
    }

    /**
     * Checks exact symbolic invariants between two scores: tempo (unless allowed to change),
     * each compared voice's bar grid, and its sounding notes after merging ties.
     */
    public fun compare(
        before: AbcScore,
        after: AbcScore,
        voices: List<String> = VOICES,
        allowTempoChange: Boolean = false,
    ): AbcComparison {
        val differences = ArrayList<String>()
        if (before.bpm != after.bpm && !allowTempoChange) differences.add("quarter-note tempo differs")
        for (name in voices) {
            val a = before.voice(name)
            val b = after.voice(name)
            if (a.bars != b.bars) differences.add("$name: bar meter/time grid differs")
            if (a.notes != b.notes) {
                val common = minOf(a.notes.size, b.notes.size)
                val first = (0 until common).firstOrNull { a.notes[it] != b.notes[it] } ?: common
                differences.add("$name: sounding notes differ starting at note ${first + 1} (pitch, onset or duration)")
            }
        }
        return AbcComparison(differences.isEmpty(), voices, allowTempoChange, differences)
    }

    /**
     * Removes quoted chord symbols from the music lines (the header's quoted voice names stay),
     * for `cot = melody` covers. With [keepVoice] set to "Vocal" or "Ins", the other voice's notes
     * become rests on the same grid. Verifies that the melody is unchanged before returning.
     */
    public fun stripChords(text: String, keepVoice: String = "both"): String {
        fail(keepVoice != "both" && keepVoice !in VOICES) { "keepVoice must be both, Vocal or Ins" }
        val source = parse(text)
        val split = TextLines.split(text)
        val out = StringBuilder()
        split.forEachIndexed { index, (line, ending) ->
            val name = source.musicLines[index]
            if (name == null) {
                out.append(line)
            } else {
                val m = TOKEN.matcher(line)
                var last = 0
                while (m.find()) {
                    out.append(line, last, m.start())
                    when {
                        m.group("chord") != null -> Unit
                        keepVoice != "both" && name != keepVoice && m.group("note") != null ->
                            out.append("z").append(m.group("duration") ?: "")
                        else -> out.append(m.group())
                    }
                    last = m.end()
                }
                out.append(line, last, line.length)
            }
            out.append(ending)
        }
        val output = out.toString()
        val result = parse(output)
        val names = if (keepVoice == "both") VOICES else listOf(keepVoice)
        val invariant = compare(source, result, names)
        fail(!invariant.match) { "Chord removal changed melody: ${invariant.differences}" }
        fail(result.voices.values.any { it.chords.isNotEmpty() }) { "Chord removal left a chord symbol" }
        if (keepVoice != "both") {
            fail(result.voices.any { (name, v) -> name != keepVoice && v.notes.isNotEmpty() }) {
                "Unselected voice was not silenced"
            }
        }
        return output
    }
}
