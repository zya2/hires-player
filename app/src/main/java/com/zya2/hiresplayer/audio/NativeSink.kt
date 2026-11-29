package com.zya2.hiresplayer.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Kotlin side of the self-built native AAudio engine (see native_sink.cpp).
 *
 * The native stream runs a data callback that drains a lock-free ring
 * buffer; [writeFloat] blocks (with short sleeps) while the ring is full,
 * mirroring AudioTrack's WRITE_BLOCKING behaviour for the engine loop.
 */
class NativeSink(
    override val sampleRate: Int,
    override val channels: Int,
    floatMode: Boolean,
    exclusive: Boolean = true,
    /** Device frames-per-buffer (hardware burst); 0 = unknown. Used to
     *  retry for an MMAP EXCLUSIVE path with a burst-matched callback. */
    framesPerCallback: Int = 0
) : AudioSink {

    private var handle: Long = 0
    override var actualFloatMode: Boolean = floatMode
        private set
    val actualRate: Int
    val sharingExclusive: Boolean

    override val backendLabel: String = "AAudio (ネイティブ)"
    override val detailLabel: String
        get() {
            if (handle == 0L) return ""
            val sh = if (sharingExclusive) "EXCLUSIVE" else "SHARED"
            val fmt = if (actualFloatMode) "Float32" else "PCM16"
            val xr = try { nativeXRunCount(handle) } catch (e: Exception) { -1 }
            return "AAudio / $sh / $fmt" + if (xr > 0) " / xRun $xr" else ""
        }

    init {
        val capacityFrames = sampleRate * 2 // ~2 seconds of ring
        handle = nativeCreate(sampleRate, channels, exclusive, capacityFrames, floatMode, framesPerCallback)
        check(handle != 0L) { "AAudioストリームを開けませんでした (${sampleRate}Hz)" }
        actualFloatMode = try { nativeFormat(handle) == 1 } catch (e: Exception) { floatMode }
        actualRate = try { nativeActualRate(handle) } catch (e: Exception) { sampleRate }
        sharingExclusive = try { nativeSharingMode(handle) == 1 } catch (e: Exception) { false }
    }

    override fun play() { if (handle != 0L) nativeStart(handle) }
    override fun pause() { if (handle != 0L) try { nativePause(handle) } catch (e: Exception) { } }

    override fun writeFloat(data: FloatArray, frames: Int): Int {
        if (handle == 0L) return -1
        var written = 0
        var guard = 0
        while (written < frames) {
            if (try { !nativeAlive(handle) } catch (e: Exception) { true }) return -1
            val n = nativeWriteFloat(handle, data, written, frames - written)
            if (n < 0) return -1
            if (n == 0) {
                try { Thread.sleep(3) } catch (e: Exception) { }
                if (++guard > 2000) return written // ~6s stall: give up on this block
            } else {
                written += n
                guard = 0
            }
        }
        return written
    }

    override fun writePcm16(data: ByteArray): Int {
        // Lossless int16 -> float conversion into the ring. When the native
        // stream itself is PCM16 the callback converts back exactly.
        val frames = data.size / (2 * channels)
        if (frames <= 0) return 0
        val floats = FloatArray(frames * channels)
        val sb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until frames * channels) floats[i] = sb.get(i) / 32768f
        val w = writeFloat(floats, frames)
        return if (w > 0) w * 2 * channels else w
    }

    override fun latencyMs(): Int = bufferMs()

    override fun bufferMs(): Int {
        val f = bufferFrames()
        return if (sampleRate > 0) f * 1000 / sampleRate else 0
    }

    override fun bufferFrames(): Int =
        if (handle != 0L) try { nativeBufferFrames(handle) } catch (e: Exception) { 0 } else 0

    override fun setSpeed(speed: Float) {
        // AAudio has no PlaybackParams equivalent; tempo is unavailable on
        // the native driver (use the AudioTrack driver for tempo).
    }

    override fun audioSessionId(): Int =
        if (handle != 0L) try { nativeSessionId(handle) } catch (e: Exception) { -1 } else -1

    fun isAlive(): Boolean = handle != 0L && try { nativeAlive(handle) } catch (e: Exception) { false }

    override fun release() {
        val h = handle
        handle = 0
        if (h != 0L) try { nativeDestroy(h) } catch (e: Exception) { }
    }

    private external fun nativeCreate(sampleRate: Int, channels: Int, exclusive: Boolean, capacityFrames: Int, preferFloat: Boolean, framesPerCallback: Int): Long
    private external fun nativeWriteFloat(handle: Long, data: FloatArray, offset: Int, frames: Int): Int
    private external fun nativeStart(handle: Long)
    private external fun nativePause(handle: Long)
    private external fun nativeDestroy(handle: Long)
    private external fun nativeSharingMode(handle: Long): Int
    private external fun nativeFormat(handle: Long): Int
    private external fun nativeActualRate(handle: Long): Int
    private external fun nativeBufferFrames(handle: Long): Int
    private external fun nativeSessionId(handle: Long): Int
    private external fun nativeXRunCount(handle: Long): Int
    private external fun nativeAlive(handle: Long): Boolean

    companion object {
        @Volatile private var loaded = false
        @Volatile private var loadFailed = false

        fun isAvailable(): Boolean {
            if (loaded) return true
            if (loadFailed) return false
            return try {
                System.loadLibrary("native_sink")
                loaded = true
                true
            } catch (e: Throwable) {
                loadFailed = true
                false
            }
        }
    }
}
