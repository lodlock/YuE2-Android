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
    }

    @Test fun offWhenItCannotApply() {
        assertNull(EndingPlan.of(song, EngineOptions(60.0, endWithScore = false)))
        assertNull(EndingPlan.of(song, EngineOptions(5.0))) // the quick speed test
        assertNull(EndingPlan.of(song.copy(abc = null), EngineOptions(60.0)))
    }
}
