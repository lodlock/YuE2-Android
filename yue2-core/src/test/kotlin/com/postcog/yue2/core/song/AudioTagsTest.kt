package com.postcog.yue2.core.song

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioTagsTest {
    private val recipe = """{"request":{"lyrics":"[Verse]\nÜber ♪","semantic_tokens":"${List(5000) { it }.joinToString(",")}"}}"""
    private val audio = ByteArray(3001) { (it * 7).toByte() }

    private fun tagged(ext: String, bytes: ByteArray): ByteArray {
        val f = File.createTempFile("tags", ".$ext")
        try {
            f.writeBytes(bytes)
            AudioTags.write(f, "Title é", "[Verse]\nÜber ♪", recipe)
            assertEquals(recipe, f.inputStream().use(AudioTags::read))
            return f.readBytes()
        } finally { f.delete() }
    }

    private fun tail(b: ByteArray, n: Int) = b.copyOfRange(b.size - n, b.size)

    @Test fun mp3KeepsItsAudioAndReplacesAnOlderTag() {
        val frames = byteArrayOf(-1, -5, -112, 100) + audio
        val once = tagged("mp3", frames)
        assertContentEquals(frames, tail(once, frames.size))
        assertContentEquals(once, tagged("mp3", once))
    }

    @Test fun wavKeepsItsChunksAndSize() {
        fun le(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        val data = audio.copyOf(3000)
        val body = "WAVE".toByteArray() + "fmt ".toByteArray() + le(16) + ByteArray(16) + "data".toByteArray() + le(data.size) + data
        val wav = "RIFF".toByteArray() + le(body.size) + body
        val out = tagged("wav", wav)
        assertEquals(out.size - 8, ByteBuffer.wrap(out, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertContentEquals(body, out.copyOfRange(8, 8 + body.size))
    }

    @Test fun flacKeepsItsStreamInfoFirst() {
        val info = byteArrayOf(0x80.toByte(), 0, 0, 34) + ByteArray(34) { 9 } // the only block, so the last one
        val out = tagged("flac", "fLaC".toByteArray() + info + audio)
        assertEquals(0, out[4].toInt())
        assertEquals(0x84.toByte(), out[4 + 38])
        assertContentEquals(audio, tail(out, audio.size))
    }

    @Test fun otherFilesHaveNoRecipe() {
        for (b in listOf(ByteArray(0), audio, "fLaC".toByteArray(), "RIFF....WAVE".toByteArray(), "ID3".toByteArray() + ByteArray(40))) {
            assertNull(AudioTags.read(ByteArrayInputStream(b)))
        }
        assertTrue(recipe.length > 20_000)
    }
}
