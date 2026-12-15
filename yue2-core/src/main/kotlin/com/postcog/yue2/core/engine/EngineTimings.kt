package com.postcog.yue2.core.engine

/**
 * Collects the stage timings yue2.cpp prints (at the pinned commit) into one summary, so each
 * run leaves a comparable record: CPU now, NPU later. Feed every stderr line to [add].
 */
public class EngineTimings {
    public data class NarChunk(val frames: Int, val steps: Int, val ms: Long)

    public var backend: String? = null; private set
    public var cpuThreads: Int? = null; private set
    public val loadMs: MutableMap<String, Long> = linkedMapOf()
    public val prefillTokens: MutableMap<String, Int> = linkedMapOf()
    public val prefillMs: MutableMap<String, Long> = linkedMapOf()
    /** Phase name ("Score", "Semantic") to (tokens, total ms including prefill). */
    public val arTotals: MutableMap<String, Pair<Int, Long>> = linkedMapOf()
    public val narChunks: MutableList<NarChunk> = ArrayList()
    public var vaeMs: Long? = null; private set
    public var audioSeconds: Double? = null; private set
    public var totalSeconds: Double? = null; private set

    public fun add(line: String) {
        BACKEND.find(line)?.let { m -> backend = m.groupValues[1]; cpuThreads = m.groupValues[2].toInt(); return }
        STORE_LOAD.find(line)?.let { m -> loadMs.merge(m.groupValues[1], m.groupValues[2].toLong(), Long::plus); return }
        PREFILL.find(line)?.let { m ->
            prefillTokens.merge(m.groupValues[1], m.groupValues[2].toInt(), Int::plus)
            prefillMs.merge(m.groupValues[1], m.groupValues[3].toLong(), Long::plus); return
        }
        AR_TOTAL.find(line)?.let { m ->
            arTotals[m.groupValues[1]] = m.groupValues[2].toInt() to (m.groupValues[3].toDouble() * 1000).toLong(); return
        }
        NAR.find(line)?.let { m ->
            narChunks += NarChunk(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toLong()); return
        }
        VAE.find(line)?.let { m -> vaeMs = (vaeMs ?: 0) + m.groupValues[1].toLong(); return }
        DONE.find(line)?.let { m -> audioSeconds = m.groupValues[1].toDouble(); totalSeconds = m.groupValues[2].toDouble() }
    }

    /** Language-model ms per generated token, excluding the prompt prefill. */
    public fun decodeMsPerToken(phase: String): Double? {
        val (tokens, ms) = arTotals[phase] ?: return null
        if (tokens <= 0) return null
        return (ms - (prefillMs[phase] ?: 0)).toDouble() / tokens
    }

    public fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "backend" to backend,
        "cpu_threads" to cpuThreads,
        "load_ms" to loadMs.toMap(),
        "prefill_tokens" to prefillTokens.toMap(),
        "prefill_ms" to prefillMs.toMap(),
        "prefill_tokens_per_s" to prefillTokens.mapValues { (k, t) -> prefillMs[k]?.takeIf { it > 0 }?.let { round1(t * 1000.0 / it) } },
        "ar_tokens" to arTotals.mapValues { it.value.first },
        "ar_decode_ms_per_token" to arTotals.keys.associateWith { decodeMsPerToken(it)?.let(::round1) },
        "nar_chunks" to narChunks.map { mapOf("frames" to it.frames, "steps" to it.steps, "ms" to it.ms, "ms_per_step" to it.ms / it.steps.coerceAtLeast(1)) },
        "nar_ms" to narChunks.sumOf { it.ms },
        "vae_ms" to vaeMs,
        "audio_s" to audioSeconds,
        "total_s" to totalSeconds,
    )

    /** A few lines for people. */
    public fun summary(): String = buildList {
        fun s(ms: Long) = if (ms >= 60_000) "%d min %02d s".format(ms / 60_000, ms % 60_000 / 1000) else "%.1f s".format(ms / 1000.0)
        add("Backend ${backend ?: "?"}, ${cpuThreads ?: "?"} CPU threads")
        for ((phase, t) in prefillTokens) {
            val ms = prefillMs[phase] ?: 0
            add("$phase prompt: $t tokens read in ${s(ms)}" + if (ms > 0) " (%.1f tokens/s)".format(t * 1000.0 / ms) else "")
        }
        for ((phase, v) in arTotals) {
            add("$phase: ${v.first} tokens, ${decodeMsPerToken(phase)?.let { "%.0f ms each".format(it) } ?: "?"}")
        }
        narChunks.forEachIndexed { i, c ->
            add("Flow part ${i + 1}: ${c.frames} frames x ${c.steps} steps in ${s(c.ms)} (${s(c.ms / c.steps.coerceAtLeast(1))} per step)")
        }
        vaeMs?.let { add("Audio decode: ${s(it)}") }
        if (totalSeconds != null) add("Total: ${s((totalSeconds!! * 1000).toLong())} for %.1f s of audio".format(audioSeconds ?: 0.0))
    }.joinToString("\n")

    private companion object {
        fun round1(v: Double) = Math.round(v * 10) / 10.0
        val BACKEND = Regex("""^\[Load] LM backend: (\S+) \(CPU threads: (\d+)\)""")
        val STORE_LOAD = Regex("""^\[Store] Load (\S+): (\d+) ms""")
        val PREFILL = Regex("""^\[AR] (\S+) song \d+: (\d+) tokens prefilled, (\d+) ms""")
        val AR_TOTAL = Regex("""^\[AR] (\S+): (\d+) tokens over \d+ songs, \d+ steps, ([\d.]+) s""")
        val NAR = Regex("""^\[NAR] Solved: T_lat=(\d+), \d+ variations?, (\d+) steps, (\d+) ms""")
        val VAE = Regex("""^\[VAE] (?:Decoded|Tiled decode done):.*?, (\d+) ms""")
        val DONE = Regex("""^\[Pipeline] Done: \d+ tracks?, ([\d.]+) s of audio in ([\d.]+) s""")
    }
}
