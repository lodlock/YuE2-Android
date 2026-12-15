package com.postcog.yue2.core.engine

import com.postcog.yue2.core.protocol.SongRequest
import kotlin.math.ceil

/**
 * Pre-flight check of a job against the NPU's memory window, run before the engine starts.
 *
 * ggml-hexagon maps every buffer it gives the NPU into the DSP's address space, which is capped
 * (max_vmem). On the OnePlus 15 (SM8850, Hexagon v81) it reported 3,347,095,552 bytes, 3,192 MiB.
 * The semantic stage holds the most at once: the language-model half of the backbone plus its KV
 * cache. Estimates, in MiB as yue2.cpp logs them:
 *  - LM weights: for the manifest's backbones, the size yue2.cpp loads (its docs/ARCHITECTURE.md
 *    table; Q5_K_M 1,542.4 and Q8_0 2,195.1 were also measured on the phone), less the LM head
 *    rows the engine leaves out when the model does not write its own score (patch
 *    yue2-lm-head-window: 32,769 of 184,704 rows kept); for any other file, [LM_SHARE_OF_FILE] of
 *    it with the full head (the file also holds the NAR half);
 *  - KV cache: [EngineRequest.kvMegabytes] per set times [EngineRequest.kvSets];
 *  - [MARGIN_MB] for the compute buffers (the Q8_0 167 s run fitted with 3,091 MiB of weights
 *    and cache, so they need less than ~100 MiB).
 * The check only estimates; ggml-hexagon's own allocation stays the authority, and the engine log
 * records what it did.
 */
public object NpuMemoryCheck {
    /** max_vmem measured on the OnePlus 15 (build 11, ggml-hexagon default for v75 and later). */
    public const val WINDOW_MB: Int = 3192
    public const val MARGIN_MB: Int = 64
    public const val LM_SHARE_OF_FILE: Double = 0.62

    public data class Result(
        val lmMb: Int,
        val kvMb: Int,
        val kvSets: Int,
        val marginMb: Int,
        val windowMb: Int,
    ) {
        val needMb: Int get() = lmMb + kvMb + marginMb
        val fits: Boolean get() = needMb <= windowMb
        val headroomMb: Int get() = windowMb - needMb

        public fun toMap(): Map<String, Any?> = linkedMapOf(
            "lm_mb_est" to lmMb, "kv_mb_est" to kvMb, "kv_sets" to kvSets, "margin_mb" to marginMb,
            "need_mb" to needMb, "window_mb" to windowMb, "fits" to fits,
        )

        public fun describe(): String =
            "needs about $needMb MB of the NPU's $windowMb MB window (model $lmMb MB + song memory $kvMb MB" +
                (if (kvSets > 1) ", doubled by guidance" else "") + " + $marginMb MB working space)"
    }

    /**
     * AR-half weights yue2.cpp loads with the full head, and the MiB saved when only the
     * music-token rows of the head are loaded, by backbone file size (the manifest's three). The
     * head is q6_K in Q5_K_M and Q6_K (1,680 bytes a row), q8_0 in Q8_0 (2,176 bytes a row).
     */
    private val KNOWN_LM_MB: Map<Long, Pair<Int, Int>> = mapOf(
        2_622_936_832L to (1543 to 243), // Q5_K_M
        2_943_331_072L to (1695 to 243), // Q6_K
        3_810_232_064L to (2196 to 315), // Q8_0
    )

    public fun lmMegabytes(modelBytes: Long, fullHead: Boolean = true): Int =
        KNOWN_LM_MB[modelBytes]?.let { (full, saved) -> if (fullHead) full else full - saved }
            ?: ceil(modelBytes / 1048576.0 * LM_SHARE_OF_FILE).toInt()

    public fun check(request: SongRequest, options: EngineOptions, modelBytes: Long, windowMb: Int = WINDOW_MB): Result {
        val sets = EngineRequest.kvSets(request)
        val kv = EngineRequest.kvMegabytes(EngineRequest.maxSeq(request, options)) * sets
        return Result(lmMegabytes(modelBytes, EngineRequest.plansScore(request)), kv, sets, MARGIN_MB, windowMb)
    }

    /**
     * The longest duration, in whole seconds (at most [limitSeconds]), that fits for this request
     * and model, or 0 when even the shortest does not.
     */
    public fun longestFittingSeconds(
        request: SongRequest,
        options: EngineOptions,
        modelBytes: Long,
        windowMb: Int = WINDOW_MB,
        limitSeconds: Int = 600,
    ): Int {
        var best = 0
        for (s in 1..limitSeconds) {
            if (check(request, options.copy(durationSeconds = s.toDouble()), modelBytes, windowMb).fits) best = s else break
        }
        return best
    }
}
