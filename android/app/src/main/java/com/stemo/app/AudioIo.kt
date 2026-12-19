package com.stemo.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decoded PCM as separate left/right channels of float samples in [-1, 1]. */
class Pcm(val left: FloatArray, val right: FloatArray, val sampleRate: Int) {
    val frames get() = left.size
}

object AudioIo {

    /** Decode any supported audio/video file (via its Uri) to stereo float PCM. */
    fun decode(context: Context, uri: Uri): Pcm {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                track = i; format = fmt; break
            }
        }
        if (track < 0 || format == null) {
            extractor.release()
            throw IllegalArgumentException("No audio track found in this file.")
        }
        extractor.selectTrack(track)

        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE))
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100

        val pcm = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false
        val timeoutUs = 10_000L

        while (!sawOutputEos) {
            if (!sawInputEos) {
                val inIdx = codec.dequeueInputBuffer(timeoutUs)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)!!
                    val sampleSize = extractor.readSampleData(inBuf, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawInputEos = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }

            val outIdx = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                outIdx >= 0 -> {
                    if (info.size > 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val chunk = ByteArray(info.size)
                        outBuf.get(chunk)
                        pcm.write(chunk)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEos = true
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val of = codec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                        sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                }
            }
        }

        codec.stop(); codec.release(); extractor.release()

        // interpret bytes as little-endian 16-bit PCM
        val bytes = pcm.toByteArray()
        if (bytes.isEmpty()) throw IllegalStateException("Decoding produced no audio.")
        val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val totalShorts = sb.remaining()
        if (channels < 1) channels = 1
        val framesCount = totalShorts / channels
        val left = FloatArray(framesCount)
        val right = FloatArray(framesCount)
        val norm = 1f / 32768f
        var idx = 0
        for (f in 0 until framesCount) {
            val l = sb.get(idx) * norm
            if (channels == 1) {
                left[f] = l; right[f] = l; idx += 1
            } else {
                val r = sb.get(idx + 1) * norm
                left[f] = l; right[f] = r
                idx += channels // skip any extra channels beyond stereo
            }
        }
        return Pcm(left, right, sampleRate)
    }

    /** Simple decimate-by-2 with a 2-tap average (crude anti-alias). */
    fun decimate2(x: FloatArray): FloatArray {
        val n = x.size / 2
        val out = FloatArray(n)
        for (i in 0 until n) out[i] = 0.5f * (x[2 * i] + x[2 * i + 1])
        return out
    }

    /** Write a stereo 16-bit PCM WAV file from left/right float arrays. */
    fun writeWav(file: File, left: FloatArray, right: FloatArray, sampleRate: Int) {
        val n = minOf(left.size, right.size)
        val channels = 2
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = n * channels * 2
        FileOutputStream(file).use { fos ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray())
            header.putInt(36 + dataSize)
            header.put("WAVE".toByteArray())
            header.put("fmt ".toByteArray())
            header.putInt(16)
            header.putShort(1)                 // PCM
            header.putShort(channels.toShort())
            header.putInt(sampleRate)
            header.putInt(byteRate)
            header.putShort((channels * bitsPerSample / 8).toShort())
            header.putShort(bitsPerSample.toShort())
            header.put("data".toByteArray())
            header.putInt(dataSize)
            fos.write(header.array())

            val buf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) {
                buf.putShort(toS16(left[i]))
                buf.putShort(toS16(right[i]))
            }
            fos.write(buf.array())
        }
    }

    /** Write a mono float array to a temp file (little-endian float32). */
    fun writeMonoRaw(file: File, data: FloatArray) {
        val buf = ByteBuffer.allocate(data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in data) buf.putFloat(v)
        FileOutputStream(file).use { it.write(buf.array()) }
    }

    /** Read a mono float array back from a temp file written by [writeMonoRaw]. */
    fun readMonoRaw(file: File): FloatArray {
        val bytes = file.readBytes()
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }

    private fun toS16(v: Float): Short {
        var s = v
        if (s > 1f) s = 1f
        if (s < -1f) s = -1f
        return (s * 32767f).toInt().toShort()
    }
}
