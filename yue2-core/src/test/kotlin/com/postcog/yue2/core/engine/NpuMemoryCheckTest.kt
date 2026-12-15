package com.postcog.yue2.core.engine

import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NpuMemoryCheckTest {
    private val q5 = 2_622_936_832L
    private val q8 = 3_810_232_064L
    // Same text sizes as the owner's song (synthetic content): style 571, lyrics 2,088, ABC 3,715.
    private val song = SongRequest("x".repeat(571), "x".repeat(2088), Cot.FULL, abc = "x".repeat(3715))

    @Test fun measuredQ8RunFits() {
        // The 167 s Q8_0 run completed on the phone with max_seq 8192 (KV 896 MB, one set) with the
        // full head; with a supplied score the head is now the music-token window only.
        val r = NpuMemoryCheck.check(song, EngineOptions(167.0), q8)
        assertEquals(2196 - 315, r.lmMb)
        assertEquals(2196, NpuMemoryCheck.check(song.copy(abc = null), EngineOptions(167.0), q8).lmMb)
        assertEquals(896, r.kvMb)
        assertEquals(1, r.kvSets)
        assertTrue(r.fits, r.describe())
    }

    @Test fun longQ8SongDoesNotFitButQ5Does() {
        val r = NpuMemoryCheck.check(song, EngineOptions(360.0), q8)
        assertFalse(r.fits, r.describe())
        assertTrue(NpuMemoryCheck.check(song, EngineOptions(360.0), q5).fits)
        // The window head makes 300 s at Q8_0 fit with a supplied score
        assertTrue(NpuMemoryCheck.check(song, EngineOptions(300.0), q8).fits)
    }

    @Test fun guidanceDoublesTheCache() {
        val off = SongRequest("x".repeat(571), "x".repeat(2088), Cot.OFF)
        val r = NpuMemoryCheck.check(off, EngineOptions(120.0), q5)
        assertEquals(2, r.kvSets)
        assertEquals(2 * EngineRequest.kvMegabytes(EngineRequest.maxSeq(off, EngineOptions(120.0))), r.kvMb)
        assertEquals(1, EngineRequest.kvSets(off.copy(cfgScale = 1.0)))
    }

    @Test fun longestFittingIsConsistent() {
        val best = NpuMemoryCheck.longestFittingSeconds(song, EngineOptions(30.0), q8)
        assertTrue(best in 300..359, "$best")
        assertTrue(NpuMemoryCheck.check(song, EngineOptions(best.toDouble()), q8).fits)
        assertFalse(NpuMemoryCheck.check(song, EngineOptions(best + 1.0), q8).fits)
    }

    @Test fun unknownFileUsesShare() {
        assertEquals(620, NpuMemoryCheck.lmMegabytes(1000L * 1048576))
    }

    @Test fun powerModeWireNames() {
        assertEquals(NpuPowerMode.BURST, NpuPowerMode.fromWire(null))
        assertEquals(NpuPowerMode.SUSTAINED, NpuPowerMode.fromWire("sustained_high_performance"))
        assertEquals(NpuPowerMode.BALANCED, NpuPowerMode.fromWire("balanced"))
    }
}
