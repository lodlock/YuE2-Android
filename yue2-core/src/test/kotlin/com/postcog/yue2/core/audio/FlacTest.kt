package com.postcog.yue2.core.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlacTest {
    private fun encode(a: PcmAudio): ByteArray = ByteArrayOutputStream().also { FlacEncoder.encode(a, it) }.toByteArray()

    private fun music(frames: Int, channels: Int, bits: Int, seed: Int = 1): PcmAudio {
        val rnd = Random(seed)
        val peak = (1 shl (bits - 1)) - 1
        val s = IntArray(frames * channels)
        for (i in 0 until frames) for (c in 0 until channels) {
            val t = i / 48000.0
            val v = 0.5 * sin(2 * PI * 220.0 * t + c) + 0.2 * sin(2 * PI * 331.0 * t) + 0.05 * (rnd.nextDouble() - 0.5)
            s[i * channels + c] = (v * peak).roundToInt().coerceIn(-peak - 1, peak)
        }
        return PcmAudio(48000, channels, bits, s)
    }

    @Test fun stereo16RoundTrips() {
        val a = music(3 * FlacEncoder.BLOCK + 1234, 2, 16)
        val bytes = encode(a)
        val d = TestFlacDecoder.decode(bytes)
        assertEquals(48000, d.sampleRate)
        assertEquals(2, d.channels)
        assertEquals(16, d.bitsPerSample)
        assertContentEquals(a.samples, d.samples)
        assertTrue(bytes.size < a.samples.size * 2, "compressed ${bytes.size} vs raw ${a.samples.size * 2}")
    }

    @Test fun stereo24RoundTripsIncludingFullScale() {
        val a = music(2 * FlacEncoder.BLOCK + 17, 2, 24, seed = 7)
        // full-scale square on the left, its inverse on the right: the side channel needs 25 bits
        for (i in 0 until 600) {
            val v = if ((i / 3) % 2 == 0) (1 shl 23) - 1 else -(1 shl 23)
            a.samples[i * 2] = v
            a.samples[i * 2 + 1] = if (v > 0) -(1 shl 23) else (1 shl 23) - 1
        }
        val d = TestFlacDecoder.decode(encode(a))
        assertContentEquals(a.samples, d.samples)
    }

    @Test fun silenceAndShortAndMono() {
        val silent = PcmAudio(44100, 2, 16, IntArray(2 * 5000))
        assertContentEquals(silent.samples, TestFlacDecoder.decode(encode(silent)).samples)
        val short = music(100, 1, 16, seed = 3)
        val d = TestFlacDecoder.decode(encode(short))
        assertEquals(1, d.channels)
        assertContentEquals(short.samples, d.samples)
        val noise = PcmAudio(48000, 1, 16, IntArray(5000) { Random(it).nextInt(-32768, 32768) })
        assertContentEquals(noise.samples, TestFlacDecoder.decode(encode(noise)).samples)
    }

    @Test fun wavReaderReads16And24Bit() {
        for (bits in listOf(16, 24)) {
            val a = music(1000, 2, bits, seed = bits)
            val wav = TestWav.write(a)
            val r = WavReader.read(ByteArrayInputStream(wav))
            assertEquals(a.sampleRate, r.sampleRate)
            assertEquals(bits, r.bitsPerSample)
            assertContentEquals(a.samples, r.samples)
        }
    }

    @Test fun fileConversionStreamsAndMatches() {
        for (bits in listOf(16, 24)) {
            val a = music(5 * FlacEncoder.BLOCK + 999, 2, bits, seed = 40 + bits)
            val dir = kotlin.io.path.createTempDirectory("flac").toFile()
            val wav = java.io.File(dir, "song.wav").apply { writeBytes(TestWav.write(a)) }
            val flac = FlacEncoder.convertWav(wav)
            assertEquals("song.flac", flac.name)
            assertTrue(!wav.exists(), "WAV removed after conversion")
            assertTrue(!java.io.File(dir, "song.flac.part").exists())
            // the streamed file and the in-memory encoder agree byte for byte
            assertContentEquals(encode(a), flac.readBytes())
            assertContentEquals(a.samples, TestFlacDecoder.decode(flac.readBytes()).samples)
            dir.deleteRecursively()
        }
    }

    @Test fun crcsMatchKnownValues() {
        // check values of CRC-8 (poly 0x07) and CRC-16 (poly 0x8005, no reflection) for "123456789"
        val b = "123456789".toByteArray()
        assertEquals(0xF4, FlacEncoder.crc8(b))
        assertEquals(0xFEE8, FlacEncoder.crc16(b))
    }
}

/** Writes a classic PCM WAV like yue2.cpp's. */
internal object TestWav {
    fun write(a: PcmAudio): ByteArray {
        val bps = a.bitsPerSample / 8
        val data = a.samples.size * bps
        val o = ByteArrayOutputStream()
        fun s(x: String) = o.write(x.toByteArray(Charsets.US_ASCII))
        fun le(v: Int, n: Int) { for (i in 0 until n) o.write((v shr (8 * i)) and 0xFF) }
        s("RIFF"); le(36 + data, 4); s("WAVE")
        s("fmt "); le(16, 4); le(1, 2); le(a.channels, 2); le(a.sampleRate, 4)
        le(a.sampleRate * a.channels * bps, 4); le(a.channels * bps, 2); le(a.bitsPerSample, 2)
        s("data"); le(data, 4)
        for (v in a.samples) le(v, bps)
        return o.toByteArray()
    }
}

/**
 * An independent decoder for the FLAC subset the encoder writes (and Rice escapes), written from
 * the specification for testing: checks the header CRC-8, frame CRC-16 and STREAMINFO MD5.
 */
internal object TestFlacDecoder {
    private class Reader(val b: ByteArray, var pos: Long = 0) {
        fun bit(): Int { val v = (b[(pos shr 3).toInt()].toInt() shr (7 - (pos and 7).toInt())) and 1; pos++; return v }
        fun bits(n: Int): Long { var v = 0L; repeat(n) { v = (v shl 1) or bit().toLong() }; return v }
        fun signed(n: Int): Long { val v = bits(n); return if (n > 0 && (v shr (n - 1)) and 1L == 1L) v - (1L shl n) else v }
        fun unary(): Long { var q = 0L; while (bit() == 0) q++; return q }
        fun align() { pos = (pos + 7) and 7L.inv() }
        val bytePos: Int get() = (pos shr 3).toInt()
    }

    fun decode(bytes: ByteArray): PcmAudio {
        val r = Reader(bytes)
        check(String(bytes, 0, 4) == "fLaC")
        r.pos = 32
        var rate = 0; var channels = 0; var bps = 0; var total = 0L; var md5 = ByteArray(16)
        while (true) {
            val last = r.bits(1) == 1L
            val type = r.bits(7).toInt()
            val len = r.bits(24).toInt()
            val start = r.bytePos
            if (type == 0) {
                r.bits(16); r.bits(16); r.bits(24); r.bits(24)
                rate = r.bits(20).toInt(); channels = r.bits(3).toInt() + 1; bps = r.bits(5).toInt() + 1
                total = r.bits(36)
                md5 = ByteArray(16) { r.bits(8).toByte() }
            }
            r.pos = (start + len).toLong() * 8
            if (last) break
        }
        val out = IntArray((total * channels).toInt())
        var done = 0L
        while (done < total) {
            val frameStart = r.bytePos
            check(r.bits(14) == 0x3FFEL) { "sync" }
            r.bits(1); r.bits(1)
            val bsCode = r.bits(4).toInt(); val srCode = r.bits(4).toInt()
            val assign = r.bits(4).toInt(); val ssCode = r.bits(3).toInt(); r.bits(1)
            // UTF-8 frame number
            val first = r.bits(8).toInt()
            var extra = 0
            while (extra < 7 && (first shl extra) and 0x80 != 0) extra++
            repeat(maxOf(0, extra - 1)) { r.bits(8) }
            val blockSize = when (bsCode) {
                1 -> 192; in 2..5 -> 576 shl (bsCode - 2); 6 -> r.bits(8).toInt() + 1; 7 -> r.bits(16).toInt() + 1
                else -> 256 shl (bsCode - 8)
            }
            check(srCode in listOf(0, 9, 10)) { "sample rate code $srCode" }
            check(ssCode == 0 || bps == mapOf(1 to 8, 2 to 12, 4 to 16, 5 to 20, 6 to 24)[ssCode])
            val headerEnd = r.bytePos
            val crc8 = r.bits(8).toInt()
            check(crc8 == FlacEncoder.crc8(bytes.copyOfRange(frameStart, headerEnd))) { "header CRC" }
            val nch = if (assign < 8) assign + 1 else 2
            val ch = Array(nch) { c ->
                val extraBit = (assign == 8 && c == 1) || (assign == 9 && c == 0) || (assign == 10 && c == 1)
                subframe(r, blockSize, bps + if (extraBit) 1 else 0)
            }
            r.align()
            val crc16 = r.bits(16).toInt()
            check(crc16 == FlacEncoder.crc16(bytes.copyOfRange(frameStart, r.bytePos - 2))) { "frame CRC" }
            for (i in 0 until blockSize) {
                val (a, b) = when (assign) {
                    8 -> ch[0][i] to ch[0][i] - ch[1][i]
                    9 -> ch[0][i] + ch[1][i] to ch[1][i]
                    10 -> { val side = ch[1][i]; val mid = (ch[0][i] shl 1) or (side and 1); ((mid + side) shr 1) to ((mid - side) shr 1) }
                    else -> ch[0][i] to (if (nch > 1) ch[1][i] else 0L)
                }
                val base = ((done + i) * channels).toInt()
                out[base] = a.toInt()
                if (channels > 1) out[base + 1] = b.toInt()
                for (c in 2 until nch) out[base + c] = ch[c][i].toInt()
            }
            done += blockSize
        }
        val a = PcmAudio(rate, channels, bps, out)
        check(MessageDigest.isEqual(md5, FlacEncoder.md5(a))) { "MD5" }
        return a
    }

    private fun subframe(r: Reader, n: Int, bps: Int): LongArray {
        check(r.bits(1) == 0L)
        val type = r.bits(6).toInt()
        check(r.bits(1) == 0L) { "wasted bits not expected" }
        return when {
            type == 0 -> { val v = r.signed(bps); LongArray(n) { v } }
            type == 1 -> LongArray(n) { r.signed(bps) }
            type in 8..12 -> {
                val order = type - 8
                val x = LongArray(n)
                for (i in 0 until order) x[i] = r.signed(bps)
                val res = residual(r, n, order)
                for (i in order until n) {
                    val e = res[i - order]
                    x[i] = e + when (order) {
                        0 -> 0L
                        1 -> x[i - 1]
                        2 -> 2 * x[i - 1] - x[i - 2]
                        3 -> 3 * x[i - 1] - 3 * x[i - 2] + x[i - 3]
                        else -> 4 * x[i - 1] - 6 * x[i - 2] + 4 * x[i - 3] - x[i - 4]
                    }
                }
                x
            }
            else -> error("subframe type $type")
        }
    }

    private fun residual(r: Reader, n: Int, order: Int): LongArray {
        val method = r.bits(2).toInt()
        check(method == 0 || method == 1)
        val pbits = if (method == 0) 4 else 5
        val po = r.bits(4).toInt()
        val parts = 1 shl po
        val out = LongArray(n - order)
        var idx = 0
        for (p in 0 until parts) {
            val count = n / parts - if (p == 0) order else 0
            val k = r.bits(pbits).toInt()
            if (k == (1 shl pbits) - 1) {
                val w = r.bits(5).toInt()
                repeat(count) { out[idx++] = r.signed(w) }
            } else {
                repeat(count) {
                    val u = (r.unary() shl k) or r.bits(k)
                    out[idx++] = if (u and 1L == 0L) u shr 1 else -((u + 1) shr 1)
                }
            }
        }
        return out
    }
}
