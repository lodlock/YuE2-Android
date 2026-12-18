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
        // The 167 s Q8_0 run completed on the phone with max_seq 8192 (KV 896 MB) and the full head;
        // the head is now the music-token window only, and the prompt estimate is larger (10,240).
        val r = NpuMemoryCheck.check(song, EngineOptions(167.0), q8)
        assertEquals(2196 - 315, r.lmMb)
        assertEquals(2196, NpuMemoryCheck.check(song.copy(abc = null), EngineOptions(167.0), q8).lmMb)
        assertEquals(1120, r.kvMb)
        assertEquals(1, r.kvSets)
        assertTrue(r.fits, r.describe())
    }

    @Test fun longQ8SongDoesNotFitButQ5Does() {
        val r = NpuMemoryCheck.check(song, EngineOptions(360.0), q8)
        assertFalse(r.fits, r.describe())
        assertTrue(NpuMemoryCheck.check(song, EngineOptions(360.0), q5).fits)
        // The window head makes 230 s at Q8_0 fit with a supplied score
        assertTrue(NpuMemoryCheck.check(song, EngineOptions(230.0), q8).fits)
    }

    @Test fun guidanceDoublesTheCache() {
        val off = SongRequest("x".repeat(571), "x".repeat(2088), Cot.OFF)
        val r = NpuMemoryCheck.check(off, EngineOptions(120.0), q5)
        assertEquals(2, r.kvSets)
        assertEquals(2 * EngineRequest.kvMegabytes(EngineRequest.maxSeq(off, EngineOptions(120.0))), r.kvMb)
        assertEquals(1, EngineRequest.kvSets(off.copy(cfgScale = 1.0)))
    }

    @Test fun longestFittingIsConsistent() {
        val one = EngineOptions(30.0, npuSessions = NpuSessions.ONE)
        val best = NpuMemoryCheck.longestFittingSeconds(song, one, q8)
        assertTrue(best in 230..299, "$best")
        assertTrue(NpuMemoryCheck.check(song, EngineOptions(best.toDouble()), q8).fits)
        assertFalse(NpuMemoryCheck.check(song, EngineOptions(best + 1.0), q8).fits)
        // With a second session allowed, the longest song the engine takes (600 s) fits at Q8_0
        assertEquals(600, NpuMemoryCheck.longestFittingSeconds(song, EngineOptions(30.0), q8))
    }

    @Test fun autoUsesASecondSessionOnlyWhenOneIsTooSmall() {
        val short = NpuMemoryCheck.plan(song, EngineOptions(167.0), q8)
        assertEquals(1, short.sessions)
        assertEquals(0, short.splitLayer)
        val long = NpuMemoryCheck.plan(song, EngineOptions(360.0), q8)
        assertEquals(2, long.sessions)
        assertTrue(long.fits, long.describe())
        assertFalse(NpuMemoryCheck.plan(song, EngineOptions(360.0, npuSessions = NpuSessions.ONE), q8).fits)
        assertEquals(2, NpuMemoryCheck.plan(song, EngineOptions(30.0, npuSessions = NpuSessions.TWO), q5).sessions)
    }

    @Test fun splitBalancesTheSessions() {
        val r = NpuMemoryCheck.split(song, EngineOptions(360.0), q8)
        assertTrue(r.splitLayer in 10..16, r.describe())
        // Q8_0 at 360 s: LM 2,196 MB (head 383, embedding 383, 28 layers of ~51 MB) + KV 1,568 MB
        assertEquals(1568, r.kvMb)
        assertTrue(maxOf(r.firstMb, r.secondMb) - minOf(r.firstMb, r.secondMb) < 120, r.describe())
        assertTrue(r.firstMb + r.secondMb in 3400..3650, r.describe())
        // Q5_K_M: the embedding and head are the measured 295.9 MB each
        val q5r = NpuMemoryCheck.split(song.copy(abc = null), EngineOptions(30.0), q5)
        assertTrue(q5r.firstMb in 900..1300 && q5r.secondMb in 900..1300, q5r.describe())
    }

    @Test fun q5UsesTheNpuBufferItWasMeasuredAt() {
        // Y-27: the NPU buffer of Q5_K_M is larger than the size yue2.cpp loads
        assertEquals(1405, NpuMemoryCheck.check(song, EngineOptions(30.0), q5).lmMb)
        assertEquals(1665, NpuMemoryCheck.check(song.copy(abc = null), EngineOptions(30.0), q5).lmMb)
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
