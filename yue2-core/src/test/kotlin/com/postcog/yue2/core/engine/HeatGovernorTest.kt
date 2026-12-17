package com.postcog.yue2.core.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class HeatGovernorTest {
    private fun run(mode: HeatMode, vararg status: Int) = HeatGovernor(mode).let { g -> status.map(g::restPercent) }

    @Test fun slowsDownThenPausesUntilBelowSevere() =
        assertEquals(listOf(0, 0, 33, -1, -1, 33, 0), run(HeatMode.EASE, 0, 1, 2, 3, 4, 2, 1))

    @Test fun staysCoolerByPausingUntilLight() =
        assertEquals(listOf(0, 33, 100, -1, -1, 33, 100), run(HeatMode.COOL, 0, 1, 2, 3, 2, 1, 2))

    @Test fun fullSpeedNeverRests() = assertEquals(listOf(0, 0, 0), run(HeatMode.FULL, 2, 3, 5))
}
