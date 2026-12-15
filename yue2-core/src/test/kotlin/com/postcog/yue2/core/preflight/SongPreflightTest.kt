package com.postcog.yue2.core.preflight

import com.postcog.yue2.core.protocol.Cot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SongPreflightTest {
    private val abc = "X:1\nT:\nM:4/4\nL:1/32\nQ:1/4=88\n" +
        "V: Vocal clef=treble name=\"Vocal Melody\" snm=\"Vocal\"\n" +
        "V: Ins clef=treble name=\"Ins Melody\" snm=\"Inst.\"\n" +
        "K:G\n% verse\nV: Vocal\n\"G\"B8d8\"Am7\"c8A8|\"D7\"F16\"G\"G16|\nV: Ins\nZ2|\n"

    @Test fun fullSongWithLyricsAndAbcPasses() {
        val r = SongPreflight.check("pop, 88 BPM", "[Verse]\nla la", Cot.FULL, 1, abc)
        assertTrue(r.ok, r.findings.toString())
        assertTrue(r.findings.none { it.severity == Severity.WARNING }, r.findings.toString())
    }

    @Test fun melodyModeWarnsAboutChordsAndTempo() {
        val r = SongPreflight.check("pop, 100 BPM", "[Verse]\nla la", Cot.MELODY, 1, abc)
        assertTrue(r.ok)
        assertTrue(r.findings.any { it.code == "abc_mode" })
        assertTrue(r.findings.any { it.code == "tempo" })
    }

    @Test fun badAbcAndOffModeAreErrors() {
        assertFalse(SongPreflight.check("pop", "[Verse]\nx", Cot.FULL, 1, "X:1\nT:My song").ok)
        assertFalse(SongPreflight.check("pop", "[Verse]\nx", Cot.OFF, 1, abc).ok)
    }
}

class SamplesTest {
    @org.junit.Test fun sampleSongIsClean() {
        val r = SongPreflight.check(com.postcog.yue2.core.Samples.STYLE, com.postcog.yue2.core.Samples.LYRICS, Cot.FULL, 831001, com.postcog.yue2.core.Samples.ABC)
        kotlin.test.assertTrue(r.ok && r.findings.none { it.severity != Severity.INFO }, r.findings.toString())
        kotlin.test.assertEquals(8, r.score!!.measureCount)
        // The upstream tool accepts it too: see UpstreamParityTest's fixtures for the dialect.
        val stripped = com.postcog.yue2.core.abc.NativeAbc.stripChords(com.postcog.yue2.core.Samples.ABC)
        kotlin.test.assertFalse('"' in stripped.lines().drop(8).joinToString(""))
    }

    @Test fun lengthCapLeavesRoomForAnEnding() {
        // the phone's 162.6 s score was capped at 167 s and cut mid-phrase
        assertEquals(188, SongPreflight.lengthCapForScore(162.64462809917356))
        assertEquals(30, SongPreflight.lengthCapForScore(10.0))
        assertEquals(600, SongPreflight.lengthCapForScore(590.0))
    }

    @Test fun lyricsWithoutAnOutroGetAHint() {
        fun codes(lyrics: String) = SongPreflight.check("pop", lyrics, Cot.OFF, 1, null).findings.map { it.code }
        assertTrue("lyrics_ending" in codes("[Verse]\nla la la\n[Chorus]\nhey hey\n"))
        assertFalse("lyrics_ending" in codes("[Verse]\nla la la\n[Outro]\n"))
        assertFalse("lyrics_ending" in codes("[Verse]\nla la la\n[Final Chorus / Fade out]\nhey\n"))
    }
}
