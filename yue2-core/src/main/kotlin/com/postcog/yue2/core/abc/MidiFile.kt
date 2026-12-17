package com.postcog.yue2.core.abc

import java.io.ByteArrayOutputStream

/**
 * A score as a Standard MIDI File, so the phone's own synthesizer can play the tune before the model sings it:
 * the Vocal line on a flute, the Ins line on a piano and the chord symbols on soft strings.
 */
public object MidiFile {
    private const val TICKS = 480

    private class Event(val tick: Long, val order: Int, val bytes: ByteArray)

    public fun of(score: AbcScore): ByteArray {
        val end = tick(score.durationQuarters.toDouble())
        val tempo = 60_000_000 / score.bpm
        val tracks = listOf(
            track(end, listOf(Event(0, 0, byteArrayOf(0xFF.toByte(), 0x51, 3, (tempo shr 16).toByte(), (tempo shr 8).toByte(), tempo.toByte())))),
            notes(0, 73, 110, end, score.voice("Vocal").notes),
            notes(1, 0, 80, end, score.voice("Ins").notes),
            chords(2, 48, 52, end, score.voices.values.flatMap { it.chords }.sortedBy { it.onset }),
        )
        return ByteArrayOutputStream().apply {
            write("MThd".toByteArray()); int32(6); int16(1); int16(tracks.size); int16(TICKS)
            tracks.forEach { write("MTrk".toByteArray()); int32(it.size); write(it) }
        }.toByteArray()
    }

    /** MIDI pitches of a chord symbol (`Am7`, `F/C`), the bass first; empty when it is not one of the native symbols. */
    public fun chordPitches(symbol: String): List<Int> {
        if (!NativeAbc.CHORD.matcher(symbol).matches()) return emptyList()
        val (name, bass) = symbol.substringBefore('/') to symbol.substringAfter('/', "")
        val (root, used) = pitchClass(name)
        val steps = QUALITIES.getValue(name.substring(used))
        val low = if (bass.isEmpty()) root else pitchClass(bass).first
        return listOf(36 + low) + steps.map { 48 + (root + it) % 12 }.distinct().sorted()
    }

    private fun pitchClass(name: String): Pair<Int, Int> {
        val letter = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11).getValue(name[0])
        val marks = name.drop(1).takeWhile { it == '#' || it == 'b' }
        return (letter + marks.sumOf { if (it == '#') 1 else 11 }) % 12 to 1 + marks.length
    }

    /** Semitones above the root for every [NativeAbc.CHORD_QUALITIES]. */
    private val QUALITIES: Map<String, List<Int>> = mapOf(
        "" to listOf(0, 4, 7), "m" to listOf(0, 3, 7), "dim" to listOf(0, 3, 6), "aug" to listOf(0, 4, 8),
        "7" to listOf(0, 4, 7, 10), "maj7" to listOf(0, 4, 7, 11), "m7" to listOf(0, 3, 7, 10), "dim7" to listOf(0, 3, 6, 9),
        "m7b5" to listOf(0, 3, 6, 10), "sus4" to listOf(0, 5, 7), "sus2" to listOf(0, 2, 7), "6" to listOf(0, 4, 7, 9),
        "m6" to listOf(0, 3, 7, 9), "7sus4" to listOf(0, 5, 7, 10), "m(maj7)" to listOf(0, 3, 7, 11),
    )

    private fun tick(quarters: Double): Long = Math.round(quarters * TICKS)

    private fun notes(channel: Int, program: Int, velocity: Int, end: Long, notes: List<Note>): ByteArray =
        track(end, listOf(program(channel, program)) + notes.flatMap {
            note(channel, it.pitch, velocity, tick(it.onset.toDouble()), tick((it.onset + it.duration).toDouble()))
        })

    private fun chords(channel: Int, program: Int, velocity: Int, end: Long, chords: List<ChordEvent>): ByteArray =
        track(end, listOf(program(channel, program)) + chords.flatMapIndexed { i, c ->
            val stop = chords.getOrNull(i + 1)?.let { tick(it.onset.toDouble()) } ?: end
            chordPitches(c.symbol).flatMap { note(channel, it, velocity, tick(c.onset.toDouble()), stop) }
        })

    private fun program(channel: Int, program: Int) = Event(0, 0, byteArrayOf((0xC0 + channel).toByte(), program.toByte()))

    private fun note(channel: Int, pitch: Int, velocity: Int, from: Long, to: Long): List<Event> =
        if (to <= from || pitch !in 0..127) emptyList() else listOf(
            Event(from, 2, byteArrayOf((0x90 + channel).toByte(), pitch.toByte(), velocity.toByte())),
            Event(to, 1, byteArrayOf((0x80 + channel).toByte(), pitch.toByte(), 0)), // before a new note on the same tick
        )

    private fun track(end: Long, events: List<Event>): ByteArray = ByteArrayOutputStream().apply {
        var at = 0L
        for (e in events.sortedWith(compareBy({ it.tick }, { it.order }))) {
            varLength(e.tick - at)
            write(e.bytes)
            at = e.tick
        }
        varLength((end - at).coerceAtLeast(0))
        write(byteArrayOf(0xFF.toByte(), 0x2F, 0))
    }.toByteArray()

    private fun ByteArrayOutputStream.varLength(value: Long) {
        for (shift in listOf(21, 14, 7)) if (value shr shift > 0) write(((value shr shift).toInt() and 0x7F) or 0x80)
        write(value.toInt() and 0x7F)
    }

    private fun ByteArrayOutputStream.int32(v: Int) { int16(v ushr 16); int16(v) }
    private fun ByteArrayOutputStream.int16(v: Int) { write(v ushr 8); write(v) }
}
