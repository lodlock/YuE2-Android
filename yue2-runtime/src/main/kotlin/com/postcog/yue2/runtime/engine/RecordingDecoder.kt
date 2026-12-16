package com.postcog.yue2.runtime.engine

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes any audio Android can play (MP3, AAC/M4A, FLAC, Ogg, WAV) to a 16-bit WAV, the format
 * the transcriber reads. Stops after [MAX_SECONDS]. Blocking; call it off the main thread.
 */
public object RecordingDecoder {
    public const val MAX_SECONDS: Int = 600

    /** Returns the length written, in seconds. */
    public fun toWav(context: Context, source: Uri, out: File, cancelled: () -> Boolean = { false }): Double {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, source, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: throw IOException("this file has no audio")
            extractor.selectTrack(track)
            val input = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(input, null, null, 0)
            codec.start()
            return decode(extractor, codec, input, out, cancelled)
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    private fun decode(extractor: MediaExtractor, codec: MediaCodec, input: MediaFormat, out: File, cancelled: () -> Boolean): Double {
        var rate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var bytes = 0L
        var sent = false
        val info = MediaCodec.BufferInfo()
        out.parentFile?.mkdirs()
        RandomAccessFile(out, "rw").use { f ->
            f.setLength(0)
            f.write(ByteArray(WAV_HEADER))
            while (true) {
                if (cancelled()) throw IOException("cancelled")
                if (!sent) {
                    val i = codec.dequeueInputBuffer(WAIT_US)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        sent = n < 0 || extractor.sampleTime > MAX_SECONDS * 1_000_000L
                        if (sent) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format = codec.outputFormat
                    rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else if (o >= 0) {
                    val pcm = codec.getOutputBuffer(o)!!
                    pcm.position(info.offset)
                    pcm.limit(info.offset + info.size)
                    val s16 = toS16(pcm.slice().order(ByteOrder.nativeOrder()), encoding)
                    f.write(s16)
                    bytes += s16.size
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (bytes == 0L) throw IOException("no audio could be decoded")
            f.seek(0)
            f.write(header(bytes, rate, channels))
        }
        return bytes / 2.0 / channels / rate
    }

    private fun toS16(pcm: ByteBuffer, encoding: Int): ByteArray = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> ByteArray(pcm.remaining()).also { pcm.get(it) }
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val values = pcm.asFloatBuffer()
            val b = ByteBuffer.allocate(values.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN)
            while (values.hasRemaining()) b.putShort((values.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            b.array()
        }
        else -> throw IOException("unsupported decoder output (PCM encoding $encoding)")
    }

    private fun header(bytes: Long, rate: Int, channels: Int): ByteArray =
        ByteBuffer.allocate(WAV_HEADER).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((bytes + 36).toInt()); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(channels.toShort()); putInt(rate); putInt(rate * channels * 2)
            putShort((channels * 2).toShort()); putShort(16); put("data".toByteArray()); putInt(bytes.toInt())
        }.array()

    private const val WAV_HEADER = 44
    private const val WAIT_US = 10_000L
}
