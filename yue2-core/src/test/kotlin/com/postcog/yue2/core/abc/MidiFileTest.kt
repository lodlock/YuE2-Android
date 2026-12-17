package com.postcog.yue2.core.abc

import com.postcog.yue2.core.Samples
import java.io.ByteArrayInputStream
import javax.sound.midi.MidiSystem
import javax.sound.midi.ShortMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MidiFileTest {
    @Test fun playsTheScoresNotesAtTheirTimes() {
        val score = NativeAbc.parse(Samples.ABC)
        val s = MidiSystem.getSequence(ByteArrayInputStream(MidiFile.of(score))) // the JDK's own reader
        assertEquals(4, s.tracks.size)
        assertEquals(score.nominalSeconds, s.microsecondLength / 1e6, 0.01)
        fun ons(track: Int) = (0 until s.tracks[track].size()).map { s.tracks[track][it] }
            .filter { (it.message as? ShortMessage)?.command == ShortMessage.NOTE_ON }.map { it.tick to (it.message as ShortMessage).data1 }
        for ((track, name) in listOf(1 to "Vocal", 2 to "Ins")) {
            assertEquals(score.voice(name).notes.map { Math.round(it.onset.toDouble() * 480) to it.pitch }.sortedBy { it.first }, ons(track))
        }
        assertTrue(ons(3).size >= 3 * score.voice("Vocal").chords.size)
    }

    @Test fun readsEveryChordSymbol() {
        assertEquals(listOf(45, 48, 52, 55, 57), MidiFile.chordPitches("Am7"))
        assertEquals(listOf(36, 48, 53, 57), MidiFile.chordPitches("F/C"))
        assertEquals(listOf(46, 49, 53, 58), MidiFile.chordPitches("Bbm"))
        assertEquals(MidiFile.chordPitches("A"), MidiFile.chordPitches("Bbb"))
        for (q in NativeAbc.CHORD_QUALITIES) assertTrue(MidiFile.chordPitches("F#$q").size >= 4, q)
        assertEquals(emptyList(), MidiFile.chordPitches("H7"))
    }
}
