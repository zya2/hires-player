package com.zya2.hiresplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Poweramp-style waveform ("wave") seekbar: vertical peak bars, the
 * played portion in the accent colour, tap/drag to seek.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var peaks: FloatArray = FloatArray(0)
        set(value) {
            field = value
            invalidate()
        }
    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }
    var onSeek: ((Float) -> Unit)? = null

    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF9E57") }
    private val restPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4A4A52") }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2A30") }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val mid = h / 2f
        if (peaks.isEmpty()) {
            // Placeholder line until the scan finishes.
            canvas.drawRect(0f, mid - 1f, w, mid + 1f, emptyPaint)
            return
        }
        val barW = 3f
        val gap = 2f
        val step = barW + gap
        val count = (w / step).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val srcIdx = (i.toFloat() / count * peaks.size).toInt().coerceIn(0, peaks.size - 1)
            val amp = peaks[srcIdx].coerceIn(0.02f, 1f)
            val half = amp * (h / 2f - 2f)
            val x = i * step
            val paint = if (i.toFloat() / count <= progress) playedPaint else restPaint
            canvas.drawRect(x, mid - half, x + barW, mid + half, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val frac = (event.x / width).coerceIn(0f, 1f)
                progress = frac
                onSeek?.invoke(frac)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP -> performClick()
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
