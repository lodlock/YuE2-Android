package com.postcog.yue2.runtime.library

import com.postcog.yue2.core.engine.ComputeDevice
import com.postcog.yue2.core.engine.EngineOptions
import com.postcog.yue2.core.engine.FaultMode
import com.postcog.yue2.core.engine.HeatMode
import com.postcog.yue2.core.engine.NpuPowerMode
import com.postcog.yue2.core.engine.NpuSessions
import com.postcog.yue2.core.engine.SongFault
import com.postcog.yue2.core.engine.SongFix
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import com.postcog.yue2.core.song.AudioTags
import com.postcog.yue2.core.song.SongTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        lib.closeJob("20261215-040000"); lib.closeJob("20261215-020000")
        assertFalse(root.resolve("20261215-040000").exists())
        assertTrue(root.resolve("20261215-020000").exists())
    }

    @Test fun renamingWritesTheRecordAndTheFile() {
        song("20261215-010000", json = """{"style":"folk","lyrics":"[Verse]\nl","abc":"X:1","lm_seed":42,"semantic_tokens":"5,6"}""")
        lib.record("20261215-010000", SongLibrary.Info("t", 1.0, "model.gguf", "HTP0", 32, endedItself = true))
        val tags = SongTags("River", artist = "Me", track = "2", custom = mapOf("Mood" to "calm"))
        lib.retag("20261215-010000", tags)
        val song = lib.list().single()
        assertEquals("River", song.info!!.title)
        assertEquals(tags, song.info!!.songTags())
        val all = song.audio.inputStream().use(AudioTags::readAll)!!
        assertEquals("River", all["TITLE"]); assertEquals("Me", all["ARTIST"]); assertEquals("calm", all["Mood"])
        assertTrue(all[AudioTags.KEY]!!.contains("\"Mood\""))
        assertTrue(runCatching { lib.retag("20261215-010000", tags.copy(title = " ")) }.isFailure)
        assertTrue(runCatching { lib.retag("20261215-010000", tags.copy(custom = mapOf("TITLE" to "x"))) }.isFailure)
    }

    private fun checkpoint(id: String, name: String, first: Long, dataBytes: Int) {
        val b = ByteBuffer.allocate(36 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x314b4359).putLong(7).putLong(1).putLong(dataBytes.toLong()).putLong(first)
        root.resolve(id).resolve("song.$name.ckpt").writeBytes(b.array())
    }

    @Test fun anInterruptedJobIsKeptUntilItIsClosed() {
        val id = "20261215-010000"
        val job = SongLibrary.Job(
            SongRequest("s", "[Verse]\nl \"q\"", Cot.MELODY, 42, "X:1", 1.5),
            EngineOptions(90.0, 16, "flac16", 4, ComputeDevice.NPU, NpuPowerMode.SUSTAINED, NpuSessions.TWO, false, FaultMode.AUTO, HeatMode.COOL),
            "yue2-3b-q8_0", SongFix("5,6", true, 9), "20261214-010000")
        lib.openJob(id, job)
        assertEquals(SongLibrary.UnfinishedSong(id, job, 0.0, false, 0), lib.unfinished().single()) // nothing made yet
        assertFalse(lib.hasCheckpoint(id))
        checkpoint(id, "music", 0, 4 * 250)
        assertTrue(lib.hasCheckpoint(id))
        assertEquals(SongLibrary.UnfinishedSong(id, job, 10.0, false, 0), lib.unfinished().single())
        checkpoint(id, "music", 1, 4 * 500)
        checkpoint(id, "sound", 12, 64)
        assertEquals(SongLibrary.UnfinishedSong(id, job, 20.0, true, 12), lib.unfinished().single())
        song(id) // the process ended while the audio was written
        assertTrue(lib.list().isEmpty())
        lib.closeJob(id)
        assertTrue(lib.unfinished().isEmpty())
        assertEquals(listOf("song.mp3"), root.resolve(id).list()!!.toList())
        assertEquals(id, lib.list().single().id)
    }

    @Test fun queuedSongsWaitInOrderAndAreNotUnfinished() {
        val job = SongLibrary.Job(SongRequest("s", "l"), EngineOptions(30.0), "b", null, null)
        val a = lib.newId(0); val b = lib.newId(0)
        assertTrue(a < b)
        lib.openJob(b, job, queued = true); lib.openJob(a, job, queued = true)
        assertEquals(listOf(a, b), lib.queued().map { it.first })
        assertTrue(lib.unfinished().isEmpty())
        lib.openJob(a, job) // it starts
        assertEquals(listOf(b), lib.queued().map { it.first })
        assertEquals(listOf(a), lib.unfinished().map { it.id })
        lib.closeJob(b)
        assertTrue(lib.queued().isEmpty())
        assertFalse(root.resolve(b).exists())
    }

    @Test fun aJobWithoutInputsOfItsOwnRoundTrips() {
        val job = SongLibrary.Job(SongRequest("s", "l"), EngineOptions(30.0), "b", null, null)
        lib.openJob("20261215-010000", job)
        checkpoint("20261215-010000", "score", 0, 4)
        assertEquals(job, lib.unfinished().single().job)
        lib.closeJob("20261215-010000")
        assertFalse(root.resolve("20261215-010000").exists())
    }
}
