package io.github.lodlock.yue2.core.abc

import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Runs the Kotlin port over scores that were checked by upstream's Python `abc_tools.py`
 * (fixtures generated with seeded random scores and random one-character mutations) and
 * requires the same verdict, the same inspection report and the same chord-stripped text.
 */
class UpstreamParityTest {
    private val cases: JSONArray = JSONArray(
        javaClass.getResourceAsStream("/abc_parity_fixtures.json")!!.bufferedReader().readText(),
    )

    @Test fun sameVerdictReportAndStrip() {
        var valid = 0
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val abc = case.getString("abc")
            val upstreamOk = case.getBoolean("ok")
            val score = try {
                NativeAbc.parse(abc)
            } catch (e: AbcException) {
                if (upstreamOk) fail("case $i: upstream accepts, port rejects: ${e.message}\n$abc")
                assertEquals(case.getString("error"), e.message, "case $i error text")
                continue
            }
            if (!upstreamOk) fail("case $i: upstream rejects (${case.getString("error")}), port accepts\n$abc")
            valid++
            assertSameJson(case.getJSONObject("report"), score.report(), "case $i report")
            for (keep in listOf("both", "Vocal", "Ins")) {
                val expected = case.opt("strip_$keep")
                val actual = runCatching { NativeAbc.stripChords(abc, keep) }.getOrNull()
                if (expected == JSONObject.NULL) assertEquals(null, actual, "case $i strip $keep") else assertEquals(expected, actual, "case $i strip $keep")
            }
        }
        assertTrue(valid > 100, "expected many valid fixtures, got $valid")
    }

    private fun assertSameJson(expected: Any?, actual: Any?, where: String) {
        when (expected) {
            is JSONObject -> {
                val map = actual as Map<*, *>
                assertEquals(expected.keySet(), map.keys.map { it.toString() }.toSet(), "$where keys")
                for (k in expected.keySet()) assertSameJson(expected.get(k), map[k], "$where.$k")
            }
            is JSONArray -> {
                val list = actual as List<*>
                assertEquals(expected.length(), list.size, "$where length")
                for (i in 0 until expected.length()) assertSameJson(expected.get(i), list[i], "$where[$i]")
            }
            is Number -> assertEquals(expected.toDouble(), (actual as Number).toDouble(), 1e-9, where)
            else -> assertEquals(expected, actual, where)
        }
    }
}
