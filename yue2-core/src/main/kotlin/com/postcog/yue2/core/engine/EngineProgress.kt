package com.postcog.yue2.core.engine

/** The pipeline's stages, in order. */
public enum class EngineStage(public val label: String) {
    START("Starting"),
    LOAD_LM("Loading language model"),
    PLAN("Writing the score (ABC)"),
    SEMANTIC("Writing the music tokens"),
    LOAD_NAR("Loading acoustic model"),
    NAR("Shaping the sound (flow matching)"),
    LOAD_VAE("Loading audio decoder"),
    VAE("Decoding audio"),
    LOAD_TRANSCRIBER("Loading the transcriber"),
    LISTEN("Listening to the recording"),
    TRANSCRIBE("Writing down the score"),
    DONE("Done"),
    FAILED("Failed"),
}

public data class EngineProgress(
    val stage: EngineStage,
    /** Steps done and total within the stage, when the line says so. */
    val done: Int? = null,
    val total: Int? = null,
    /** True for lines that report an error (FATAL) or a cancellation. */
    val problem: Boolean = false,
) {
    val fraction: Double? get() = if (done != null && total != null && total > 0) done.toDouble() / total else null
}

/**
 * Reads yue2.cpp's stderr report lines (format of the pinned commit 1c5453a) and turns them into
 * stages and step counts. Unknown lines return null; they are still logged as they are.
 */
public object EngineProgressParser {
    private val AR_STEP = Regex("^\\[AR] (\\S+) (\\d+)/(\\d+)\\s*$")
    private val AR_PREFILL = Regex("^\\[AR] (\\S+) prefill:")
    private val NAR_STEP = Regex("^\\[NAR] Step (\\d+)/(\\d+)")
    private val VAE_TILE = Regex("^\\[VAE] .*?tile (\\d+)/(\\d+)")
    private val STORE_LOAD = Regex("^\\[Store] Load (LM|NAR|VAE)\\b")

    private fun phaseStage(name: String): EngineStage =
        if (name.equals("Score", ignoreCase = true)) EngineStage.PLAN else EngineStage.SEMANTIC

    public fun parse(line: String): EngineProgress? {
        val l = line.trim()
        if ("FATAL" in l) return EngineProgress(EngineStage.FAILED, problem = true)
        if ("Cancelled" in l) return EngineProgress(EngineStage.FAILED, problem = true)
        AR_STEP.find(l)?.let { return EngineProgress(phaseStage(it.groupValues[1]), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
        AR_PREFILL.find(l)?.let { return EngineProgress(phaseStage(it.groupValues[1])) }
        NAR_STEP.find(l)?.let { return EngineProgress(EngineStage.NAR, it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
        VAE_TILE.find(l)?.let { return EngineProgress(EngineStage.VAE, it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
        when {
            // The decoding total is the decoder's limit, not the song's length, so no fraction
            l.startsWith("[SheetSage] Decoding") || l.startsWith("[SheetSage] Encoded") -> return EngineProgress(EngineStage.TRANSCRIBE)
            l.startsWith("[SheetSage] Window") -> return EngineProgress(EngineStage.LISTEN)
            l.startsWith("[Engine] transcriber") -> return EngineProgress(EngineStage.LOAD_TRANSCRIBER)
            l.startsWith("[Load] LM backend") -> return EngineProgress(EngineStage.LOAD_LM)
            l.startsWith("[Load] NAR backend") -> return EngineProgress(EngineStage.LOAD_NAR)
            l.startsWith("[Load] VAE backend") -> return EngineProgress(EngineStage.LOAD_VAE)
            l.startsWith("[NAR] Song") || l.startsWith("[NAR] Graph") -> return EngineProgress(EngineStage.NAR)
            l.startsWith("[VAE] Graph") -> return EngineProgress(EngineStage.VAE)
            l.startsWith("[Pipeline] Done") -> return EngineProgress(EngineStage.DONE)
            l.startsWith("[Engine]") -> return EngineProgress(EngineStage.START)
        }
        STORE_LOAD.find(l)?.let {
            return EngineProgress(
                when (it.groupValues[1]) {
                    "LM" -> EngineStage.LOAD_LM
                    "NAR" -> EngineStage.LOAD_NAR
                    else -> EngineStage.LOAD_VAE
                },
            )
        }
        return null
    }
}

/**
 * Removes user content from an engine stderr line before it is logged. Of yue2.cpp's messages
 * (at the pinned commit) only the tokenizer's unknown-token warning quotes song text; it is
 * reduced to the length of the quoted piece.
 */
public object EngineLineRedactor {
    private val UNKNOWN_TOKEN = Regex("""^(\[BPE] WARNING: unknown token )'(.*)'\s*$""")

    public fun redact(line: String): String {
        val m = UNKNOWN_TOKEN.matchEntire(line) ?: return line
        return "${m.groupValues[1]}<redacted ${m.groupValues[2].toByteArray().size} bytes>"
    }
}
