package com.postcog.yue2.core.song

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** The tags a user can set on a song. [custom] holds their own fields, name to value (see [SongTags.validKey]). */
public data class SongTags(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val track: String = "",
    val disc: String = "",
    val year: String = "",
    val genre: String = "",
    val composer: String = "",
    val comment: String = "",
    val custom: Map<String, String> = emptyMap(),
) {
    /** One standard field: what the app calls it, its ID3v2.4 frame and its Vorbis comment name. */
    public class Field(public val label: String, public val id3: String, public val vorbis: String, public val get: (SongTags) -> String)

    /** The standard fields that are filled in, with their values. */
    public fun filled(): List<Pair<Field, String>> = FIELDS.map { it to it.get(this).trim() }.filter { it.second.isNotEmpty() }

    public companion object {
        public val FIELDS: List<Field> = listOf(
            Field("Title", "TIT2", "TITLE") { it.title },
            Field("Artist", "TPE1", "ARTIST") { it.artist },
            Field("Album", "TALB", "ALBUM") { it.album },
            Field("Album artist", "TPE2", "ALBUMARTIST") { it.albumArtist },
            Field("Track", "TRCK", "TRACKNUMBER") { it.track },
            Field("Disc", "TPOS", "DISCNUMBER") { it.disc },
            Field("Year", "TDRC", "DATE") { it.year },
            Field("Genre", "TCON", "GENRE") { it.genre },
            Field("Composer", "TCOM", "COMPOSER") { it.composer },
            Field("Comment", "COMM", "COMMENT") { it.comment },
        )
        private val RESERVED = FIELDS.map { it.vorbis } + listOf("LYRICS", "UNSYNCEDLYRICS", "YEAR", AudioTags.KEY)
        private val KEY_CHARS = Regex("[A-Za-z0-9 _.-]{1,40}")

        /** A field name of the user's own: 1 to 40 letters, digits, spaces, `_`, `.` or `-`, and not a standard field. */
        public fun validKey(key: String): Boolean = KEY_CHARS.matches(key) && key.trim() == key && key.uppercase() !in RESERVED
    }
}

/**
 * Writes a song's tags, its lyrics and its recipe (a JSON text) into a finished mp3, flac or wav file, and reads them
 * back. mp3: an ID3v2.4 tag (text frames, COMM, USLT, and the user's own fields and the recipe as TXXX); wav: the same
 * tag in an `id3 ` chunk at the end; flac: a Vorbis comment block. Writing again replaces the earlier tag. The audio
 * itself is copied unchanged.
 */
public object AudioTags {
    public const val KEY: String = "YUE2_RECIPE"
    private const val MAX_TAG = 4 shl 20
    private val YEAR = Regex("\\b\\d{4}\\b")

    public fun write(file: File, title: String, lyrics: String, recipe: String): Unit = write(file, SongTags(title), lyrics, recipe)

    public fun write(file: File, tags: SongTags, lyrics: String, recipe: String) {
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            file.inputStream().buffered().use { input ->
                temp.outputStream().buffered().use { out ->
                    when (file.extension.lowercase()) {
                        "mp3" -> mp3(input, out, id3(tags, lyrics, recipe))
                        "flac" -> flac(input, out, vorbis(tags, lyrics, recipe))
                        "wav" -> wav(input, out, id3(tags, lyrics, recipe), wavKept(file))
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
    public fun read(input: InputStream): String? = readAll(input)?.get(KEY)

    /**
     * Every text field in the file's tag, under its Vorbis name (TITLE, ARTIST, ..., LYRICS, the user's own names, and
     * YUE2_RECIPE), or null when the file has no tag this class reads.
     */
    public fun readAll(input: InputStream): Map<String, String>? = try {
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

    private fun id3(tags: SongTags, lyrics: String, recipe: String): ByteArray {
        val utf8 = byteArrayOf(3)
        val end = byteArrayOf(0)
        val body = ByteArrayOutputStream()
        fun frame(id: String, vararg parts: ByteArray) {
            body.write(id.toByteArray())
            body.write(be(unsynchsafe(parts.sumOf { it.size })))
            body.write(byteArrayOf(0, 0))
            parts.forEach(body::write)
        }
        for ((field, value) in tags.filled()) {
            if (field.id3 == "COMM") frame("COMM", utf8, "und".toByteArray(), end, value.toByteArray())
            else frame(field.id3, utf8, value.toByteArray())
            // Android's media library reads the year only from ID3v2.3's TYER, so it goes in that frame too
            if (field.id3 == "TDRC") YEAR.find(value)?.let { frame("TYER", utf8, it.value.toByteArray()) }
        }
        if (lyrics.isNotBlank()) frame("USLT", utf8, "und".toByteArray(), end, lyrics.toByteArray())
        for ((key, value) in tags.custom) if (SongTags.validKey(key)) frame("TXXX", utf8, key.toByteArray(), end, value.toByteArray())
        frame("TXXX", utf8, KEY.toByteArray(), end, recipe.toByteArray())
        return "ID3".toByteArray() + byteArrayOf(4, 0, 0) + be(unsynchsafe(body.size())) + body.toByteArray()
    }

    private fun readId3(body: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var at = 0
        while (at + 10 <= body.size && body[at] != 0.toByte()) {
            val id = String(body, at, 4, Charsets.ISO_8859_1)
            val size = synchsafe(int(body, at + 4))
            val data = body.copyOfRange(at + 10, at + 10 + size)
            at += 10 + size
            if (data.isEmpty()) continue
            val charset = if (data[0] == 3.toByte()) Charsets.UTF_8 else Charsets.ISO_8859_1
            fun after(from: Int): Pair<String, String> { // a description ended by a zero, then the text
                val zero = (from until data.size).firstOrNull { data[it] == 0.toByte() } ?: data.size
                return String(data, from, zero - from, charset) to String(data, minOf(zero + 1, data.size), maxOf(0, data.size - zero - 1), charset)
            }
            when (id) {
                "TXXX" -> after(1).let { (key, value) -> out[key] = value }
                "USLT" -> out["LYRICS"] = after(4).second
                "COMM" -> out["COMMENT"] = after(4).second
                else -> SongTags.FIELDS.firstOrNull { it.id3 == id }?.let { out[it.vorbis] = String(data, 1, data.size - 1, charset) }
            }
        }
        return out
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

    /** The file's length and the bytes of its chunks that are kept: all but an older tag. */
    private fun wavKept(file: File): Pair<Long, Long> {
        val length = file.length()
        var kept = 0L
        DataInputStream(file.inputStream().buffered()).use { d ->
            require(text(d, 4) == "RIFF") { "not a wav file" }
            d.readInt(); text(d, 4)
            var left = length - 12
            while (left >= 8) {
                val id = text(d, 4)
                val size = Integer.reverseBytes(d.readInt()).toLong() and 0xFFFF_FFFFL
                val padded = minOf(size + size % 2, left - 8)
                if (id != "id3 ") kept += 8 + padded
                skip(d, padded)
                left -= 8 + padded
            }
        }
        return length to kept
    }

    private fun wav(input: InputStream, out: OutputStream, tag: ByteArray, sizes: Pair<Long, Long>) {
        val (length, kept) = sizes
        val d = DataInputStream(input)
        require(text(d, 4) == "RIFF" && kept + tag.size < 0xFFFF_FFF0L) { "not a plain wav file" }
        d.readInt()
        require(text(d, 4) == "WAVE") { "not a wav file" }
        out.write("RIFF".toByteArray())
        out.write(le((4 + kept + 8 + tag.size + tag.size % 2).toInt()))
        out.write("WAVE".toByteArray())
        var left = length - 12
        while (left >= 8) {
            val id = text(d, 4)
            val size = Integer.reverseBytes(d.readInt()).toLong() and 0xFFFF_FFFFL
            val padded = minOf(size + size % 2, left - 8)
            left -= 8 + padded
            if (id == "id3 ") { skip(d, padded); continue } // replaced below
            out.write(id.toByteArray(Charsets.ISO_8859_1))
            out.write(le(size.toInt()))
            copy(d, out, padded)
        }
        out.write("id3 ".toByteArray())
        out.write(le(tag.size))
        out.write(tag)
        if (tag.size % 2 == 1) out.write(0)
    }

    private fun readWav(d: DataInputStream): Map<String, String>? {
        d.readInt(); d.readInt()
        while (true) {
            val id = text(d, 4)
            val size = Integer.reverseBytes(d.readInt()).toLong() and 0xFFFF_FFFFL
            if (id == "id3 ") return bytes(d, size.toInt()).let { readId3(it.copyOfRange(10, it.size)) }
            skip(d, size + size % 2)
        }
    }

    // ---- flac ----

    private fun vorbis(tags: SongTags, lyrics: String, recipe: String): ByteArray {
        val lines = (tags.filled().map { (field, value) -> "${field.vorbis}=$value" } +
            // and in a flac only from YEAR
            listOfNotNull(YEAR.find(tags.year)?.let { "YEAR=${it.value}" }) +
            listOfNotNull(lyrics.takeIf { it.isNotBlank() }?.let { "LYRICS=$it" }) +
            tags.custom.filterKeys(SongTags::validKey).map { (key, value) -> "$key=$value" } + "$KEY=$recipe").map { it.toByteArray() }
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

    private fun readFlac(d: DataInputStream): Map<String, String>? {
        while (true) {
            val head = d.readInt()
            val data = bytes(d, head and 0xFFFFFF)
            if (head ushr 24 and 0x7F == 4) {
                fun le(at: Int) = Integer.reverseBytes(int(data, at))
                val out = LinkedHashMap<String, String>()
                var at = 4 + le(0)
                repeat(le(at).also { at += 4 }) {
                    val line = String(data, at + 4, le(at), Charsets.UTF_8)
                    val eq = line.indexOf('=')
                    if (eq > 0 && !line.startsWith("YEAR=")) out[line.substring(0, eq).let { k -> if (SongTags.validKey(k)) k else k.uppercase() }] = line.substring(eq + 1)
                    at += 4 + le(at)
                }
                return out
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
