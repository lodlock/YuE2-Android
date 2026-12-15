package com.postcog.yue2.core.audio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * PCM audio read from a WAV file: interleaved signed integer samples.
 */
public class PcmAudio(
    public val sampleRate: Int,
    public val channels: Int,
    public val bitsPerSample: Int,
    /** Interleaved samples, frames x channels. */
    public val samples: IntArray,
) {
    public val frames: Int get() = samples.size / channels
}

/** Where the PCM samples of a WAV file are and what they look like. */
public class WavInfo(
    public val sampleRate: Int,
    public val channels: Int,
    public val bitsPerSample: Int,
    public val dataOffset: Long,
    public val dataBytes: Long,
) {
    public val frames: Long get() = dataBytes / (channels * (bitsPerSample / 8))
}

/**
 * Reads the RIFF/WAVE integer PCM files yue2.cpp writes (format tag 1, or WAVE_FORMAT_EXTENSIBLE
 * with a PCM sub-format; 16 or 24 bits).
 */
public object WavReader {
    public fun read(file: File): PcmAudio = file.inputStream().buffered().use { read(it) }

    public fun read(input: InputStream): PcmAudio {
        val bytes = input.readBytes()
        val info = parse(bytes, bytes.size.toLong())
        val bps = info.bitsPerSample / 8
        val n = (info.frames * info.channels).toInt()
        return PcmAudio(info.sampleRate, info.channels, info.bitsPerSample,
            IntArray(n).also { decode(bytes, info.dataOffset.toInt(), it, n, bps) })
    }

    /** Reads only the header of [file]; the samples are then streamed with [blocks]. */
    public fun info(file: File): WavInfo = RandomAccessFile(file, "r").use { f ->
        // Headers sit at the start: yue2.cpp's is 44 bytes, extensible ones under 100.
        val head = ByteArray(minOf(f.length(), 4096L).toInt())
        f.readFully(head)
        parse(head, f.length())
    }

    /** Streams the samples of [file] in blocks of up to [frames] frames (interleaved). */
    public fun blocks(file: File, info: WavInfo, frames: Int, each: (samples: IntArray, frames: Int) -> Unit) {
        val bps = info.bitsPerSample / 8
        val frameBytes = info.channels * bps
        val raw = ByteArray(frames * frameBytes)
        val samples = IntArray(frames * info.channels)
        file.inputStream().buffered(1 shl 16).use { input ->
            var skip = info.dataOffset
            while (skip > 0) skip -= input.skip(skip).also { require(it > 0) { "WAV ended early" } }
            var left = info.frames
            while (left > 0) {
                val n = minOf(frames.toLong(), left).toInt()
                var got = 0
                while (got < n * frameBytes) {
                    val r = input.read(raw, got, n * frameBytes - got)
                    require(r > 0) { "WAV data ended early" }
                    got += r
                }
                decode(raw, 0, samples, n * info.channels, bps)
                each(samples, n)
                left -= n
            }
        }
    }

    private fun decode(bytes: ByteArray, offset: Int, out: IntArray, count: Int, bps: Int) {
        var p = offset
        for (i in 0 until count) {
            out[i] = if (bps == 2) {
                ((bytes[p].toInt() and 0xFF) or (bytes[p + 1].toInt() shl 8)).toShort().toInt()
            } else {
                (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or (bytes[p + 2].toInt() shl 16)
            }
            p += bps
        }
    }

    /** Parses the chunk list in [bytes] (the file's start); [fileSize] bounds the data chunk. */
    private fun parse(bytes: ByteArray, fileSize: Long): WavInfo {
        require(bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "not a RIFF/WAVE file" }
        var pos = 12
        var tag = -1
        var channels = 0
        var rate = 0
        var bits = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = le32(bytes, pos + 4).toLong() and 0xFFFFFFFFL
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    require(body + 16 <= bytes.size) { "truncated fmt chunk" }
                    tag = le16(bytes, body)
                    channels = le16(bytes, body + 2)
                    rate = le32(bytes, body + 4)
                    bits = le16(bytes, body + 14)
                    // WAVE_FORMAT_EXTENSIBLE: the real format is the first 2 bytes of the sub-format GUID
                    if (tag == 0xFFFE && size >= 26 && body + 26 <= bytes.size) tag = le16(bytes, body + 24)
                }
                "data" -> {
                    require(tag == 1) { "only integer PCM WAV can become FLAC (format tag $tag)" }
                    require(bits == 16 || bits == 24) { "only 16- and 24-bit PCM is supported ($bits)" }
                    require(channels in 1..8) { "unsupported channel count $channels" }
                    // A streaming writer may leave the size at 0 or 0xFFFFFFFF: then the data runs to the end
                    val avail = fileSize - body
                    val data = if (size == 0L || size > avail) avail else size
                    return WavInfo(rate, channels, bits, body.toLong(), data)
                }
            }
            pos = body + size.toInt() + (size.toInt() and 1)
        }
        throw IllegalArgumentException("WAV file has no data chunk")
    }

    private fun le16(b: ByteArray, p: Int) = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, p: Int) = le16(b, p) or (le16(b, p + 2) shl 16)
}

/**
 * A small lossless FLAC encoder (ours, MIT; written from the FLAC format specification, RFC 9639).
 * Fixed-blocksize frames of [BLOCK] samples; each subframe is CONSTANT, VERBATIM or FIXED order
 * 0–4 with partitioned Rice residuals; stereo picks the cheapest of left/right, left/side,
 * side/right and mid/side per frame. STREAMINFO carries the MD5 of the samples, so standard
 * tools (`flac -t`) can verify the file.
 */
public object FlacEncoder {
    public const val BLOCK: Int = 4096
    private const val MAX_PARTITION_ORDER = 8

    public fun encode(audio: PcmAudio, out: File) {
        out.outputStream().buffered(1 shl 16).use { encode(audio, it) }
    }

    public fun encode(audio: PcmAudio, out: OutputStream) {
        checkFormat(audio.sampleRate, audio.channels, audio.bitsPerSample)
        val frames = ByteArrayOutputStream()
        val sizes = FrameSizes()
        var start = 0
        var index = 0L
        while (start < audio.frames) {
            val len = minOf(BLOCK, audio.frames - start)
            val block = audio.samples.copyOfRange(start * audio.channels, (start + len) * audio.channels)
            frames.write(sizes.add(frame(audio, block, len, index++)))
            start += len
        }
        out.write(MAGIC)
        out.write(streamInfo(audio.sampleRate, audio.channels, audio.bitsPerSample, audio.frames.toLong(), sizes, md5(audio)))
        frames.writeTo(out)
    }

    /**
     * Encodes [wav] into [out] one block at a time, so memory stays at a few blocks whatever the
     * song length: STREAMINFO is written as a placeholder and filled in at the end.
     */
    public fun encode(wav: File, info: WavInfo, out: File) {
        checkFormat(info.sampleRate, info.channels, info.bitsPerSample)
        val bytes = (info.bitsPerSample + 7) / 8
        val md = MessageDigest.getInstance("MD5")
        val sizes = FrameSizes()
        val fmt = PcmAudio(info.sampleRate, info.channels, info.bitsPerSample, IntArray(0))
        RandomAccessFile(out, "rw").use { raf ->
            raf.setLength(0)
            val stream = java.io.BufferedOutputStream(java.io.FileOutputStream(raf.fd), 1 shl 16)
            stream.write(MAGIC)
            stream.write(ByteArray(STREAMINFO_BYTES))
            var index = 0L
            val mdBuf = ByteArray(BLOCK * info.channels * bytes)
            WavReader.blocks(wav, info, BLOCK) { samples, n ->
                var k = 0
                for (i in 0 until n * info.channels) {
                    val s = samples[i]
                    for (b in 0 until bytes) mdBuf[k++] = (s shr (8 * b)).toByte()
                }
                md.update(mdBuf, 0, k)
                stream.write(sizes.add(frame(fmt, samples, n, index++)))
            }
            stream.flush()
            raf.seek(MAGIC.size.toLong())
            raf.write(streamInfo(info.sampleRate, info.channels, info.bitsPerSample, info.frames, sizes, md.digest()))
        }
    }

    private val MAGIC = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())
    private const val STREAMINFO_BYTES = 4 + 34

    private class FrameSizes {
        var min = Int.MAX_VALUE
        var max = 0
        fun add(f: ByteArray): ByteArray { min = minOf(min, f.size); max = maxOf(max, f.size); return f }
    }

    private fun checkFormat(rate: Int, channels: Int, bps: Int) {
        require(bps in 4..24) { "bits per sample must be 4..24" }
        require(channels in 1..8) { "channels must be 1..8" }
        require(rate in 1..655350) { "sample rate out of range" }
    }

    /** MD5 of the samples as signed little-endian integers of ceil(bps/8) bytes, interleaved. */
    internal fun md5(audio: PcmAudio): ByteArray {
        val bytes = (audio.bitsPerSample + 7) / 8
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(8192 * bytes)
        var k = 0
        for (s in audio.samples) {
            for (b in 0 until bytes) buf[k++] = (s shr (8 * b)).toByte()
            if (k == buf.size) { md.update(buf, 0, k); k = 0 }
        }
        md.update(buf, 0, k)
        return md.digest()
    }

    private fun streamInfo(rate: Int, channels: Int, bps: Int, total: Long, sizes: FrameSizes, md5: ByteArray): ByteArray {
        val minFrame = if (total == 0L) 0 else sizes.min
        val maxFrame = sizes.max
        val w = BitWriter()
        w.bits(1, 1) // last metadata block
        w.bits(0, 7) // STREAMINFO
        w.bits(34, 24)
        // One block size for every frame but the last; a stream of one short block declares that size
        val declared = if (total >= BLOCK) BLOCK else maxOf(16, total.toInt())
        w.bits(declared.toLong(), 16)
        w.bits(declared.toLong(), 16)
        w.bits(minFrame.toLong(), 24)
        w.bits(maxFrame.toLong(), 24)
        w.bits(rate.toLong(), 20)
        w.bits((channels - 1).toLong(), 3)
        w.bits((bps - 1).toLong(), 5)
        w.bits(total, 36)
        for (b in md5) w.bits(b.toLong() and 0xFF, 8)
        return w.toByteArray()
    }

    /** One frame from [block], [len] interleaved frames; [a] gives only the format. */
    private fun frame(a: PcmAudio, block: IntArray, len: Int, index: Long): ByteArray {
        val ch = a.channels
        val bps = a.bitsPerSample
        val chans = Array(ch) { c -> LongArray(len) { i -> block[i * ch + c].toLong() } }
        if (ch != 2) return assemble(a, len, index, ch - 1, chans.map { plan(it, bps) })
        // Stereo: the cheapest of left/right, left/side, side/right and mid/side
        val l = chans[0]
        val r = chans[1]
        val pl = plan(l, bps)
        val pr = plan(r, bps)
        val ps = plan(LongArray(len) { l[it] - r[it] }, bps + 1)
        val pm = plan(LongArray(len) { (l[it] + r[it]) shr 1 }, bps)
        val options = listOf(1 to listOf(pl, pr), 8 to listOf(pl, ps), 9 to listOf(ps, pr), 10 to listOf(pm, ps))
        val best = options.minBy { (_, s) -> s[0].bits + s[1].bits }
        return assemble(a, len, index, best.first, best.second)
    }

    private fun assemble(a: PcmAudio, len: Int, index: Long, assignment: Int, subs: List<Plan>): ByteArray {
        val w = BitWriter()
        w.bits(0x3FFE, 14) // sync
        w.bits(0, 1)
        w.bits(0, 1) // fixed blocksize
        val bsCode = if (len == BLOCK) 12 else 7 // 4096, or 16-bit (len - 1) at the end of the header
        w.bits(bsCode.toLong(), 4)
        val srCode = when (a.sampleRate) {
            88200 -> 1; 176400 -> 2; 192000 -> 3; 8000 -> 4; 16000 -> 5; 22050 -> 6; 24000 -> 7
            32000 -> 8; 44100 -> 9; 48000 -> 10; 96000 -> 11; else -> 0
        }
        w.bits(srCode.toLong(), 4)
        w.bits(assignment.toLong(), 4)
        val bpsCode = when (a.bitsPerSample) { 8 -> 1; 12 -> 2; 16 -> 4; 20 -> 5; 24 -> 6; else -> 0 }
        w.bits(bpsCode.toLong(), 3)
        w.bits(0, 1)
        w.utf8(index)
        if (bsCode == 7) w.bits((len - 1).toLong(), 16)
        w.bits(crc8(w.toByteArray()).toLong(), 8)
        for (s in subs) s.write(w)
        w.flushToByte()
        val bytes = w.toByteArray()
        val crc = crc16(bytes)
        return bytes + byteArrayOf((crc shr 8).toByte(), crc.toByte())
    }

    /** A chosen subframe encoding and its size in bits, written only if the frame picks it. */
    private class Plan(val bits: Long, val write: (BitWriter) -> Unit)

    /** The cheapest of CONSTANT, FIXED order 0..4 (partitioned Rice) and VERBATIM. */
    private fun plan(x: LongArray, bps: Int): Plan {
        val n = x.size
        if (x.all { it == x[0] }) return Plan(8L + bps) { w -> w.bits(0, 8); w.signed(x[0], bps) }
        var best = Plan(8L + n.toLong() * bps) { w -> w.bits(0, 1); w.bits(1, 6); w.bits(0, 1); for (v in x) w.signed(v, bps) }
        for (order in 0..minOf(4, n - 1)) {
            val res = residual(x, order) ?: continue
            val u = LongArray(res.size) { if (res[it] >= 0) res[it] shl 1 else ((-res[it]) shl 1) - 1 }
            val rp = ricePlan(u, order, n)
            val bits = 8L + order.toLong() * bps + rp.bits
            if (bits < best.bits) {
                best = Plan(bits) { w ->
                    w.bits(0, 1); w.bits((8 + order).toLong(), 6); w.bits(0, 1)
                    for (i in 0 until order) w.signed(x[i], bps)
                    writeRice(w, u, order, n, rp)
                }
            }
        }
        return best
    }

    /** Fixed-predictor residual, or null if one does not fit in 32 bits (the decoder limit). */
    private fun residual(x: LongArray, order: Int): LongArray? {
        val n = x.size
        val r = LongArray(n - order)
        for (i in order until n) {
            val v = when (order) {
                0 -> x[i]
                1 -> x[i] - x[i - 1]
                2 -> x[i] - 2 * x[i - 1] + x[i - 2]
                3 -> x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]
                else -> x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4]
            }
            if (v > Int.MAX_VALUE || v < Int.MIN_VALUE) return null
            r[i - order] = v
        }
        return r
    }

    private class RicePlan(val bits: Long, val partitionOrder: Int, val params: IntArray)

    /**
     * Partition order and Rice parameters (method 0, 4-bit parameters) with the fewest bits, from
     * per-partition sums of the folded residuals: a partition of c values with sum S costs about
     * c * (k + 1) + S >> k bits with parameter k.
     */
    private fun ricePlan(u: LongArray, order: Int, blockSize: Int): RicePlan {
        var maxPo = 0
        while (maxPo < MAX_PARTITION_ORDER && blockSize % (2 shl maxPo) == 0 && blockSize / (2 shl maxPo) > order) maxPo++
        // sums and counts at the finest order, merged pairwise for coarser ones
        var parts = 1 shl maxPo
        var sums = LongArray(parts)
        var counts = IntArray(parts)
        val partLen = blockSize / parts
        var idx = 0
        for (p in 0 until parts) {
            val c = if (p == 0) partLen - order else partLen
            var s = 0L
            for (i in idx until idx + c) s += u[i]
            sums[p] = s; counts[p] = c; idx += c
        }
        var best: RicePlan? = null
        var po = maxPo
        while (true) {
            val params = IntArray(parts)
            var total = 6L
            for (p in 0 until parts) {
                val c = counts[p].toLong()
                var bestK = 0
                var bestBits = Long.MAX_VALUE
                for (k in 0..14) {
                    val bits = 4L + c * (k + 1) + (sums[p] shr k)
                    if (bits < bestBits) { bestBits = bits; bestK = k }
                }
                params[p] = bestK
                total += bestBits
            }
            if (best == null || total < best.bits) best = RicePlan(total, po, params)
            if (po == 0) break
            po--
            parts /= 2
            sums = LongArray(parts) { sums[2 * it] + sums[2 * it + 1] }
            counts = IntArray(parts) { counts[2 * it] + counts[2 * it + 1] }
        }
        return best!!
    }

    private fun writeRice(w: BitWriter, u: LongArray, order: Int, blockSize: Int, rp: RicePlan) {
        w.bits(0, 2)
        w.bits(rp.partitionOrder.toLong(), 4)
        val parts = 1 shl rp.partitionOrder
        val partLen = blockSize / parts
        var idx = 0
        for (p in 0 until parts) {
            val count = if (p == 0) partLen - order else partLen
            val k = rp.params[p]
            w.bits(k.toLong(), 4)
            for (i in idx until idx + count) {
                val v = u[i]
                w.unary(v shr k)
                if (k > 0) w.bits(v and ((1L shl k) - 1), k)
            }
            idx += count
        }
    }

    internal fun crc8(b: ByteArray): Int {
        var crc = 0
        for (x in b) {
            crc = crc xor (x.toInt() and 0xFF)
            repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF }
        }
        return crc
    }

    internal fun crc16(b: ByteArray): Int {
        var crc = 0
        for (x in b) {
            crc = crc xor ((x.toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }

    /** Converts a WAV file to FLAC next to it (same name, .flac) and returns the FLAC file. */
    public fun convertWav(wav: File, deleteWav: Boolean = true): File {
        val flac = File(wav.parentFile, wav.nameWithoutExtension + ".flac")
        val tmp = File(flac.path + ".part")
        encode(wav, WavReader.info(wav), tmp)
        if (!tmp.renameTo(flac)) {
            tmp.copyTo(flac, overwrite = true)
            tmp.delete()
        }
        if (deleteWav) wav.delete()
        return flac
    }
}

/** MSB-first bit writer. */
internal class BitWriter {
    private var buf = ByteArray(1024)
    private var size = 0 // whole bytes
    private var acc = 0L
    private var accBits = 0
    var bitCount: Long = 0
        private set

    fun bits(value: Long, n: Int) {
        if (n == 0) return
        var left = n
        while (left > 0) {
            val take = minOf(left, 32)
            val chunk = (value ushr (left - take)) and ((1L shl take) - 1)
            acc = (acc shl take) or chunk
            accBits += take
            left -= take
            while (accBits >= 8) {
                accBits -= 8
                put(((acc ushr accBits) and 0xFF).toInt())
            }
            acc = acc and ((1L shl accBits) - 1)
        }
        bitCount += n
    }

    fun signed(v: Long, n: Int) = bits(v and ((1L shl n) - 1), n)

    fun unary(q: Long) {
        var z = q
        while (z >= 32) { bits(0, 32); z -= 32 }
        bits(1, z.toInt() + 1)
    }

    fun utf8(v: Long) {
        when {
            v < 0x80 -> bits(v, 8)
            else -> {
                var n = 2
                while (n < 7 && v >= (1L shl (5 * n + 1))) n++
                bits(((0xFF00 shr n) and 0xFF).toLong() or (v shr (6 * (n - 1))), 8)
                for (i in n - 2 downTo 0) bits(0x80L or ((v shr (6 * i)) and 0x3F), 8)
            }
        }
    }

    fun flushToByte() {
        if (accBits > 0) bits(0, 8 - accBits)
    }

    fun append(o: BitWriter) {
        for (i in 0 until o.size) bits((o.buf[i].toLong() and 0xFF), 8)
        if (o.accBits > 0) bits(o.acc, o.accBits)
    }

    private fun put(b: Int) {
        if (size == buf.size) buf = buf.copyOf(buf.size * 2)
        buf[size++] = b.toByte()
    }

    fun toByteArray(): ByteArray {
        check(accBits == 0) { "not byte aligned" }
        return buf.copyOf(size)
    }
}
