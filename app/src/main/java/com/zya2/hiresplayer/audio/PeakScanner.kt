package com.zya2.hiresplayer.audio

import android.content.Context
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Background full-file decode that reduces a track to ~240 peak values
 * for the waveform seekbar. Results are cached per URI for the session.
 * Decoding runs on a worker thread and never touches playback.
 */
object PeakScanner {
    private const val BUCKETS = 240
    private val cache = ConcurrentHashMap<String, FloatArray>()
    @Volatile private var generation = 0

    fun cached(uri: Uri): FloatArray? = cache[uri.toString()]

    /** Cancel interest in outstanding scans (their results are dropped). */
    fun invalidatePending() { generation++ }

    fun scan(context: Context, uri: Uri, onReady: (FloatArray) -> Unit) {
        val key = uri.toString()
        cache[key]?.let { onReady(it); return }
        val gen = generation
        val appCtx = context.applicationContext
        thread(name = "peak-scan", isDaemon = true) {
            try {
                val decoder = Decoder(appCtx)
                val info = decoder.open(uri)
                val totalFrames = if (info.durationUs > 0 && info.sampleRate > 0)
                    info.durationUs * info.sampleRate / 1_000_000 else 0
                val peaks = FloatArray(BUCKETS)
                if (totalFrames > 0) {
                    var framePos = 0L
                    val channels = info.channels.coerceAtLeast(1)
                    decoder.decodeLoop({ gen == generation }) { bytes, _ ->
                        val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frames = sb.limit() / channels
                        for (f in 0 until frames) {
                            var max = 0
                            for (c in 0 until channels) {
                                val v = kotlin.math.abs(sb.get(f * channels + c).toInt())
                                if (v > max) max = v
                            }
                            val bucket = ((framePos + f) * BUCKETS / totalFrames).toInt()
                            if (bucket in 0 until BUCKETS) {
                                val amp = max / 32768f
                                if (amp > peaks[bucket]) peaks[bucket] = amp
                            }
                        }
                        framePos += frames
                    }
                }
                decoder.release()
                // Normalise so the loudest bucket is full height.
                val maxPeak = peaks.maxOrNull() ?: 0f
                if (maxPeak > 0f) {
                    for (i in peaks.indices) peaks[i] = peaks[i] / maxPeak
                }
                if (gen == generation) {
                    cache[key] = peaks
                    onReady(peaks)
                }
            } catch (e: Exception) {
                // Waveform is decorative; failures just leave the placeholder.
            }
        }
    }
}
