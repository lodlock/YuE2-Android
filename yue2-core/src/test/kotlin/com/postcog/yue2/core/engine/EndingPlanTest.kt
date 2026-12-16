package com.postcog.yue2.core.engine

import com.postcog.yue2.core.Samples
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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

    @Test fun offWhenItCannotApply() {
        assertNull(EndingPlan.of(song, EngineOptions(60.0, endWithScore = false)))
        assertNull(EndingPlan.of(song, EngineOptions(5.0))) // the quick speed test
        assertNull(EndingPlan.of(song.copy(abc = null), EngineOptions(60.0)))
    }
}
