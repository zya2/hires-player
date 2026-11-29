package com.zya2.hiresplayer.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Windowed-sinc (Blackman) resampler for interleaved float stereo.
 *
 * This is the quality-critical piece when the DAC cannot run at the source
 * rate (or when UPSAMPLE mode deliberately runs the DAC at its maximum rate,
 * which is how many cheap dongle DACs sound best: their internal SRC is
 * usually worse than a good software one).
 *
 * Deliberately simple and allocation-light: a streaming FIR with a fixed
 * 32-tap-per-phase kernel evaluated on the fly. Not as fast as a polyphase
 * table, but easily fast enough for 2ch at <=384kHz on a modern SoC, and
 * far easier to audit for correctness.
 */
class SincResampler(
    val inRate: Int,
    val outRate: Int,
    private val channels: Int = 2,
    private val halfTaps: Int = 16,
    /** Transition cutoff as a fraction of Nyquist, 0.90..0.99 (Poweramp default 97%). */
    val cutoffPercent: Double = 0.97
) {
    private val ratio = outRate.toDouble() / inRate.toDouble()
    private val baseCutoff = if (ratio >= 1.0) 0.5 else 0.5 * ratio // in cycles / in-sample
    private val cutoff = baseCutoff * cutoffPercent.coerceIn(0.80, 0.99)
    // Ring history of input frames, enough for 2*halfTaps taps.
    private val histFrames = halfTaps * 2 + 2
    private val hist = FloatArray(histFrames * channels)
    private var histWrite = 0
    private var histFilled = 0
    private var outPos = 0.0 // position in input-frame coordinates of next output frame
    private var inCount = 0L

    fun reset() {
        hist.fill(0f); histWrite = 0; histFilled = 0; outPos = 0.0; inCount = 0
    }

    private fun histFrame(frameIdx: Long, ch: Int): Double {
        val rel = (inCount - 1 - frameIdx).toInt()
        if (rel < 0 || rel >= histFilled) return 0.0
        var slot = histWrite - 1 - rel
        slot %= histFrames; if (slot < 0) slot += histFrames
        return hist[slot * channels + ch].toDouble()
    }

    /**
     * Feed [frames] input frames; returns interleaved float output whose
     * length is a multiple of [channels]. Caller owns the returned array.
     */
    fun process(input: FloatArray, frames: Int): FloatArray {
        val out = ArrayList<Float>(frames * 2)
        for (f in 0 until frames) {
            // push one input frame
            for (c in 0 until channels) hist[histWrite * channels + c] = input[f * channels + c]
            histWrite = (histWrite + 1) % histFrames
            if (histFilled < histFrames) histFilled++
            inCount++
            // emit every output frame whose centre is <= latest input frame
            while (outPos <= (inCount - 1).toDouble()) {
                for (c in 0 until channels) out.add(kernelAt(outPos, c).toFloat())
                outPos += 1.0 / ratio
            }
        }
        val arr = FloatArray(out.size)
        for (i in out.indices) arr[i] = out[i]
        return arr
    }

    private fun kernelAt(pos: Double, ch: Int): Double {
        val centre = floor(pos).toLong()
        var sum = 0.0
        var wsum = 0.0
        for (k in -halfTaps + 1..halfTaps) {
            val idx = centre + k
            if (idx < 0) continue
            val t = pos - idx.toDouble()
            val x = 2.0 * cutoff * t
            val sinc = if (kotlin.math.abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
            val u = (k.toDouble() + (pos - centre)) / (2.0 * halfTaps) + 0.5
            val win = 0.42 - 0.5 * cos(2.0 * PI * u) + 0.08 * cos(4.0 * PI * u) // Blackman
            val w = sinc * win * (2.0 * cutoff)
            sum += histFrame(idx, ch) * w
            wsum += w
        }
        return if (wsum != 0.0) sum else 0.0
    }
}
