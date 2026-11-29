package com.zya2.hiresplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Tiny FFT bar visualizer fed from android.media.audiofx.Visualizer.
 * Magnitudes arrive as raw FFT bytes (real/imag pairs); we show ~28 bars
 * with a simple peak-decay so it does not jitter wildly.
 */
class SpectrumView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint().apply {
        color = Color.parseColor("#FF9E57")
        style = Paint.Style.FILL
    }
    private val bars = 28
    private val levels = FloatArray(bars)

    fun setFft(fft: ByteArray) {
        // fft[0]=DC, fft[1]=Nyquist, then real/imag pairs per bin.
        val binCount = fft.size / 2
        if (binCount < 2) return
        for (b in 0 until bars) {
            // Log-spaced bin grouping feels more musical.
            val frac = b.toDouble() / bars
            val bin = (1 + (Math.pow(binCount - 1.0, frac) - 1)).toInt().coerceIn(1, binCount - 1)
            val re = fft[bin * 2].toDouble()
            val im = fft[bin * 2 + 1].toDouble()
            val mag = sqrt(re * re + im * im) / 128.0
            val db = (20 * log10(mag + 1e-6) + 60) / 60.0 // ~ -60..0 dB -> 0..1
            val v = db.coerceIn(0.0, 1.0).toFloat()
            levels[b] = maxOf(v, levels[b] * 0.82f)
        }
        postInvalidate()
    }

    fun clearLevels() {
        levels.fill(0f)
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val gap = 3f
        val barW = (w - gap * (bars - 1)) / bars
        for (b in 0 until bars) {
            val bh = min(h, levels[b] * h)
            val left = b * (barW + gap)
            canvas.drawRect(left, h - bh, left + barW, h, paint)
        }
    }
}
