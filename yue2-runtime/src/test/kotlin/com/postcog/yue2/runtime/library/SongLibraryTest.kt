package com.postcog.yue2.runtime.library

import com.postcog.yue2.core.engine.SongFault
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.song.AudioTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SongLibraryTest {
    private val root: File = Files.createTempDirectory("outputs").toFile()
    private val lib = SongLibrary(root)

    @After fun clean() { root.deleteRecursively() }

    private fun song(id: String, ext: String = "mp3", json: String? = null) = root.resolve(id).apply {
        mkdirs()
        resolve("song.$ext").writeText("audio")
        json?.let { resolve("song.json").writeText(it) }
    }

    @Test fun listsNewestFirstAndSkipsFoldersWithoutAudio() {
        song("20261215-010000")
        song("20261216-010000", "flac")
        root.resolve("20261217-010000").mkdirs()
        root.resolve("other").mkdirs()
        assertEquals(listOf("20261216-010000", "20261215-010000"), lib.list().map { it.id })
        assertEquals("flac", lib.list()[0].audio.extension)
    }

    @Test fun infoRoundTrips() {
        song("20261215-010000")
        val info = SongLibrary.Info("a \"title\"", 190.0, "YuE2-3B-Q8_0.gguf", "HTP0", 32, endedItself = true,
            faults = listOf(SongFault("interlude", 59.5), SongFault("outro", 148.8)), faultsFixed = true, versionOf = "20261214-010000")
        lib.record("20261215-010000", info)
        assertEquals(info, lib.list().single().info)
        assertEquals(190.0, lib.list().single().seconds, 0.0)
    }

    @Test fun theAudioFileCarriesTheRecipe() {
        song("20261215-010000", json = """{"style":"s","lyrics":"[Verse]\nl","abc":"X:1","lm_seed":42,"semantic_tokens":"5,6"}""")
        lib.record("20261215-010000", SongLibrary.Info("t", 1.0, "model.gguf", "HTP0", 32, endedItself = true))
        assertTrue(lib.embed("20261215-010000"))
        assertFalse(lib.embed("20261215-010000")) // once is enough
        val recipe = lib.list().single().audio.inputStream().use(AudioTags::read)!!
        assertEquals(lib.base("20261215-010000"), lib.baseFromRecipe(recipe))
        assertTrue(recipe.contains("model.gguf"))
        assertNull(lib.baseFromRecipe("{}"))
    }

    @Test fun olderSongsGetTheirLengthFromTheTokens() {
        song("20261215-010000", json = """{"style":"s","lyrics":"l","semantic_tokens":"${List(50) { 7 }.joinToString(",")}"}""")
        assertEquals(2.0, lib.list().single().seconds, 0.0)
        assertNull(lib.list().single().info)
    }

    @Test fun baseLoadsTheInputsBack() {
        song("20261215-010000", json = """{"style":"s","lyrics":"[Verse]\nl","abc":"X:1","duration":188.0,"lm_seed":42,"seed":42,"semantic_tokens":"5,6"}""")
        val b = lib.base("20261215-010000")!!
        assertEquals(Cot.FULL, b.request.cot)
        assertEquals("X:1", b.request.abc)
        assertEquals("[Verse]\nl", b.request.lyrics)
        assertEquals("5,6", b.tokens)
        assertEquals(42L, b.request.seed)
        assertEquals(188.0, b.durationSeconds!!, 0.0)
        song("20261215-020000", json = """{"style":"s","lyrics":"l","cot":"off"}""")
        assertEquals(Cot.OFF, lib.base("20261215-020000")!!.request.cot)
        song("20261215-030000")
        assertNull(lib.base("20261215-030000"))
    }

    @Test fun deleteRemovesOnlyThatSong() {
        song("20261215-010000"); song("20261215-020000")
        assertTrue(lib.delete("20261215-010000"))
        assertEquals(listOf("20261215-020000"), lib.list().map { it.id })
        assertTrue(runCatching { lib.delete("../x") }.isFailure)
        root.resolve("20261215-040000").mkdirs()
        lib.discardIfEmpty("20261215-040000"); lib.discardIfEmpty("20261215-020000")
        assertFalse(root.resolve("20261215-040000").exists())
        assertTrue(root.resolve("20261215-020000").exists())
    }
}
