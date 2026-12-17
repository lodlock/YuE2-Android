package com.postcog.yue2.core.engine

import com.postcog.yue2.core.diag.Json
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import com.postcog.yue2.core.protocol.YuE2Tokens
import kotlin.math.ceil

/** Engine-side settings that are not part of YuE2's prompt. */
public data class EngineOptions(
    /** Target length in seconds: the semantic stage stops at this budget. */
    val durationSeconds: Double,
    /** Flow-matching ODE steps (upstream default 32). */
    val steps: Int = 32,
    /**
     * "mp3", "wav16", "wav24", "wav32", or "flac16"/"flac24": yue2.cpp writes the WAV of that
     * depth and the engine process converts it losslessly to FLAC ([EngineRequest.flacOutput]).
     */
    val outputFormat: String = "mp3",
    /** CPU threads for the engine; 0 keeps yue2.cpp's own choice (half the cores). */
    val cpuThreads: Int = 0,
    /** Where the model stages run; see [ComputeDevice]. */
    val device: ComputeDevice = ComputeDevice.AUTO,
    /** NPU clock profile; see [NpuPowerMode]. Ignored on the CPU. */
    val powerMode: NpuPowerMode = NpuPowerMode.BURST,
    /** One or two NPU sessions; see [NpuSessions]. Ignored on the CPU. */
    val npuSessions: NpuSessions = NpuSessions.AUTO,
    /** Help a song with a supplied score end where the score ends; see [EndingPlan]. */
    val endWithScore: Boolean = true,
    /** What to do when the song leaves its score; needs [endWithScore]. */
    val faults: FaultMode = FaultMode.ASK,
    /** What to do when the phone gets hot. */
    val heat: HeatMode = HeatMode.EASE,
) {
    init {
        require(durationSeconds > 0 && durationSeconds <= 600) { "duration must be in (0, 600] seconds" }
        require(steps in 1..200) { "steps must be in 1..200" }
        require(outputFormat in EngineRequest.OUTPUT_FORMATS) { "unknown output format" }
        require(cpuThreads in 0..32) { "cpu threads must be in 0..32" }
    }
}

/**
 * Compute device choice. [NPU] is strict: the job fails at stage "device" when the Hexagon NPU
 * cannot start, rather than quietly running on the CPU. [AUTO] tries the NPU and falls back to the
 * CPU with a FALLBACK line in the log; the result's "device" field says what was used.
 */
public enum class ComputeDevice(public val wire: String, public val label: String) {
    AUTO("auto", "Automatic (NPU, else CPU)"),
    NPU("npu", "NPU only"),
    CPU("cpu", "CPU only");

    public companion object {
        public fun fromWire(wire: String?): ComputeDevice = entries.firstOrNull { it.wire == wire } ?: AUTO
    }
}

/**
 * Clock and voltage profile ggml-hexagon asks the NPU for at session start
 * (GGML_HEXAGON_POWER_MODE; the wire names are ggml-hexagon's). [BURST] is ggml-hexagon's default
 * and the fastest; on a 167 s song it reached thermal "severe" in about five minutes. The others
 * trade speed for heat over long runs.
 */
public enum class NpuPowerMode(public val wire: String, public val label: String) {
    BURST("burst", "Burst (fastest, hottest)"),
    SUSTAINED("sustained_high_performance", "Sustained (steady clocks for long songs)"),
    BALANCED("balanced", "Balanced (coolest, slowest)");

    public companion object {
        public fun fromWire(wire: String?): NpuPowerMode = entries.firstOrNull { it.wire == wire } ?: BURST
    }
}

/**
 * How many ggml-hexagon sessions a job may use. One session maps at most ~3.2 GB (its DSP address
 * space); a second session (HTP1, same DSP) has a window of its own, and the engine then splits
 * the backbone by layer across the two (patch yue2-two-sessions). [AUTO] uses the second session
 * only for a job that does not fit in one, so jobs that fit run exactly as before. The split is
 * new and not yet measured on a phone.
 */
public enum class NpuSessions(public val wire: String, public val label: String) {
    AUTO("auto", "Automatic (a second session only when one is too small)"),
    ONE("1", "One session"),
    TWO("2", "Two sessions (experimental)");

    public companion object {
        public fun fromWire(wire: String?): NpuSessions = entries.firstOrNull { it.wire == wire } ?: AUTO
    }
}

/** Builds yue2.cpp's request JSON (field names from its request.cpp) and sizes the KV cache. */
public object EngineRequest {
    /** Semantic codec frames per second of audio. */
    public const val FRAME_RATE: Int = 25

    public val OUTPUT_FORMATS: Set<String> = setOf("mp3", "wav16", "wav24", "wav32", "flac16", "flac24")

    /** The format yue2.cpp itself writes: FLAC jobs ask it for the WAV of the same depth. */
    public fun engineFormat(format: String): String = when (format) {
        "flac16" -> "wav16"
        "flac24" -> "wav24"
        else -> format
    }

    /** True when the engine process should turn yue2.cpp's WAV into FLAC after the job. */
    public fun flacOutput(options: EngineOptions): Boolean = options.outputFormat.startsWith("flac")

    public fun toJson(request: SongRequest, options: EngineOptions): String {
        val map = linkedMapOf<String, Any?>(
            "style" to request.style,
            "lyrics" to request.lyrics,
            "cot" to request.cot.wire,
            "duration" to options.durationSeconds,
            // YuE2's release draws tokens and noise from one seed; yue2.cpp splits them. Same value.
            "lm_seed" to request.seed,
            "seed" to request.seed,
            "steps" to options.steps,
            "output_format" to engineFormat(options.outputFormat),
        )
        request.abc?.let { map["abc"] = it }
        request.cfgScale?.let { map["cfg_scale"] = it }
        return Json.write(map)
    }

    /**
     * KV-cache length to allocate. The full context (24,576) costs about 2.7 GB on its own, so the
     * cache is sized to the job: an upper estimate of the prompt ([promptTokens]), the score budget
     * when the model plans one, and the semantic frames of the target duration, rounded up to 1,024.
     */
    public fun maxSeq(request: SongRequest, options: EngineOptions): Int {
        val prompt = promptTokens(request)
        val plan = if (request.cot != Cot.OFF && request.abc == null) 4096 else 0
        val semantic = ceil(options.durationSeconds * FRAME_RATE).toInt() + 64
        val total = prompt + plan + semantic
        val rounded = ((total + 1023) / 1024) * 1024
        return rounded.coerceIn(2048, YuE2Tokens.CONTEXT)
    }

    /**
     * Upper estimate of the prompt's tokens (no tokenizer here). ABC is dense in single-character
     * tokens: 0.5 to 0.81 tokens per character measured with the model's tokenizer, so it counts
     * one token per UTF-8 byte, which a BPE token can never exceed. Style and lyrics measured 0.2
     * to 0.3 and count one per two bytes. 192 covers the section markers.
     */
    public fun promptTokens(request: SongRequest): Int {
        fun bytes(s: String) = s.encodeToByteArray().size
        return (bytes(request.style) + bytes(request.lyrics) + 1) / 2 + (request.abc?.let(::bytes) ?: 0) + 192
    }

    /** KV memory estimate in MB for one cache set, scaled from yue2.cpp's 2,688 MB at the full context. */
    public fun kvMegabytes(maxSeq: Int): Int = (2688L * maxSeq / YuE2Tokens.CONTEXT).toInt()

    /**
     * KV cache sets yue2.cpp allocates: two under classifier-free guidance (an unconditional prefix
     * per song), which it uses when the guidance is not 1.0. Its default guidance is 1.01 with
     * cot=off and 1.0 otherwise (prompt.h, yue2_default_guidance).
     */
    public fun kvSets(request: SongRequest): Int = if (request.guidance != 1.0) 2 else 1

    /**
     * Whether the model writes its own score first (cot full or melody with no ABC supplied). Only
     * then does the engine load the full LM head; otherwise it loads the music-token rows alone.
     */
    public fun plansScore(request: SongRequest): Boolean = request.cot != Cot.OFF && request.abc == null
}
