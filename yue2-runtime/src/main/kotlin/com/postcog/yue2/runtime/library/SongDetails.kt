package com.postcog.yue2.runtime.library

import com.postcog.yue2.core.protocol.Cot

/** What a saved song was made from, as label and value pairs, to show or copy. The song's text comes last. */
public object SongDetails {
    public fun of(id: String, info: SongLibrary.Info?, base: SongLibrary.Base?, format: String): List<Pair<String, String>> {
        fun time(s: Double) = "%d:%02d".format(s.toInt() / 60, s.toInt() % 60)
        fun date(i: String) = "${i.substring(0, 4)}-${i.substring(4, 6)}-${i.substring(6, 8)} ${i.substring(9, 11)}:${i.substring(11, 13)}"
        val r = base?.request
        val out = mutableListOf<Pair<String, String>>()
        fun add(label: String, value: String?) { if (!value.isNullOrBlank()) out += label to value }
        add("Title", info?.title)
        info?.tags?.let { t ->
            t.filled().forEach { (field, value) -> add(field.label, value) }
            t.custom.forEach { (k, v) -> add(k, v) }
        }
        add("Made", date(id) + (info?.madeInSeconds?.let { " in ${time(it)}" } ?: "") +
            (info?.restedSeconds?.takeIf { it >= 1 }?.let { ", with ${time(it)} of rest for heat" } ?: ""))
        add("New version of", info?.versionOf?.let(::date))
        add("Length", info?.let { time(it.seconds) + if (it.endedItself) ", ended by the model" else ", cut at the length cap" })
        add("Asked length", base?.durationSeconds?.let { "${it.toInt()} s" })
        add("Format", format)
        add("Problems found", info?.faults?.takeIf { it.isNotEmpty() }?.joinToString("; ") { it.describe() }
            ?.plus(if (info.faultsFixed) " (all fixed)" else " (left as they were)"))
        add("Model", info?.backbone?.removeSuffix(".gguf"))
        add("Ran on", info?.device?.let { when (it) { "HTP0" -> "the NPU"; "HTP0+HTP1" -> "the NPU, two sessions"; "CPU" -> "the CPU"; else -> it } })
        add("Flow steps", info?.steps?.takeIf { it > 0 }?.toString())
        if (r != null) {
            add("Seed", r.seed.toString())
            add("Mode", when (r.cot) { Cot.OFF -> "no score"; Cot.MELODY -> "melody"; Cot.FULL -> "full" })
            add("Score", when {
                r.abc == null -> "none"
                info?.scoreGenerated == true -> "written by the model for this song"
                info?.scoreGenerated == false -> "supplied"
                else -> "kept with the song"
            })
            add("Style (prompt)", r.style.trim())
            add("Lyrics", r.lyrics.trim())
            add("Score (ABC)", r.abc?.trim())
        }
        return out
    }

    /** Everything as plain text, one block per item. */
    public fun text(details: List<Pair<String, String>>): String =
        details.joinToString("\n") { (label, value) -> if ('\n' in value || value.length > 60) "\n$label:\n$value\n" else "$label: $value" }.trim()
}
