package com.zya2.hiresplayer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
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
    override val sampleRate: Int,
    override val channels: Int,
    val floatMode: Boolean,
    preferredDevice: AudioDeviceInfo?,
    /** Buffer size as a multiple of the platform minimum (Poweramp-style "2x"). */
    val bufferMultiplier: Int = 2,
    /** Dither when converting float -> PCM16: 0 = none, 1 = TPDF, 2 = noise shaping. */
    val ditherMode: Int = 1,
    /** Android 14+ USB bit-perfect: set AudioMixerAttributes(BIT_PERFECT). */
    val context: Context? = null,
    val bitPerfect: Boolean = false
) : AudioSink {
    /** True when BIT_PERFECT mixer attributes were actually set on the track. */
    var bitPerfectApplied: Boolean = false
        private set
    // Kept so release() can clear the preferred mixer attributes again.
    private var bpManager: AudioManager? = null
    private var bpDevice: AudioDeviceInfo? = null
    private var bpAttrs: AudioAttributes? = null
    private var track: AudioTrack? = null
    override var actualFloatMode: Boolean = floatMode
        private set
    var bufferSizeBytes: Int = 0
        private set
    var bufferFrameCount: Int = 0
        private set

    override val backendLabel: String = "AudioTrack"
    override val detailLabel: String
        get() = "AudioTrack / LOW_LATENCY / " + (if (floatMode) "Float32" else "PCM16") +
            if (bitPerfectApplied) " / BIT_PERFECT適用" else ""

    /**
     * Output latency estimate in ms. AudioTrack's platform latency is not
     * exposed as a Kotlin property on all API levels, so this uses the
     * known buffer size (frames / rate), which is the dominant term for a
     * MODE_STREAM track.
     */
    override fun latencyMs(): Int = bufferMs()
    override fun bufferMs(): Int = if (sampleRate > 0) bufferFrameCount * 1000 / sampleRate else 0
    override fun bufferFrames(): Int = bufferFrameCount

    private val shapeErr = DoubleArray(2) // per-channel error-feedback state
    private var ditherState = 0x12345678
    private fun tpdf(): Double {
        // Cheap xorshift noise, two uniforms differenced = triangular PDF.
        ditherState = ditherState xor (ditherState shl 13)
        ditherState = ditherState xor (ditherState ushr 17)
        ditherState = ditherState xor (ditherState shl 5)
        val a = (ditherState and 0xFFFF) / 65535.0
        ditherState = ditherState xor (ditherState shl 13)
        ditherState = ditherState xor (ditherState ushr 17)
        ditherState = ditherState xor (ditherState shl 5)
        val b = (ditherState and 0xFFFF) / 65535.0
        return a - b // -1..1, one LSB scale applied by caller
    }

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
        val bufSize = minBuf * bufferMultiplier.coerceIn(1, 8)
        bufferSizeBytes = bufSize
        val bytesPerFrame = channels * if (useFloat) 4 else 2
        bufferFrameCount = if (bytesPerFrame > 0) bufSize / bytesPerFrame else 0
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            var trackFormat = AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build()
            // Android 14+ USB bit-perfect (official lossless USB path):
            // pick the device-supported BIT_PERFECT mixer attributes whose
            // format matches this track, register them as preferred for
            // (attrs, device), and build the track with exactly that format.
            if (bitPerfect && !useFloat && device != null &&
                Build.VERSION.SDK_INT >= 34 && context != null
            ) {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    val bp = am.getSupportedMixerAttributes(device)?.firstOrNull {
                        it != null && it.mixerBehavior == 1 && // 1 == BIT_PERFECT
                            it.format != null &&
                            it.format.encoding == AudioFormat.ENCODING_PCM_16BIT &&
                            it.format.sampleRate == sampleRate &&
                            it.format.channelMask == channelMask
                    }
                    if (bp != null) {
                        am.setPreferredMixerAttributes(attrs, device, bp)
                        trackFormat = bp.format
                        bpManager = am
                        bpDevice = device
                        bpAttrs = attrs
                        bitPerfectApplied = true
                    }
                } catch (e: Exception) { }
            }
            val builder = AudioTrack.Builder()
            builder
                .setAudioAttributes(attrs)
                .setAudioFormat(trackFormat)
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

    /** Audio session id (for the Visualizer), -1 when unavailable. */
    override fun audioSessionId(): Int = try { track?.audioSessionId ?: -1 } catch (e: Exception) { -1 }

    /** Playback tempo via AudioTrack PlaybackParams (1.0 = normal). */
    override fun setSpeed(speed: Float) {
        try {
            val t = track ?: return
            if (Build.VERSION.SDK_INT >= 23) {
                t.playbackParams = android.media.PlaybackParams().setSpeed(speed.coerceIn(0.25f, 4.0f))
            }
        } catch (e: Exception) { }
    }

    override fun play() { track?.play() }
    override fun pause() { try { track?.pause() } catch (e: Exception) { } }
    fun flush() { try { track?.flush() } catch (e: Exception) { } }

    /** Blocking write of interleaved float samples. Returns frames written. */
    override fun writeFloat(data: FloatArray, frames: Int): Int {
        val t = track ?: return -1
        if (actualFloatMode) {
            val written = t.write(data, 0, frames * channels, AudioTrack.WRITE_BLOCKING)
            return if (written > 0) written / channels else written
        }
        // float -> PCM16 conversion path (with TPDF dither when enabled)
        val shorts = ShortArray(frames * channels)
        for (i in 0 until frames * channels) {
            var v = DspMath.clamp(data[i].toDouble(), -1.0, 1.0)
            val ch = if (channels > 0) i % channels else 0
            when (ditherMode) {
                1 -> v += tpdf() / 32768.0
                2 -> v += shapeErr[ch] * 0.65 // first-order error feedback (noise shaping)
            }
            val q = (DspMath.clamp(v, -1.0, 1.0) * 32767.0).toInt()
            if (ditherMode == 2) shapeErr[ch] = v - q / 32767.0
            shorts[i] = q.toShort()
        }
        val written = t.write(shorts, 0, shorts.size, AudioTrack.WRITE_BLOCKING)
        return if (written > 0) written / channels else written
    }

    /** Blocking write of raw PCM16 bytes (bit-perfect bypass path). */
    override fun writePcm16(data: ByteArray): Int {
        val t = track ?: return -1
        return t.write(data, 0, data.size, AudioTrack.WRITE_BLOCKING)
    }

    override fun release() {
        try { track?.stop() } catch (e: Exception) { }
        try { track?.release() } catch (e: Exception) { }
        track = null
        if (bitPerfectApplied) {
            try {
                val am = bpManager; val dev = bpDevice; val at = bpAttrs
                if (am != null && dev != null && at != null) {
                    am.clearPreferredMixerAttributes(at, dev)
                }
            } catch (e: Exception) { }
            bitPerfectApplied = false
            bpManager = null; bpDevice = null; bpAttrs = null
        }
    }
}
