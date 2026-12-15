package com.postcog.yue2.core.engine

import com.postcog.yue2.core.Samples
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EngineRequestTest {
    @Test fun jsonUsesYue2CppFieldNames() {
        val r = SongRequest(Samples.STYLE, Samples.LYRICS, Cot.FULL, seed = 42, abc = Samples.ABC)
        val o = JSONObject(EngineRequest.toJson(r, EngineOptions(30.0, steps = 16)))
        assertEquals(setOf("style", "lyrics", "cot", "duration", "lm_seed", "seed", "steps", "output_format", "abc"), o.keySet())
        assertEquals("full", o.getString("cot"))
        assertEquals(42L, o.getLong("lm_seed"))
        assertEquals(42L, o.getLong("seed"))
        assertEquals(Samples.ABC, o.getString("abc"))
        assertEquals(30.0, o.getDouble("duration"))
    }

    @Test fun noAbcAndNoCfgFieldsWhenUnset() {
        val o = JSONObject(EngineRequest.toJson(SongRequest("s", "l", Cot.OFF), EngineOptions(10.0)))
        assertFalse(o.has("abc"))
        assertFalse(o.has("cfg_scale"))
    }

    @Test fun cacheIsSizedToTheJob() {
        val supplied = SongRequest(Samples.STYLE, Samples.LYRICS, Cot.FULL, abc = Samples.ABC)
        val short = EngineRequest.maxSeq(supplied, EngineOptions(30.0))
        assertTrue(short in 2048..4096, "$short")
        val planned = EngineRequest.maxSeq(supplied.copy(abc = null), EngineOptions(30.0))
        assertTrue(planned >= short + 4096, "$planned vs $short")
        // A ~163 s song with a long score: well under the full 24,576 context
        val song = SongRequest("x".repeat(571), "x".repeat(2088), Cot.FULL, abc = "x".repeat(3715))
        val seq = EngineRequest.maxSeq(song, EngineOptions(165.0))
        assertTrue(seq in 7168..9216, "$seq")
        assertTrue(EngineRequest.kvMegabytes(seq) < 1100)
        assertEquals(2688, EngineRequest.kvMegabytes(24576))
        assertEquals(0, EngineRequest.maxSeq(supplied, EngineOptions(600.0)) % 1024)
    }

    @Test fun flacJobsAskTheEngineForWav() {
        val r = SongRequest("s", "l", Cot.OFF)
        for ((fmt, wire) in listOf("flac16" to "wav16", "flac24" to "wav24", "mp3" to "mp3", "wav16" to "wav16")) {
            val o = EngineOptions(10.0, outputFormat = fmt)
            assertEquals(wire, JSONObject(EngineRequest.toJson(r, o)).getString("output_format"))
            assertEquals(fmt.startsWith("flac"), EngineRequest.flacOutput(o))
        }
        assertFailsWith<IllegalArgumentException> { EngineOptions(10.0, outputFormat = "flac32") }
    }

    @Test fun optionsAreValidated() {
        assertFailsWith<IllegalArgumentException> { EngineOptions(0.0) }
        assertFailsWith<IllegalArgumentException> { EngineOptions(10.0, steps = 0) }
        assertFailsWith<IllegalArgumentException> { EngineOptions(10.0, outputFormat = "ogg") }
    }
}
