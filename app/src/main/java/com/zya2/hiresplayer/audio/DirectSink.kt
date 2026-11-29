package com.zya2.hiresplayer.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build

/**
 * AudioTrack output opened at an explicit sample rate with float samples
 * (or PCM16 on the bypass path), LOW_LATENCY performance mode, and an
 * optional preferred output device.
 *
 * This is the practical "wide DAC support" route: any USB Audio Class
 * DAC the OS can route to (UAC1/UAC2, cheap dongles included) can be
 * selected here, and because the track rate is set explicitly instead of
 * leaving everything to the system mixer, a 44.1kHz source is not forced
 * through the usual 48kHz mixer resample when the DAC supports 44.1kHz.
 */
class DirectSink(
    val sampleRate: Int,
    val channels: Int,
    val floatMode: Boolean,
    preferredDevice: AudioDeviceInfo?
) {
    private var track: AudioTrack? = null
    var actualFloatMode: Boolean = floatMode
        private set

    init {
        track = build(floatMode, preferredDevice)
        if (track == null && floatMode) {
            // Some routes reject float; fall back to PCM16 rather than failing.
            actualFloatMode = false
            track = build(false, preferredDevice)
        }
        check(track != null) { "AudioTrackを作成できませんでした (${sampleRate}Hz)" }
        if (preferredDevice != null && Build.VERSION.SDK_INT >= 28) {
            try { track?.preferredDevice = preferredDevice } catch (e: Exception) { }
        }
    }

    private fun build(useFloat: Boolean, device: AudioDeviceInfo?): AudioTrack? {
        val channelMask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val encoding = if (useFloat) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
        if (minBuf <= 0) return null
        val bufSize = minBuf * 4
        return try {
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(encoding)
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= 26) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            val t = builder.build()
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                t.release()
                null
            } else t
        } catch (e: Exception) {
            null
        }
    }

    fun play() { track?.play() }
    fun pause() { try { track?.pause() } catch (e: Exception) { } }
    fun flush() { try { track?.flush() } catch (e: Exception) { } }

    /** Blocking write of interleaved float samples. Returns frames written. */
    fun writeFloat(data: FloatArray, frames: Int): Int {
        val t = track ?: return -1
        if (actualFloatMode) {
            val written = t.write(data, 0, frames * channels, AudioTrack.WRITE_BLOCKING)
            return if (written > 0) written / channels else written
        }
        // float -> PCM16 conversion path
        val shorts = ShortArray(frames * channels)
        for (i in 0 until frames * channels) {
            val v = DspMath.clamp(data[i].toDouble(), -1.0, 1.0)
            shorts[i] = (v * 32767.0).toInt().toShort()
        }
        val written = t.write(shorts, 0, shorts.size, AudioTrack.WRITE_BLOCKING)
        return if (written > 0) written / channels else written
    }

    /** Blocking write of raw PCM16 bytes (bit-perfect bypass path). */
    fun writePcm16(data: ByteArray): Int {
        val t = track ?: return -1
        return t.write(data, 0, data.size, AudioTrack.WRITE_BLOCKING)
    }

    fun release() {
        try { track?.stop() } catch (e: Exception) { }
        try { track?.release() } catch (e: Exception) { }
        track = null
    }
}
