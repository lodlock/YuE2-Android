package com.postcog.yue2.core.engine

import com.postcog.yue2.core.Samples
import com.postcog.yue2.core.abc.AbcScore
import com.postcog.yue2.core.abc.NativeAbc
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EndingPlanTest {
    // The sample: 8 bars of 4/4 at 88 bpm, 21.82 s, sung to the last beat
    private val song = SongRequest(Samples.STYLE, Samples.LYRICS, Cot.FULL, abc = Samples.ABC)
    private val bar = 240.0 / 88 * 25

    private fun withOutro(bars: Int) = (if (bars == 1) "Z" else "Z$bars").let {
        song.copy(abc = Samples.ABC + "% outro\nV: Vocal\n$it|\nV: Ins\n$it|\n")
    }

    @Test fun stopsAtTheScoresEnd() {
        val p = EndingPlan.of(withOutro(4), EngineOptions(60.0))!!
        assertEquals(kotlin.math.ceil(12 * bar - 15).toInt(), p.startFrame)
        assertEquals(kotlin.math.floor(12 * bar).toInt(), p.stopFrame)
        assertEquals(kotlin.math.ceil(8 * bar).toInt(), p.outroStartFrame)
    }

    @Test fun cutsASilentLastBarShort() {
        val p = EndingPlan.of(withOutro(1), EngineOptions(60.0))!!
        assertEquals(kotlin.math.floor(8 * bar + 30).toInt(), p.stopFrame)
        assertEquals(kotlin.math.ceil(8 * bar + 15).toInt(), p.startFrame)
    }

    @Test fun neverPushesWhileTheScoreStillSings() {
        val p = EndingPlan.of(song, EngineOptions(60.0))!!
        assertEquals(kotlin.math.ceil(8 * bar).toInt(), p.startFrame)
        assertEquals(kotlin.math.floor(8 * bar + 15).toInt(), p.stopFrame)
        assertEquals(0, p.outroStartFrame)
    }

    @Test fun cutsTheRequestToTheLastSungSection() {
        val p = EndingPlan.of(withOutro(4), EngineOptions(60.0))!!
        assertEquals(kotlin.math.ceil(4 * bar).toInt(), p.outroFromFrame)
        val short = p.outroRequest!!
        assertEquals(Samples.LYRICS.substring(Samples.LYRICS.indexOf("[Chorus]")), short.lyrics)
        val lines = short.abc!!.lines()
        assertEquals(Samples.ABC.lines().take(8) + "% chorus", lines.take(9))
        assertEquals(listOf("% chorus", "% outro"), lines.filter { it.startsWith("%") })
        assertEquals(song.style, short.style)
        // An outro heading in the lyrics goes along
        val tagged = withOutro(4).copy(lyrics = Samples.LYRICS + "\n\n[Outro]")
        assertEquals("[Chorus][Outro]", EndingPlan.of(tagged, EngineOptions(60.0))!!.outroRequest!!.lyrics.lines().filter { it.startsWith("[") }.joinToString(""))
    }

    @Test fun keepsTheKeyInForceAtTheCut() {
        val keyed = withOutro(4).let { r ->
            r.copy(abc = r.abc!!.replaceFirst("% verse\nV: Vocal\n", "% verse\nV: Vocal\nK:C\n").replaceFirst("V: Ins\nZ4", "V: Ins\nK:C\nZ4"))
        }
        assertEquals("K:C", EndingPlan.of(keyed, EngineOptions(60.0))!!.outroRequest!!.abc!!.lines()[7])
    }

    @Test fun findsTheLongestRestBetweenSungNotes() {
        val o = EngineOptions(90.0)
        assertEquals(100, EndingPlan.of(song, o)!!.restFrames) // no long rest: the 4 s minimum
        assertEquals(100, EndingPlan.of(withOutro(4), o)!!.restFrames) // the outro does not count
        val verse = Samples.ABC.substring(Samples.ABC.indexOf("% verse"), Samples.ABC.indexOf("% chorus"))
        val interlude = withOutro(4).let { it.copy(abc = it.abc + verse) }
        // four bars of outro, now an interlude, and the half-beat rests around it
        assertEquals(kotlin.math.ceil(4 * bar).toInt(), EndingPlan.of(interlude, o)!!.restFrames)
    }

    @Test fun noShortRequestWhenItCannotBeCut() {
        val o = EngineOptions(60.0)
        assertNull(EndingPlan.of(withOutro(1), o)!!.outroRequest) // too short to check for singing
        assertNull(EndingPlan.of(withOutro(4).copy(lyrics = "la la"), o)!!.outroRequest)
        assertNull(EndingPlan.of(withOutro(4).copy(lyrics = Samples.LYRICS + "\n\n[Bridge]\nla\n\n[Verse]\nla"), o)!!.outroRequest)
        val unnamed = withOutro(4).let { it.copy(abc = it.abc!!.lines().filter { l -> !l.startsWith("%") }.joinToString("\n")) }
        assertNull(EndingPlan.of(unnamed, o)!!.outroRequest)
    }

    @Test fun leavesNothingToSingInTheLastBars() {
        val p = EndingPlan.of(withOutro(4), EngineOptions(60.0))!!
        val rested = NativeAbc.parse(p.restedRequest!!.abc!!)
        val short = NativeAbc.parse(p.outroRequest!!.abc!!)
        fun lastSung(s: AbcScore) = s.voice("Vocal").notes.maxOf { (it.onset + it.duration).toDouble() }
        assertEquals(short.durationQuarters, rested.durationQuarters)
        assertEquals(short.voice("Ins").notes, rested.voice("Ins").notes)
        assertEquals(short.voices.values.map { it.chords }, rested.voices.values.map { it.chords })
        assertTrue(lastSung(rested) <= 8.0 && lastSung(short) > 12.0) // two of the chorus's four bars at 2.7 s a bar
        assertEquals(p.outroRequest!!.lyrics, p.restedRequest!!.lyrics)
    }

    @Test fun splitsTheSongIntoItsSungSections() {
        val o = EngineOptions(90.0)
        val p = EndingPlan.of(withOutro(4), o)!!
        assertEquals(listOf(0, kotlin.math.ceil(4 * bar).toInt()), p.sections.map { it.fromFrame })
        assertEquals(listOf(kotlin.math.ceil(4 * bar).toInt(), kotlin.math.ceil(8 * bar).toInt()), p.sections.map { it.toFrame })
        assertEquals(listOf(0, 1), p.sections.map { it.words })
        assertEquals(1, p.sections[0].backFrame)
        assertEquals(listOf("[Verse]", "[Chorus]"), p.sections.map { it.request.lyrics.lines().first() })
        p.sections.forEach { assertEquals(4, NativeAbc.parse(it.request.abc!!).measureCount) }
        p.sections.forEach {
            val sung = NativeAbc.parse(it.request.abc!!)
            val unsung = NativeAbc.parse(it.unsung!!.abc!!)
            assertTrue(sung.voice("Vocal").notes.isNotEmpty() && unsung.voice("Vocal").notes.isEmpty())
            assertEquals(sung.voice("Ins").notes, unsung.voice("Ins").notes)
            assertEquals(sung.voices.values.map { v -> v.chords }, unsung.voices.values.map { v -> v.chords })
            assertEquals(it.request.lyrics.lines().first(), it.unsung!!.lyrics)
        }
        // A verse after the outro, now an interlude: drawn again from before the interlude; the same words share a number
        val verse = Samples.ABC.substring(Samples.ABC.indexOf("% verse"), Samples.ABC.indexOf("% chorus"))
        val longer = withOutro(4).let { it.copy(abc = it.abc + verse, lyrics = it.lyrics + "\n\n" + it.lyrics.substringBefore("[Chorus]")) }
        val q = EndingPlan.of(longer, o)!!
        assertEquals(listOf(0, 1, 0), q.sections.map { it.words })
        assertEquals(kotlin.math.ceil(8 * bar - 12.5).toInt(), q.sections[2].backFrame)
        // No one-to-one match between lyrics and score: no checks
        assertTrue(EndingPlan.of(song.copy(lyrics = "[Verse]\nla"), o)!!.sections.isEmpty())
        assertTrue(p.redrawJson(o).contains("\"sections\":[{"))
    }

    @Test fun asksOrFixes() {
        val o = EngineOptions(60.0)
        val p = EndingPlan.of(withOutro(4), o)!!
        assertTrue(p.redrawJson(o).startsWith("{\"ask\":true,\"redo\":\"\",\"new_ending\":false,"))
        assertTrue(p.redrawJson(o.copy(faults = FaultMode.AUTO)).startsWith("{\"ask\":false,"))
        // A fix always changes the song, whatever the setting says
        assertTrue(p.redrawJson(o, SongFix("1,2,3", true, 7)).startsWith("{\"ask\":false,\"redo\":\"1,2,3\",\"new_ending\":true,\"variant\":7,"))
        assertEquals("Sings in the instrumental outro (noticed at 2:28)", SongFault("outro", 148.8).describe())
    }

    @Test fun offWhenItCannotApply() {
        assertNull(EndingPlan.of(song, EngineOptions(60.0, endWithScore = false)))
        assertNull(EndingPlan.of(song, EngineOptions(5.0))) // the quick speed test
        assertNull(EndingPlan.of(song.copy(abc = null), EngineOptions(60.0)))
    }
}
