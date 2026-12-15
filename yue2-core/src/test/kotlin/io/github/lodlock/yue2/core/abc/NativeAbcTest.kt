/*
 * Test cases ported from `tests/test_skill_abc_tools.py` of the YuE2 repository
 * (Apache License 2.0, Copyright (c) 2026 the YuE2 authors), so this port is held to the same
 * expectations as the original.
 */
package io.github.lodlock.yue2.core.abc

import io.github.lodlock.yue2.core.Rational
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeAbcTest {
    private fun score(vocal: String, ins: String = "Z|", meter: String = "4/4", key: String = "C", extra: String = "") =
        "X:1\nT:\nM:$meter\nL:1/32\nQ:1/4=88\n" +
            "V: Vocal clef=treble name=\"Vocal Melody\" snm=\"Vocal\"\n" +
            "V: Ins clef=treble name=\"Ins Melody\" snm=\"Inst.\"\n" +
            "K:$key\n% verse\nV: Vocal\n$vocal\nV: Ins\n$ins\n$extra"

    private fun q(n: Int, d: Int = 1) = Rational.of(n, d)
    private fun note(onset: Int, pitch: Int, dur: Int) = Note(q(onset), pitch, q(dur))
    private fun pitches(text: String) = NativeAbc.parse(text).voice("Vocal").notes.map { it.pitch }

    @Test fun keyRelativePitch() {
        assertEquals(
            listOf(note(0, 66, 1), note(1, 61, 1), note(2, 65, 1), note(3, 65, 1)),
            NativeAbc.parse(score("F8C8=F8F8|", key = "D")).voice("Vocal").notes,
        )
    }

    @Test fun octaveAccidentalPropagation() = assertEquals(listOf(66, 78, 65, 77), pitches(score("^F8f8=F8f8|")))

    @Test fun barAccidentalReset() = assertEquals(listOf(66, 65), pitches(score("^F32|F32|", "Z2|")))

    @Test fun crossbarTie() {
        assertEquals(listOf(note(0, 66, 5), note(5, 65, 3)), NativeAbc.parse(score("^F32-|F8F24|", "Z2|")).voice("Vocal").notes)
    }

    @Test fun chordSplitTie() {
        val p = NativeAbc.parse(score("\"C\"C16-\"Am7\"C16|"))
        assertEquals(listOf(note(0, 60, 4)), p.voice("Vocal").notes)
        assertEquals(listOf(ChordEvent(q(0), "C"), ChordEvent(q(2), "Am7")), p.voice("Vocal").chords)
    }

    @Test fun doubleAccidentals() = assertEquals(listOf(67, 69), pitches(score("^^F16__B16|")))

    @Test fun minorKey() = assertEquals(66, pitches(score("F32|", key = "F#m"))[0])

    @Test fun inlineKeyChanges() = assertEquals(listOf(65, 66), pitches(score("F16[K:D]F16|", "z16[K:D]z16|")))

    @Test fun compoundMeter() = assertEquals(q(3), NativeAbc.parse(score("C8D8E8|", meter = "6/8")).voice("Vocal").time)

    @Test fun meterChange() {
        val tail = "V: Vocal\nM:3/4\nD24|\nV: Ins\nM:3/4\nZ|\n"
        assertEquals(q(7), NativeAbc.parse(score("C32|", extra = tail)).voice("Vocal").time)
    }

    @Test fun compressedRests() = assertEquals(4, NativeAbc.parse(score("Z4|", "Z4|")).voice("Vocal").bars.size)

    @Test fun stripKeepsHeader() {
        val src = score("\"Cmaj7/G\"C16\"Dbaug\"C16|", "E32|")
        val dest = NativeAbc.stripChords(src)
        assertTrue("name=\"Vocal Melody\"" in dest)
        assertTrue("name=\"Ins Melody\"" in dest)
        assertTrue(NativeAbc.compare(NativeAbc.parse(src), NativeAbc.parse(dest)).match)
        assertEquals(emptyList(), NativeAbc.parse(dest).voice("Vocal").chords)
    }

    @Test fun voiceSelection() {
        val dest = NativeAbc.parse(NativeAbc.stripChords(score("\"C\"C32|", "E32|"), "Ins"))
        assertEquals(emptyList(), dest.voice("Vocal").notes)
        assertEquals(listOf(note(0, 64, 4)), dest.voice("Ins").notes)
    }

    @Test fun equalSoundDifferentTies() =
        assertTrue(NativeAbc.compare(NativeAbc.parse(score("C32|")), NativeAbc.parse(score("C16-C16|"))).match)

    @Test fun rearticulationChanges() =
        assertFalse(NativeAbc.compare(NativeAbc.parse(score("C32|")), NativeAbc.parse(score("C16C16|"))).match)

    @Test fun onsetChanges() =
        assertFalse(NativeAbc.compare(NativeAbc.parse(score("C16z16|")), NativeAbc.parse(score("z16C16|"))).match)

    @Test fun tempoChangeExplicit() {
        val p = NativeAbc.parse(score("C32|"))
        val r = NativeAbc.parse(score("C32|").replace("=88", "=80"))
        assertFalse(NativeAbc.compare(p, r).match)
        assertTrue(NativeAbc.compare(p, r, allowTempoChange = true).match)
    }

    @Test fun badInputCases() {
        val examples = listOf(
            score("C16|"), score("C48|"), score("C32-|"), score("C32-|D32|", "Z2|"),
            score("C32-|z32|", "Z2|"), score("C32-|=C32|", "Z2|", key = "D").replace("C32-|", "^C32-|"),
            score("z32-|"), score("^z32|"), score("C10C22|"), score("C/2C31|"),
            score("(3C8D8E8|"), score("[CEG]32|"), score("C16>C16|"), score("{C}D32|"),
            score("C32||"), score("C32:|"), score("Z1|"), score("Z5|"),
            score("\"C13\"C32|"), score("\"A7alt\"C32|"), score("C32\"C\"|"),
            score("C32|", "\"C\"Z|"), score("C16[K:D]C16|"),
            score("C32|").replace("L:1/32", "L:1/3"),
            score("C32|").replace("K:C", "K:Cmix"), score("C32|").replace("% verse", "%%MIDI program 1"),
            score("C32|").replace("C32|", "C32|C32|C32|C32|C32|"),
            score("C32|", "Z2|"),
        )
        examples.forEachIndexed { i, text ->
            assertFailsWith<AbcException>("case $i") { NativeAbc.parse(text) }
        }
    }

    // From the CLI tests: CRLF input keeps its bytes through strip-chords and hashing.
    @Test fun crlfIsPreserved() {
        val src = "X:1\r\nT:\r\nM:4/4\r\nL:1/32\r\nQ:1/4=88\r\n" +
            "V: Vocal clef=treble name=\"Vocal Melody\" snm=\"Vocal\"\r\n" +
            "V: Ins clef=treble name=\"Ins Melody\" snm=\"Inst.\"\r\nK:C\r\n" +
            "% verse\r\nV: Vocal\r\n\"C\"C32|\r\nV: Ins\r\nZ|\r\n"
        assertEquals(src.replace("\"C\"C32", "C32"), NativeAbc.stripChords(src))
        assertEquals(64, NativeAbc.parse(src).sha256.length)
    }
}
