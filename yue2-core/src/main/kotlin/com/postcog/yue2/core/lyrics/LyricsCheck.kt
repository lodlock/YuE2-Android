package com.postcog.yue2.core.lyrics

/** One `[Section]` of the lyrics and its sung lines. */
public data class LyricsSection(val tag: String, val lines: List<String>)

public data class LyricsReport(
    val sections: List<LyricsSection>,
    /** Sections without words whose tag names an instrumental part (Intro, Interlude, Outro, ...). */
    val instrumentalSections: List<String>,
    /** Non-empty lines before the first section tag. */
    val untaggedLines: List<String>,
    val warnings: List<String>,
) {
    val sungLineCount: Int get() = sections.sumOf { it.lines.size }
    val wordCount: Int get() = sections.sumOf { s -> s.lines.sumOf { WORD.findAll(it).count() } }

    private companion object {
        val WORD = Regex("[\\p{L}\\p{N}']+")
    }
}

/**
 * Light structural checks of YuE2 lyrics: `[Verse]`/`[Chorus]`-style tags on their own lines,
 * followed by the words. Nothing here rewrites the lyrics: the model reads them verbatim.
 * These are warnings, not errors, because YuE2 accepts any text.
 */
public object LyricsCheck {
    private val TAG = Regex("^\\s*\\[([^\\]\\n]+)]\\s*$")

    /** Tags that normally carry no words; an empty one is expected, not a mistake. */
    private val INSTRUMENTAL = Regex(
        "(?i)^(intro|interlude|outro|instrumental|inst|break|solo|bridge instrumental|ending|fade ?out|end)( ?\\d+)?$",
    )

    public fun isInstrumentalTag(tag: String): Boolean = INSTRUMENTAL.matches(tag.trim())

    public fun analyze(lyrics: String): LyricsReport {
        val sections = ArrayList<LyricsSection>()
        val untagged = ArrayList<String>()
        var tag: String? = null
        var lines = ArrayList<String>()
        for (raw in lyrics.lines()) {
            val m = TAG.matchEntire(raw)
            if (m != null) {
                tag?.let { sections.add(LyricsSection(it, lines)) }
                tag = m.groupValues[1].trim()
                lines = ArrayList()
            } else if (raw.isNotBlank()) {
                if (tag == null) untagged.add(raw.trim()) else lines.add(raw.trim())
            }
        }
        tag?.let { sections.add(LyricsSection(it, lines)) }

        val warnings = ArrayList<String>()
        if (lyrics.isBlank()) warnings.add("Lyrics are empty; for a song without words use an instrumental workflow")
        if (sections.isEmpty() && lyrics.isNotBlank()) warnings.add("No section tags such as [Verse] or [Chorus] were found")
        if (untagged.isNotEmpty()) warnings.add("${untagged.size} line(s) come before the first section tag")
        for (s in sections) {
            if (s.lines.isEmpty() && !isInstrumentalTag(s.tag)) warnings.add("Section [${s.tag}] has no lines")
        }
        if ('\r' in lyrics) warnings.add("Lyrics contain Windows line endings (\\r); they are passed to the model as-is")
        val instrumental = sections.filter { it.lines.isEmpty() && isInstrumentalTag(it.tag) }.map { it.tag }
        return LyricsReport(sections, instrumental, untagged, warnings)
    }
}
