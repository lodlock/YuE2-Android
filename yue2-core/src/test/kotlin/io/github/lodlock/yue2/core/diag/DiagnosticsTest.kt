package io.github.lodlock.yue2.core.diag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DiagnosticsTest {
    @Test fun stepLogsStartAndOkWithFields() {
        val sink = MemorySink()
        var now = 1000L
        val d = Diagnostics(sink, "s1") { now.also { now += 5 } }
        val v = d.step("probe", mapOf("a" to 1)) { put("arch", "v81"); 42 }
        assertEquals(42, v)
        val e = sink.snapshot()
        assertEquals(listOf(DiagPhase.START, DiagPhase.OK), e.map { it.phase })
        assertEquals("v81", e[1].data["arch"])
        assertTrue(e[1].durationMs!! > 0)
    }

    @Test fun stepLogsFailAndRethrows() {
        val sink = MemorySink()
        val d = Diagnostics(sink, "s1")
        assertFailsWith<IllegalStateException> { d.step("boom") { error("bad") } }
        val fail = sink.snapshot().last()
        assertEquals(DiagPhase.FAIL, fail.phase)
        assertEquals("java.lang.IllegalStateException", fail.data["error"])
    }

    @Test fun unfinishedStepsAreFound() {
        val sink = MemorySink()
        val d = Diagnostics(sink, "s1")
        d.step("a") { }
        sink.write(DiagEvent(0, 99, "s1", "native_call", DiagPhase.START, DiagLevel.INFO, "start"))
        assertEquals(listOf("native_call"), Diagnostics.unfinishedSteps(sink.snapshot()))
    }

    @Test fun jsonEscapes() {
        assertEquals("""{"k":"a\"b\\c\n","n":[1,2.5,null,true]}""", Json.write(linkedMapOf("k" to "a\"b\\c\n", "n" to listOf(1, 2.5, null, true))))
        assertEquals("\"NaN\"", Json.write(Double.NaN))
    }
}
