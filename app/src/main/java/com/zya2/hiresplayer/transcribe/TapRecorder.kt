package com.zya2.hiresplayer.transcribe

import java.io.File

/**
 * Transcription tap: receives decoded stereo float PCM (pre-DSP, straight
 * after decode, exactly as the design specifies), downmixes to mono,
 * downsamples to 16kHz with a simple averaging anti-alias filter, and
 * writes a 16-bit WAV file.
 *
 * The tap never blocks the playback thread: samples go into a bounded
 * SPSC ring buffer and a writer thread drains it. If the writer falls
 * behind, tap samples are dropped (and counted) instead of stalling audio.
 */
class TapRecorder(private val outFile: File) {

    companion object {
        const val TAP_RATE = 16000
        private const val RING_FRAMES = 1 shl 16 // ~4s at 16kHz after downsample, mono float
    }

    private val ring = FloatArray(RING_FRAMES)
    @Volatile private var writeIdx = 0L
    @Volatile private var readIdx = 0L
    @Volatile var droppedSamples: Long = 0
        private set
    @Volatile private var running = false
    private var writerThread: Thread? = null
    private var wav: WavWriter? = null

    // downsample state
    private var inRate = 44100
    private var accum = 0.0
    private var accumCount = 0
    private var step = 1.0

    fun start(sourceRate: Int) {
        inRate = sourceRate
        step = sourceRate.toDouble() / TAP_RATE.toDouble()
        accum = 0.0; accumCount = 0
        writeIdx = 0; readIdx = 0; droppedSamples = 0
        wav = WavWriter(outFile, TAP_RATE, 1)
        running = true
        writerThread = Thread({ writerLoop() }, "tap-writer").apply { start() }
    }

    /** Called from the playback thread. [data] is interleaved stereo float. */
    fun feed(data: FloatArray, frames: Int) {
        if (!running) return
        for (f in 0 until frames) {
            val mono = (data[f * 2] + data[f * 2 + 1]) * 0.5f
            accum += mono
            accumCount++
            // Averaging decimation: emit one output sample per `step` inputs.
            if (accumCount >= step) {
                val v = (accum / accumCount).toFloat()
                accum = 0.0; accumCount = 0
                push(v)
            }
        }
    }

    private fun push(v: Float) {
        val w = writeIdx
        if (w - readIdx >= RING_FRAMES) {
            droppedSamples++
            return
        }
        ring[(w % RING_FRAMES).toInt()] = v
        writeIdx = w + 1
    }

    private fun writerLoop() {
        val chunk = FloatArray(4096)
        while (running || readIdx < writeIdx) {
            var n = 0
            while (readIdx < writeIdx && n < chunk.size) {
                chunk[n++] = ring[(readIdx % RING_FRAMES).toInt()]
                readIdx++
            }
            if (n > 0) {
                try { wav?.writeFloatAsPcm16(chunk, n) } catch (e: Exception) { }
            } else {
                try { Thread.sleep(10) } catch (e: InterruptedException) { }
            }
        }
    }

    /** Stop tapping and finalise the WAV. Returns the file. */
    fun stop(): File {
        running = false
        try { writerThread?.join(2000) } catch (e: Exception) { }
        writerThread = null
        try { wav?.close() } catch (e: Exception) { }
        wav = null
        return outFile
    }
}
