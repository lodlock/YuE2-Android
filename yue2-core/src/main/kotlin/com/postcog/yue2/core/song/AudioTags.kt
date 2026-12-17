package com.postcog.yue2.core.song

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Writes a title, the lyrics and the song's recipe (a JSON text) into a finished mp3, flac or wav file, and reads
 * the recipe back. mp3: an ID3v2.4 tag (TIT2, USLT, and the recipe as TXXX "YUE2_RECIPE"); wav: the same tag in an
 * `id3 ` chunk at the end; flac: a Vorbis comment block. The audio itself is copied unchanged.
 */
public object AudioTags {
    public const val KEY: String = "YUE2_RECIPE"
    private const val MAX_TAG = 4 shl 20

    public fun write(file: File, title: String, lyrics: String, recipe: String) {
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            file.inputStream().buffered().use { input ->
                temp.outputStream().buffered().use { out ->
                    when (file.extension.lowercase()) {
                        "mp3" -> mp3(input, out, id3(title, lyrics, recipe))
                        "flac" -> flac(input, out, vorbis(title, lyrics, recipe))
                        "wav" -> wav(input, out, id3(title, lyrics, recipe), file.length())
                        else -> throw IllegalArgumentException("no tags for .${file.extension}")
                    }
                }
            }
            check(temp.renameTo(file)) { "could not replace ${file.name}" }
        } finally {
            temp.delete()
        }
    }

    /** The recipe in a song file made by this app, or null. Reads no audio except in a wav, where the tag comes last. */
    public fun read(input: InputStream): String? = try {
        val d = DataInputStream(input.buffered())
        when (val magic = text(d, 4)) {
            "fLaC" -> readFlac(d)
            "RIFF" -> readWav(d)
            else -> if (magic.startsWith("ID3")) { d.readByte(); d.readByte(); readId3(bytes(d, synchsafe(d.readInt()))) } else null
        }
    } catch (_: EOFException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    // ---- ID3 ----

    private fun id3(title: String, lyrics: String, recipe: String): ByteArray {
        val utf8 = byteArrayOf(3)
        val end = byteArrayOf(0)
        val body = ByteArrayOutputStream()
        fun frame(id: String, vararg parts: ByteArray) {
            body.write(id.toByteArray())
            body.write(be(unsynchsafe(parts.sumOf { it.size })))
            body.write(byteArrayOf(0, 0))
            parts.forEach(body::write)
        }
        frame("TIT2", utf8, title.toByteArray())
        if (lyrics.isNotBlank()) frame("USLT", utf8, "und".toByteArray(), end, lyrics.toByteArray())
        frame("TXXX", utf8, KEY.toByteArray(), end, recipe.toByteArray())
        return "ID3".toByteArray() + byteArrayOf(4, 0, 0) + be(unsynchsafe(body.size())) + body.toByteArray()
    }

    private fun readId3(body: ByteArray): String? {
        var at = 0
        while (at + 10 <= body.size && body[at] != 0.toByte()) {
            val size = synchsafe(int(body, at + 4))
            val start = "\u0003$KEY\u0000".toByteArray()
            if (String(body, at, 4, Charsets.ISO_8859_1) == "TXXX" && size > start.size &&
                body.copyOfRange(at + 10, at + 10 + start.size).contentEquals(start)
            ) return String(body, at + 10 + start.size, size - start.size, Charsets.UTF_8)
            at += 10 + size
        }
        return null
    }

    private fun mp3(input: InputStream, out: OutputStream, tag: ByteArray) {
        out.write(tag)
        input.mark(16)
        val head = DataInputStream(input)
        if (text(head, 3) == "ID3") { // replace an older tag
            head.readByte(); head.readByte(); head.readByte()
            skip(head, synchsafe(head.readInt()).toLong())
        } else {
            input.reset()
        }
        input.copyTo(out)
    }

    // ---- wav ----

    private fun wav(input: InputStream, out: OutputStream, tag: ByteArray, length: Long) {
        val d = DataInputStream(input)
        require(text(d, 4) == "RIFF" && length + tag.size < 0xFFFF_FFFFL) { "not a plain wav file" }
        d.readInt()
        require(text(d, 4) == "WAVE") { "not a wav file" }
        out.write("RIFF".toByteArray())
        // The sizes are known before copying: every chunk but an older tag is kept, the new one is added
        val kept = length - 12 - (length - 12) % 2
        out.write(le((4 + kept + 8 + tag.size + tag.size % 2).toInt()))
        out.write("WAVE".toByteArray())
        var left = length - 12
        while (left >= 8) {
            val id = text(d, 4)
            val size = Integer.reverseBytes(d.readInt()).toLong() and 0xFFFF_FFFFL
            require(id != "id3 ") { "already tagged" }
            val padded = minOf(size + size % 2, left - 8)
            out.write(id.toByteArray(Charsets.ISO_8859_1))
            out.write(le(size.toInt()))
            copy(d, out, padded)
            left -= 8 + padded
        }
        out.write("id3 ".toByteArray())
        out.write(le(tag.size))
        out.write(tag)
        if (tag.size % 2 == 1) out.write(0)
    }

    private fun readWav(d: DataInputStream): String? {
        d.readInt(); d.readInt()
        while (true) {
            val id = text(d, 4)
            val size = Integer.reverseBytes(d.readInt()).toLong() and 0xFFFF_FFFFL
            if (id == "id3 ") return bytes(d, size.toInt()).let { readId3(it.copyOfRange(10, it.size)) }
            skip(d, size + size % 2)
        }
    }

    // ---- flac ----

    private fun vorbis(title: String, lyrics: String, recipe: String): ByteArray {
        val lines = listOfNotNull("TITLE=$title", lyrics.takeIf { it.isNotBlank() }?.let { "LYRICS=$it" }, "$KEY=$recipe").map { it.toByteArray() }
        val vendor = "YuE2-Android".toByteArray()
        return ByteArrayOutputStream().apply {
            write(le(vendor.size)); write(vendor); write(le(lines.size))
            lines.forEach { write(le(it.size)); write(it) }
        }.toByteArray()
    }

    private fun flac(input: InputStream, out: OutputStream, comment: ByteArray) {
        val d = DataInputStream(input)
        require(text(d, 4) == "fLaC") { "not a flac file" }
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        do {
            val head = d.readInt()
            blocks += (head ushr 24 and 0x7F) to bytes(d, head and 0xFFFFFF)
        } while (head >= 0)
        blocks.removeAll { it.first == 4 }
        blocks.add(1, 4 to comment) // the stream info stays first
        out.write("fLaC".toByteArray())
        blocks.forEachIndexed { i, (type, data) ->
            out.write(be((if (i == blocks.lastIndex) 1 shl 31 else 0) or (type shl 24) or data.size))
            out.write(data)
        }
        input.copyTo(out)
    }

    private fun readFlac(d: DataInputStream): String? {
        while (true) {
            val head = d.readInt()
            val data = bytes(d, head and 0xFFFFFF)
            if (head ushr 24 and 0x7F == 4) {
                fun le(at: Int) = Integer.reverseBytes(int(data, at))
                var at = 4 + le(0)
                repeat(le(at).also { at += 4 }) {
                    val line = String(data, at + 4, le(at), Charsets.UTF_8)
                    if (line.startsWith("$KEY=")) return line.substring(KEY.length + 1)
                    at += 4 + le(at)
                }
                return null
            }
            if (head < 0) return null
        }
    }

    // ---- bytes ----

    private fun be(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun le(v: Int) = be(Integer.reverseBytes(v))
    private fun int(b: ByteArray, at: Int) =
        (b[at].toInt() and 255 shl 24) or (b[at + 1].toInt() and 255 shl 16) or (b[at + 2].toInt() and 255 shl 8) or (b[at + 3].toInt() and 255)

    /** ID3 sizes use seven bits of each byte. */
    private fun unsynchsafe(v: Int): Int {
        require(v < 1 shl 28) { "tag too large" }
        return (v and 0x7F) or (v shl 1 and 0x7F00) or (v shl 2 and 0x7F0000) or (v shl 3 and 0x7F000000)
    }
    private fun synchsafe(v: Int) = (v and 0x7F) or (v ushr 1 and 0x3F80) or (v ushr 2 and 0x1FC000) or (v ushr 3 and 0xFE00000)

    private fun text(d: DataInputStream, n: Int) = String(bytes(d, n), Charsets.ISO_8859_1)
    private fun bytes(d: DataInputStream, n: Int): ByteArray {
        require(n in 0..MAX_TAG * 5) { "block too large" }
        return ByteArray(n).also(d::readFully)
    }
    private fun skip(d: DataInputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = d.skip(left)
            if (s > 0) left -= s else { d.readByte(); left-- }
        }
    }
    private fun copy(d: InputStream, out: OutputStream, n: Long) {
        val buffer = ByteArray(1 shl 16)
        var left = n
        while (left > 0) {
            val got = d.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (got < 0) throw EOFException()
            out.write(buffer, 0, got)
            left -= got
        }
    }
}
