package com.zya2.hiresplayer.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri

data class TrackInfo(
    val mime: String,
    val sampleRate: Int,
    val channels: Int,
    val durationUs: Long,
    val bitrate: Int,
    val codecName: String = ""
) {
    /** Short codec label like Mp3 / FLAC / AAC (Poweramp-style). */
    fun codecLabel(): String = when {
        mime.contains("mp3") || mime.contains("mpeg") -> "Mp3"
        mime.contains("flac") -> "FLAC"
        mime.contains("aac") || mime.contains("mp4") -> "AAC"
        mime.contains("opus") -> "Opus"
        mime.contains("vorbis") -> "Vorbis"
        mime.contains("wav") || mime.contains("raw") -> "WAV/PCM"
        mime.contains("alac") -> "ALAC"
        else -> mime.substringAfterLast('/').uppercase()
    }

    fun describe(): String {
        val durSec = if (durationUs > 0) durationUs / 1_000_000 else 0
        return "$mime / ${sampleRate}Hz / ${channels}ch / ${bitrate / 1000}kbps / ${durSec}s"
    }
}

/**
 * Platform decoder: MediaExtractor + MediaCodec -> interleaved PCM16.
 *
 * Why not FFmpeg in the prototype: the platform decoder already covers
 * FLAC / WAV / MP3 / AAC / M4A / Ogg Vorbis / Opus on virtually every
 * Android 10+ device with zero native libraries, which is what makes the
 * "works with a wide range of DACs and phones" goal testable today.
 * Known limits (documented in SPEC.md): some devices truncate 24-bit
 * sources to 16-bit here, and DSD / ALAC coverage depends on the device.
 */
class Decoder(private val context: Context) {

    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    var info: TrackInfo? = null
        private set

    fun open(uri: Uri, startUs: Long = 0): TrackInfo {
        release()
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        var audioTrack = -1
        var format: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                audioTrack = i
                format = f
                break
            }
        }
        require(audioTrack >= 0 && format != null) { "音声トラックが見つかりません" }
        ex.selectTrack(audioTrack)
        if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val sr = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
        val ch = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        val dur = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1
        val br = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) format.getInteger(MediaFormat.KEY_BIT_RATE) else 0
        val mc = MediaCodec.createDecoderByType(mime)
        mc.configure(format, null, null, 0)
        mc.start()
        extractor = ex
        codec = mc
        val ti = TrackInfo(mime, sr, ch, dur, br, try { mc.name } catch (e: Exception) { "" })
        info = ti
        return ti
    }

    /**
     * Run the decode loop on the calling thread until EOS or [shouldContinue]
     * returns false. [onPcm] receives raw little-endian PCM16 bytes.
     */
    fun decodeLoop(shouldContinue: () -> Boolean, onPcm: (ByteArray, Long) -> Unit) {
        val ex = extractor ?: return
        val mc = codec ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        val timeoutUs = 10_000L
        while (shouldContinue()) {
            if (!inputDone) {
                val inIdx = mc.dequeueInputBuffer(timeoutUs)
                if (inIdx >= 0) {
                    val inBuf = mc.getInputBuffer(inIdx)!!
                    val size = ex.readSampleData(inBuf, 0)
                    if (size < 0) {
                        mc.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        mc.queueInputBuffer(inIdx, 0, size, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val outIdx = mc.dequeueOutputBuffer(bufferInfo, timeoutUs)
            if (outIdx >= 0) {
                val outBuf = mc.getOutputBuffer(outIdx)
                if (outBuf != null && bufferInfo.size > 0) {
                    val bytes = ByteArray(bufferInfo.size)
                    outBuf.position(bufferInfo.offset)
                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                    outBuf.get(bytes)
                    onPcm(bytes, bufferInfo.presentationTimeUs)
                }
                mc.releaseOutputBuffer(outIdx, false)
                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
    }

    fun release() {
        try { codec?.stop() } catch (e: Exception) { }
        try { codec?.release() } catch (e: Exception) { }
        try { extractor?.release() } catch (e: Exception) { }
        codec = null
        extractor = null
    }
}
