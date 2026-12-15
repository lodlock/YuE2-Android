/*
 * Kotlin port of `src/yue2/protocol.py` from the YuE2 repository
 * (https://github.com/multimodal-art-projection/YuE), Copyright (c) 2026 the YuE2 authors,
 * licensed under the Apache License, Version 2.0. See NOTICE and third_party/YuE2-LICENSE.
 *
 * Changes from the original: translated to Kotlin; the tokenizer is an interface so the request
 * logic can be tested without model files. Token ids, instruction texts, defaults and validation
 * rules are kept identical: the model was trained on exactly these prompts.
 */
package io.github.lodlock.yue2.core.protocol

/** Token ids and limits of the YuE2 checkpoint ("yue2-native-v1"). */
public object YuE2Tokens {
    public const val EOD: Int = 151643
    public const val ABC_START: Int = 151847
    public const val ABC_END: Int = 151848
    public const val MUSIC_START: Int = 151851
    public const val MUSIC_END: Int = 151852
    public const val CODEC_OFFSET: Int = 151853
    public const val CODEC_SIZE: Int = 32768
    public const val LATENT_START: Int = 184621
    public const val LATENT_END: Int = 184622
    public const val LATENT_PAD: Int = 184623
    public const val VOCAB_SIZE: Int = 184704
    public const val CONTEXT: Int = 24576
    public const val PROTOCOL_VERSION: String = "yue2-native-v1"
}

/**
 * The model's planning ("chain of thought") mode.
 *
 * - [FULL]: plan, or follow a supplied, chord-annotated ABC (melody + harmony), then sing it.
 * - [MELODY]: plan, or follow a supplied, chord-free ABC (melody only), then sing it.
 * - [OFF]: no score; codec tokens straight from style and lyrics. A supplied ABC is an error.
 */
public enum class Cot(public val wire: String, public val instruction: String) {
    OFF("off", "Generate music with codec tokens from the given conditions."),
    MELODY(
        "melody",
        "Generate a melody-only ABC transcription without chord symbols, then generate music with codec tokens from the given conditions.",
    ),
    FULL(
        "full",
        "Generate a chord-annotated ABC transcription, then generate music with codec tokens from the given conditions.",
    ),
    ;

    public companion object {
        public fun fromWire(value: String): Cot =
            entries.firstOrNull { it.wire == value } ?: throw IllegalArgumentException("cot must be off, melody or full")
    }
}

public data class Sampling(
    val temperature: Double = 1.0,
    val topP: Double = 0.95,
    val topK: Int = 100,
    val repetitionPenalty: Double = 1.2,
    val penaltyWindow: Int = 50,
    val minTokens: Int = 200,
    val maxTokens: Int = 9000,
) {
    init {
        require(temperature.isFinite() && topP.isFinite() && repetitionPenalty.isFinite()) { "Sampling numbers must be finite" }
        require(temperature in 0.0..5.0 && topP > 0 && topP <= 1 && topK >= 1) { "Invalid sampling temperature/top_p/top_k" }
        require(repetitionPenalty > 0 && penaltyWindow in 1..100) { "Invalid repetition penalty/window" }
        require(minTokens in 0..maxTokens && maxTokens >= 1) { "Require 0 <= min_tokens <= max_tokens" }
    }
}

public data class GenerationConfig(
    /** Sampling of the ABC score (when the model plans it). */
    val abc: Sampling = Sampling(0.7, 0.9, 30, 1.005, 100, 32, 4096),
    /** Sampling of the semantic (codec) tokens. */
    val semantic: Sampling = Sampling(),
    val odeSteps: Int = 32,
    val odeMethod: String = "midpoint",
    val context: Int = YuE2Tokens.CONTEXT,
    val version: String = YuE2Tokens.PROTOCOL_VERSION,
) {
    init {
        require(version == YuE2Tokens.PROTOCOL_VERSION) { "Unsupported generation protocol version: '$version'" }
        require(context == YuE2Tokens.CONTEXT && odeMethod == "midpoint" && odeSteps >= 1) {
            "Require context=24576 and midpoint with positive integer steps"
        }
    }
}

/** Text -> ordinary token ids (no special tokens), as YuE2's frozen tiktoken BPE does. */
public fun interface TextTokenizer {
    public fun encode(text: String): IntArray
}

public data class SongRequest(
    /** Genre, instruments, voice, language and tempo ("tags"). */
    val style: String,
    /** Section-tagged lyrics, used verbatim. */
    val lyrics: String,
    val cot: Cot = Cot.FULL,
    val seed: Long = 831001,
    /** Your own native ABC score for the model to follow; null lets the model plan one. */
    val abc: String? = null,
    val cfgScale: Double? = null,
    val id: String = "song",
) {
    init {
        require(seed >= 0) { "seed must be an integer in [0, 2**63)" }
        require(ID.matches(id)) { "id must be a filename-safe identifier" }
        require(abc == null || (cot != Cot.OFF && abc.isNotBlank())) { "External ABC requires nonempty text and cot=melody/full" }
        require(cfgScale == null || (cfgScale.isFinite() && cfgScale in 0.0..20.0)) { "cfg_scale must be finite and in [0,20]" }
    }

    /** Classifier-free guidance scale actually used. */
    public val guidance: Double get() = cfgScale ?: if (cot == Cot.OFF) 1.01 else 1.0

    /** The conditioning text the model reads, before the score. */
    public fun text(): String = "${cot.instruction}\n[Tags]\n$style\n[Lyrics]\n$lyrics\n"

    public companion object {
        private val ID = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,179}")
    }
}

public object YuE2Prompt {
    private fun checkAbcIds(ids: IntArray) {
        require(ids.all { it in 0 until YuE2Tokens.EOD }) { "ABC IDs must remain inside the ordinary text vocabulary" }
    }

    /**
     * The token prefix the model continues from. With a supplied ABC the score is closed and the
     * music starts at once: the model follows your melody instead of planning its own.
     */
    public fun tokenPrefix(request: SongRequest, tokenizer: TextTokenizer, abcIds: IntArray? = null): IntArray {
        val base = intArrayOf(YuE2Tokens.EOD) + tokenizer.encode(request.text())
        if (request.cot == Cot.OFF) return base + intArrayOf(YuE2Tokens.ABC_START, YuE2Tokens.ABC_END, YuE2Tokens.MUSIC_START)
        val ids = abcIds ?: request.abc?.let { tokenizer.encode(it) } ?: return base + intArrayOf(YuE2Tokens.ABC_START)
        checkAbcIds(ids)
        return base + intArrayOf(YuE2Tokens.ABC_START) + ids + intArrayOf(YuE2Tokens.ABC_END, YuE2Tokens.MUSIC_START)
    }

    /** The unconditional branch for classifier-free guidance; keeps the exact ABC ids. */
    public fun negativePrefix(request: SongRequest, tokenizer: TextTokenizer, abcIds: IntArray? = null): IntArray {
        val base = intArrayOf(YuE2Tokens.EOD) + tokenizer.encode(request.cot.instruction)
        if (request.cot == Cot.OFF) return base + intArrayOf(YuE2Tokens.MUSIC_START)
        requireNotNull(abcIds) { "Symbolic CFG must retain the exact positive-branch ABC IDs" }
        checkAbcIds(abcIds)
        return base + intArrayOf(YuE2Tokens.ABC_START) + abcIds + intArrayOf(YuE2Tokens.ABC_END, YuE2Tokens.MUSIC_START)
    }

    /** Splits a song's codec frames into chunks that fit the context after the prefix. */
    public fun chunkRanges(frames: Int, prefixTokens: Int, context: Int = YuE2Tokens.CONTEXT): List<IntRange> {
        val size = minOf((context - prefixTokens - 3) / 2, YuE2Tokens.CONTEXT)
        require(frames >= 1 && size >= 1) { "Empty codec or prefix leaves no acoustic context" }
        return (0 until frames step size).map { a -> a until minOf(a + size, frames) }
    }
}
