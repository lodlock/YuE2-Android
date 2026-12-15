package com.postcog.yue2.core.engine

import kotlin.test.Test
import kotlin.test.assertEquals

/** Lines copied from the first phone run (OnePlus 15, build 7, 15 Dec 2026). */
class EngineTimingsTest {
    private val lines = """
        [Load] LM backend: CPU (CPU threads: 4)
        [Store] Load LM: 1481 ms
        [AR] Semantic song 0: 3731 tokens prefilled, 197941 ms
        [AR] Semantic prefill: 197941 ms, CFG=1.00, top_k=100, budget=750, songs=1, batch=1
        [AR] Semantic: 750 tokens over 1 songs, 751 steps, 351.0 s (467.4 ms/step)
        [Store] Load NAR: 797 ms
        [NAR] Solved: T_lat=693, 1 variations, 32 steps, 3272426 ms (102263.3 ms/step)
        [Store] Load LM: 3148 ms
        [Store] Load NAR: 983 ms
        [NAR] Solved: T_lat=57, 1 variations, 32 steps, 286177 ms (8943.0 ms/step)
        [Store] Load VAE: 1212 ms
        [VAE] Tiled decode done: 2 tiles -> T_audio=1439936 (30.00s @ 48kHz), 59844 ms
        [Pipeline] Done: 1 tracks, 30.0 s of audio in 3982.0 s (0.0x realtime)
    """.trimIndent().lines()

    @Test fun phoneRun() {
        val t = EngineTimings()
        lines.forEach(t::add)
        assertEquals("CPU", t.backend)
        assertEquals(4, t.cpuThreads)
        assertEquals(mapOf("LM" to 4629L, "NAR" to 1780L, "VAE" to 1212L), t.loadMs.toMap())
        assertEquals(3731, t.prefillTokens["Semantic"])
        assertEquals(204.1, Math.round(t.decodeMsPerToken("Semantic")!! * 10) / 10.0)
        assertEquals(listOf(693, 57), t.narChunks.map { it.frames })
        assertEquals(3558603L, t.toMap()["nar_ms"])
        assertEquals(59844L, t.vaeMs)
        assertEquals(3982.0, t.totalSeconds)
        assertEquals(18.8, (t.toMap()["prefill_tokens_per_s"] as Map<*, *>)["Semantic"])
    }

    @Test fun hostRunVae() {
        val t = EngineTimings()
        t.add("[VAE] Decoded: T_latent=250 -> T_audio=479936 (10.00s @ 48kHz), 10797 ms")
        assertEquals(10797L, t.vaeMs)
    }
}
