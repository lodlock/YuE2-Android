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
 *  - LM weights: for the manifest's backbones, the NPU buffer ggml-hexagon allocates for them, with the full LM head
 *    or with only the music-token rows the engine keeps when the model does not write its own score (patch
 *    yue2-lm-head-window: 32,769 of 184,704 rows). That is more than yue2.cpp's loaded size for the K-quants
 *    (Y-27: Q5_K_M 1,664.3 and 1,404.7 MiB on the phone against 1,542.4 loaded); Q8_0 has no gap (2,195.1).
 *    Q6_K is not measured: its loaded sizes are raised by the Q5_K_M gap (8%). For any other file,
 *    [LM_SHARE_OF_FILE] of it with the full head (the file also holds the NAR half);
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
     * NPU buffer of the AR half with the full head, and the MiB saved when only the music-token rows of the head are
     * loaded, by backbone file size (the manifest's three). Q5_K_M: 1,664.3 and 1,404.7 measured (build 16 and 21);
     * Q6_K: yue2.cpp's 1,695 and 243 times 1.08; Q8_0: 2,195.1 measured, 315 saved by the head's q8_0 rows.
     */
    private val KNOWN_LM_MB: Map<Long, Pair<Int, Int>> = mapOf(
        2_622_936_832L to (1665 to 260), // Q5_K_M
        2_943_331_072L to (1831 to 263), // Q6_K, estimated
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

    /** Backbone layers of the YuE2 3B release (AR and NAR halves alike). */
    public const val LAYERS: Int = 28

    /** Working space per session when the job is split: compute buffers, and the second session also maps the first one's activations. Not yet measured. */
    public const val SPLIT_MARGIN_MB: Int = 256

    /** Head (and embedding) share of the LM half for files outside the table (Q5_K_M: 295.9 of 1,542 MB). */
    private const val HEAD_SHARE_OF_LM: Double = 0.19

    /** Rows of the head the engine keeps when the model does not write its score. */
    private const val HEAD_WINDOW_SHARE: Double = 32769.0 / 184704.0

    /**
     * Per-session load of a job split at [splitLayer]: the first session holds the token embedding
     * and layers 0..splitLayer-1 with their KV cache, the second the remaining layers with theirs
     * and the LM head; the NAR half (loaded after the LM half has left) follows the same split.
     * The heavier phase of each session counts. Sizes: embedding = full head (both q6_K in Q5_K_M
     * and Q6_K, q8_0 in Q8_0, measured from the Q5_K_M file); an AR or NAR layer = (LM - 2 heads)
     * / [LAYERS] (the two halves' layers are the same size); KV evenly per layer.
     */
    public data class SplitResult(
        val splitLayer: Int,
        val firstMb: Int,
        val secondMb: Int,
        val kvMb: Int,
        val kvSets: Int,
        val marginMb: Int,
        val windowMb: Int,
    ) {
        val needMb: Int get() = maxOf(firstMb, secondMb) + marginMb
        val fits: Boolean get() = needMb <= windowMb

        public fun toMap(): Map<String, Any?> = linkedMapOf(
            "split_layer" to splitLayer, "first_session_mb_est" to firstMb, "second_session_mb_est" to secondMb,
            "kv_mb_est" to kvMb, "kv_sets" to kvSets, "margin_mb" to marginMb, "window_mb" to windowMb, "fits" to fits,
        )

        public fun describe(): String =
            "split at layer $splitLayer: about $firstMb MB on the first NPU session and $secondMb MB on the second " +
                "(+ $marginMb MB working space each, of $windowMb MB per session; song memory $kvMb MB" +
                (if (kvSets > 1) ", doubled by guidance" else "") + ")"
    }

    /** The split layer that loads the two sessions most evenly, with its loads. */
    public fun split(request: SongRequest, options: EngineOptions, modelBytes: Long, windowMb: Int = WINDOW_MB): SplitResult {
        val sets = EngineRequest.kvSets(request)
        val kv = EngineRequest.kvMegabytes(EngineRequest.maxSeq(request, options)) * sets
        val fullLm = lmMegabytes(modelBytes, fullHead = true).toDouble()
        val headFull = KNOWN_LM_MB[modelBytes]?.let { (_, saved) -> saved / (1 - HEAD_WINDOW_SHARE) } ?: (fullLm * HEAD_SHARE_OF_LM)
        val head = if (EngineRequest.plansScore(request)) headFull else headFull * HEAD_WINDOW_SHARE
        val layer = (fullLm - 2 * headFull) / LAYERS
        val kvLayer = kv.toDouble() / LAYERS
        fun loads(s: Int): Pair<Int, Int> {
            val first = maxOf(headFull + s * (layer + kvLayer), s * (layer + kvLayer))
            val second = maxOf((LAYERS - s) * (layer + kvLayer) + head, (LAYERS - s) * (layer + kvLayer))
            return ceil(first).toInt() to ceil(second).toInt()
        }
        val best = (1 until LAYERS).minBy { s -> loads(s).let { (a, b) -> maxOf(a, b) } }
        val (a, b) = loads(best)
        return SplitResult(best, a, b, kv, sets, SPLIT_MARGIN_MB, windowMb)
    }

    /** What a job will use: one session, or two with a split; [fits] says whether it can start. */
    public data class Plan(val one: Result, val two: SplitResult?) {
        val sessions: Int get() = if (two != null) 2 else 1
        val splitLayer: Int get() = two?.splitLayer ?: 0
        val fits: Boolean get() = two?.fits ?: one.fits

        public fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>("sessions" to sessions) +
            (two?.toMap() ?: one.toMap())

        public fun describe(): String = two?.describe() ?: one.describe()
    }

    public fun plan(request: SongRequest, options: EngineOptions, modelBytes: Long, windowMb: Int = WINDOW_MB): Plan {
        val one = check(request, options, modelBytes, windowMb)
        val useTwo = when (options.npuSessions) {
            NpuSessions.ONE -> false
            NpuSessions.TWO -> true
            NpuSessions.AUTO -> !one.fits
        }
        return Plan(one, if (useTwo) split(request, options, modelBytes, windowMb) else null)
    }

    /**
     * The longest duration, in whole seconds (at most [limitSeconds]), that fits for this request,
     * model and session choice ([plan]), or 0 when even the shortest does not.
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
            if (plan(request, options.copy(durationSeconds = s.toDouble()), modelBytes, windowMb).fits) best = s else break
        }
        return best
    }
}
