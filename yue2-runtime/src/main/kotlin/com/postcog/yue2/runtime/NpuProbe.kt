package com.postcog.yue2.runtime

/**
 * Asks the FastRPC driver about the Hexagon cDSP (the NPU). Only reads capabilities: nothing is
 * run on the DSP.
 */
public object NpuProbe {
    /** `enum remote_dsp_attributes` of FastRPC's remote.h. */
    public enum class Attribute(public val id: Int) {
        DOMAIN_SUPPORT(0),
        UNSIGNED_PD_SUPPORT(1),
        HVX_SUPPORT_64B(2),
        HVX_SUPPORT_128B(3),
        VTCM_PAGE(4),
        VTCM_COUNT(5),
        ARCH_VER(6),
        HMX_SUPPORT_DEPTH(7),
        HMX_SUPPORT_SPATIAL(8),
        ASYNC_FASTRPC_SUPPORT(9),
    }

    public const val CDSP_DOMAIN: Int = 3

    public data class Answer(val returnCode: Int, val value: Int) {
        val ok: Boolean get() = returnCode == 0
    }

    public data class Result(
        /** Native library loaded (false: libyue2probe.so itself failed to load). */
        val probeLoaded: Boolean,
        /** libcdsprpc.so was found and opened. */
        val fastRpcAvailable: Boolean,
        val error: String?,
        val answers: Map<Attribute, Answer>,
    ) {
        private fun value(a: Attribute): Int? = answers[a]?.takeIf { it.ok }?.value

        /** The Hexagon architecture, e.g. "v81", from the low byte of ARCH_VER (0x81). */
        val hexagonArch: String? get() = value(Attribute.ARCH_VER)?.let { v -> (v and 0xFF).takeIf { it != 0 }?.let { "v%x".format(it) } }

        /** The same as a number (0x81 -> 81) for comparisons. */
        val hexagonArchNumber: Int? get() = hexagonArch?.drop(1)?.toIntOrNull()

        /**
         * The compute DSP answered. DOMAIN_SUPPORT alone is not enough: on the OnePlus 15
         * (SM8850) it returns 0 while the same domain reports its version, HVX and VTCM.
         */
        val cdspPresent: Boolean
            get() = value(Attribute.DOMAIN_SUPPORT) == 1 || hexagonArch != null || (hvxContexts ?: 0) > 0

        /** Number of 128-byte HVX vector contexts. */
        val hvxContexts: Int? get() = value(Attribute.HVX_SUPPORT_128B)

        /** VTCM (on-chip NPU memory) in bytes: page size times page count. */
        val vtcmBytes: Long?
            get() {
                val page = value(Attribute.VTCM_PAGE) ?: return null
                val count = value(Attribute.VTCM_COUNT) ?: return null
                return page.toLong() * count
            }

        /**
         * Unsigned protection domains let an ordinary app run its own code on the DSP without a
         * Qualcomm-signed library. Custom NPU kernels (as in llama.cpp's Hexagon backend) need it.
         */
        val unsignedPd: Boolean get() = value(Attribute.UNSIGNED_PD_SUPPORT) == 1

        /**
         * HMX (the matrix unit) as FastRPC reports it. False means "not reported", not "absent":
         * the OnePlus 15 answers 0 here although v81 has HMX. Real use is proven by running
         * kernels, not by this query.
         */
        val hmxReported: Boolean get() = (value(Attribute.HMX_SUPPORT_DEPTH) ?: 0) > 0

        public fun toMap(): Map<String, Any?> = linkedMapOf(
            "probe_loaded" to probeLoaded,
            "fastrpc_available" to fastRpcAvailable,
            "error" to error,
            "cdsp_present" to cdspPresent,
            "hexagon_arch" to hexagonArch,
            "unsigned_pd" to unsignedPd,
            "hmx_reported" to hmxReported,
            "hvx_contexts" to hvxContexts,
            "vtcm_bytes" to vtcmBytes,
            "raw" to answers.map { (k, v) -> k.name to linkedMapOf("rc" to "0x%x".format(v.returnCode), "value" to "0x%x".format(v.value)) }.toMap(),
        )
    }

    private val loadError: String? = try {
        System.loadLibrary("yue2probe")
        null
    } catch (t: Throwable) {
        "${t.javaClass.simpleName}: ${t.message}"
    }

    @JvmStatic private external fun nativeQuery(domain: Int, attrs: IntArray): IntArray

    @JvmStatic private external fun nativeLastError(): String

    public fun query(domain: Int = CDSP_DOMAIN, attributes: List<Attribute> = Attribute.entries): Result {
        if (loadError != null) return Result(false, false, loadError, emptyMap())
        val raw = nativeQuery(domain, attributes.map { it.id }.toIntArray())
        val status = raw[0]
        val error = nativeLastError().ifEmpty { null }
        if (status != 0) return Result(true, false, error, emptyMap())
        val answers = attributes.mapIndexed { i, a -> a to Answer(raw[1 + 2 * i], raw[2 + 2 * i]) }.toMap()
        return Result(true, true, error, answers)
    }
}
