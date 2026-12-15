package com.postcog.yue2.core.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LyricsCheckTest {
    @Test fun sectionsAndWarnings() {
        val r = LyricsCheck.analyze("intro words\n[Verse]\nNeon fades along the lane\n\n[Chorus]\n[Outro]\nbye now\n")
        assertEquals(listOf("Verse", "Chorus", "Outro"), r.sections.map { it.tag })
        assertEquals(listOf("intro words"), r.untaggedLines)
        assertEquals(2, r.sungLineCount)
        assertEquals(7, r.wordCount)
        assertTrue(r.warnings.any { "Chorus" in it })
        assertTrue(r.warnings.any { "before the first section" in it })
    }

    @Test fun instrumentalSectionsAreNotWarnings() {
        val r = LyricsCheck.analyze("[Intro]\n\n[Verse]\nla la\n[Interlude]\n[Outro]\n")
        assertEquals(listOf("Intro", "Interlude", "Outro"), r.instrumentalSections)
        assertTrue(r.warnings.isEmpty(), r.warnings.toString())
    }

    @Test fun empty() = assertTrue(LyricsCheck.analyze("  ").warnings.any { "empty" in it })
}
