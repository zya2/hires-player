package com.zya2.hiresplayer.audio

import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * RBJ Audio EQ Cookbook peaking filter, Direct Form I, stereo.
 * Coefficients are recomputed only when gain / rate changes.
 */
class PeakingBiquad(sampleRate: Int, freqHz: Double, q: Double, gainDb: Double) {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    // state per channel (0=L, 1=R)
    private val x1 = DoubleArray(2)
    private val x2 = DoubleArray(2)
    private val y1 = DoubleArray(2)
    private val y2 = DoubleArray(2)

    init {
        set(sampleRate, freqHz, q, gainDb)
    }

    fun set(sampleRate: Int, freqHz: Double, q: Double, gainDb: Double) {
        if (gainDb == 0.0 || sampleRate <= 0) {
            b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
            return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * freqHz / sampleRate.toDouble()
        val alpha = sin(w0) / (2.0 * q)
        val cw = cos(w0)
        val a0 = 1.0 + alpha / a
        b0 = (1.0 + alpha * a) / a0
        b1 = (-2.0 * cw) / a0
        b2 = (1.0 - alpha * a) / a0
        a1 = (-2.0 * cw) / a0
        a2 = (1.0 - alpha / a) / a0
    }

    fun reset() {
        x1.fill(0.0); x2.fill(0.0); y1.fill(0.0); y2.fill(0.0)
    }

    fun process(ch: Int, x: Double): Double {
        val y = b0 * x + b1 * x1[ch] + b2 * x2[ch] - a1 * y1[ch] - a2 * y2[ch]
        x2[ch] = x1[ch]; x1[ch] = x
        y2[ch] = y1[ch]; y1[ch] = y
        return y
    }
}

/**
 * RBJ low / high shelf filter (tone controls), Direct Form I, stereo.
 * Poweramp-style tone: Bass 90 Hz Q~0.8, Treble 10 kHz Q~0.6 — the Q here
 * is folded into the shelf slope so the transition width feels similar.
 */
class ShelfBiquad(sampleRate: Int, freqHz: Double, q: Double, gainDb: Double, val lowShelf: Boolean) {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0
    private var a1 = 0.0; private var a2 = 0.0
    private val x1 = DoubleArray(2); private val x2 = DoubleArray(2)
    private val y1 = DoubleArray(2); private val y2 = DoubleArray(2)

    init { set(sampleRate, freqHz, q, gainDb) }

    fun set(sampleRate: Int, freqHz: Double, q: Double, gainDb: Double) {
        if (gainDb == 0.0 || sampleRate <= 0) {
            b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
            return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * freqHz / sampleRate.toDouble()
        val cw = cos(w0)
        // Shelf slope from Q: S = 1/Q^2 clamped to a sane range.
        val s = (1.0 / (q * q)).coerceIn(0.3, 3.0)
        val alpha = sin(w0) / 2.0 * sqrt((a + 1.0 / a) * (1.0 / s - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        if (lowShelf) {
            val a0 = (a + 1) - (a - 1) * cw + twoSqrtAAlpha
            b0 = a * ((a + 1) - (a - 1) * cw + twoSqrtAAlpha) / a0
            b1 = 2 * a * ((a - 1) - (a + 1) * cw) / a0
            b2 = a * ((a + 1) - (a - 1) * cw - twoSqrtAAlpha) / a0
            a1 = 2 * ((a - 1) - (a + 1) * cw) / a0
            a2 = ((a + 1) - (a - 1) * cw - twoSqrtAAlpha) / a0
        } else {
            val a0 = (a + 1) + (a - 1) * cw + twoSqrtAAlpha
            b0 = a * ((a + 1) + (a - 1) * cw + twoSqrtAAlpha) / a0
            b1 = -2 * a * ((a - 1) + (a + 1) * cw) / a0
            b2 = a * ((a + 1) + (a - 1) * cw - twoSqrtAAlpha) / a0
            a1 = -2 * ((a - 1) + (a + 1) * cw) / a0
            a2 = ((a + 1) + (a - 1) * cw - twoSqrtAAlpha) / a0
        }
    }

    fun reset() { x1.fill(0.0); x2.fill(0.0); y1.fill(0.0); y2.fill(0.0) }

    fun process(ch: Int, x: Double): Double {
        val y = b0 * x + b1 * x1[ch] + b2 * x2[ch] - a1 * y1[ch] - a2 * y2[ch]
        x2[ch] = x1[ch]; x1[ch] = x
        y2[ch] = y1[ch]; y1[ch] = y
        return y
    }
}
object DspMath {
    fun dbToGain(db: Double): Double = 10.0.pow(db / 20.0)
    fun softClip(x: Double): Double {
        // tanh-like rational soft clipper; |x|<=1 stays close to linear.
        return x / (1.0 + kotlin.math.abs(x) * 0.35)
    }
    fun clamp(x: Double, lo: Double, hi: Double): Double =
        if (x < lo) lo else if (x > hi) hi else x
    fun sqrtSafe(x: Double): Double = sqrt(if (x < 0.0) 0.0 else x)
}
