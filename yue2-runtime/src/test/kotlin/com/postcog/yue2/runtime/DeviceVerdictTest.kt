package com.postcog.yue2.runtime

import com.postcog.yue2.runtime.NpuProbe.Answer
import com.postcog.yue2.runtime.NpuProbe.Attribute
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceVerdictTest {
    private fun npu(arch: Int, unsigned: Int = 1, hmx: Int = 32) = NpuProbe.Result(
        probeLoaded = true, fastRpcAvailable = true, error = null,
        answers = mapOf(
            Attribute.DOMAIN_SUPPORT to Answer(0, 1),
            Attribute.UNSIGNED_PD_SUPPORT to Answer(0, unsigned),
            Attribute.ARCH_VER to Answer(0, arch),
            Attribute.HMX_SUPPORT_DEPTH to Answer(0, hmx),
        ),
    )
    private val gb12 = 12L * 1024 * 1024 * 1024

    @Test fun archIsLowByteInHex() {
        assertEquals("v81", npu(0x81).hexagonArch)
        assertEquals(81, npu(0x81).hexagonArchNumber)
        assertEquals("v79", npu(0x8D79).hexagonArch)
        assertNull(npu(0).hexagonArch)
    }

    @Test fun unknownSocWithV81() {
        val v = DeviceProbe.verdict("SM8845", null, npu(0x81), gb12)
        assertTrue(v.any { "v81" in it && "unsigned PD yes" in it && "HMX reported" in it }, v.toString())
        assertTrue(v.any { "Custom NPU kernels: possible" in it }, v.toString())
        assertTrue(v.any { "matches a listed SoC" in it }, v.toString())
    }

    @Test fun mismatchAndNoUnsignedPd() {
        val known = DeviceProbe.KNOWN_SOCS.first { it.model == "SM8850" }
        val v = DeviceProbe.verdict("SM8850", known, npu(0x79, unsigned = 0), gb12)
        assertTrue(v.any { it.startsWith("Note:") }, v.toString())
        assertTrue(v.any { "unlikely" in it }, v.toString())
        assertTrue(v.any { "official Android list" in it }, v.toString())
    }

    /** The exact answers of the owner's OnePlus 15 (SM8850), YuE2 Lab build 2, 14 Dec 2026. */
    private val onePlus15 = NpuProbe.Result(
        probeLoaded = true, fastRpcAvailable = true, error = null,
        answers = mapOf(
            Attribute.DOMAIN_SUPPORT to Answer(0, 0x0),
            Attribute.UNSIGNED_PD_SUPPORT to Answer(0, 0x1),
            Attribute.HVX_SUPPORT_64B to Answer(0, 0x0),
            Attribute.HVX_SUPPORT_128B to Answer(0, 0x8),
            Attribute.VTCM_PAGE to Answer(0, 0x800000),
            Attribute.VTCM_COUNT to Answer(0, 0x1),
            Attribute.ARCH_VER to Answer(0, 0x8081),
            Attribute.HMX_SUPPORT_DEPTH to Answer(0, 0x0),
            Attribute.HMX_SUPPORT_SPATIAL to Answer(0, 0x0),
            Attribute.ASYNC_FASTRPC_SUPPORT to Answer(0, 0x0),
        ),
    )

    @Test fun onePlus15RealAnswers() {
        assertTrue(onePlus15.cdspPresent)
        assertEquals("v81", onePlus15.hexagonArch)
        assertEquals(8, onePlus15.hvxContexts)
        assertEquals(8L * 1024 * 1024, onePlus15.vtcmBytes)
        assertTrue(!onePlus15.hmxReported)
        val known = DeviceProbe.KNOWN_SOCS.first { it.model == "SM8850" }
        val v = DeviceProbe.verdict("SM8850", known, onePlus15, 15111L * 1024 * 1024)
        assertTrue(v.none { "no compute DSP" in it }, v.toString())
        assertTrue(v.any { "v81" in it && "VTCM 8 MB" in it && "not reported" in it }, v.toString())
        assertTrue(v.any { "Custom NPU kernels: possible" in it }, v.toString())
        assertTrue(v.none { it.startsWith("Note:") }, v.toString())
    }

    @Test fun noFastRpc() {
        val r = NpuProbe.Result(true, false, "dlopen failed", emptyMap())
        assertTrue(DeviceProbe.verdict(null, null, r, gb12).any { "dlopen failed" in it })
    }
}
