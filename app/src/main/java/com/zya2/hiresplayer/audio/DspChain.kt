package com.zya2.hiresplayer.audio

/**
 * Stereo float DSP chain: preamp -> 10-band peaking EQ -> crossfeed -> limiter.
 *
 * Everything runs in Double internally and is written back as Float.
 * When [bypass] is true the chain is a pure pass-through (the engine also
 * takes a separate 16-bit direct path in that case, see PlayerEngine).
 */
class DspChain(sampleRate: Int) {
    companion object {
        val BAND_FREQS = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
        private const val BAND_Q = 1.41
    }

    var bypass: Boolean = false
    var crossfeed: Boolean = false
    var limiter: Boolean = true
    var preampDb: Double = 0.0

    private var rate: Int = sampleRate
    private val gainsDb = DoubleArray(BAND_FREQS.size)
    private var filters: Array<PeakingBiquad> = makeFilters(sampleRate)

    private fun makeFilters(sr: Int): Array<PeakingBiquad> =
        Array(BAND_FREQS.size) { i -> PeakingBiquad(sr, BAND_FREQS[i], BAND_Q, gainsDb[i]) }

    fun setSampleRate(sr: Int) {
        if (sr == rate) return
        rate = sr
        filters = makeFilters(sr)
    }

    fun setBandGain(band: Int, db: Double) {
        if (band !in gainsDb.indices) return
        gainsDb[band] = db
        filters[band].set(rate, BAND_FREQS[band], BAND_Q, db)
    }

    fun getBandGain(band: Int): Double = gainsDb[band]

    fun reset() {
        for (f in filters) f.reset()
        cfLowL = 0.0; cfLowR = 0.0
    }

    // crossfeed state: one-pole lowpass of the opposite channel (Bauer-style, simplified)
    private var cfLowL = 0.0
    private var cfLowR = 0.0

    /** Process interleaved stereo float in place. [frames] frames in [buf]. */
    fun process(buf: FloatArray, frames: Int) {
        if (bypass) return
        val pre = DspMath.dbToGain(preampDb)
        val anyEq = gainsDb.any { it != 0.0 }
        // Crossfeed coefficient: ~700 Hz one-pole at current rate.
        val cfA = if (rate > 0) (2.0 * Math.PI * 700.0 / rate).coerceIn(0.0, 1.0) else 0.1
        val cfMix = 0.22 // amount of lowpassed opposite channel mixed in
        for (f in 0 until frames) {
            var l = buf[f * 2].toDouble() * pre
            var r = buf[f * 2 + 1].toDouble() * pre
            if (anyEq) {
                for (flt in filters) {
                    l = flt.process(0, l)
                    r = flt.process(1, r)
                }
            }
            if (crossfeed) {
                cfLowL += cfA * (l - cfLowL)
                cfLowR += cfA * (r - cfLowR)
                val nl = l + cfMix * cfLowR
                val nr = r + cfMix * cfLowL
                l = nl; r = nr
            }
            if (limiter) {
                // Soft-knee: only touch peaks above -1 dBFS-ish, hard ceiling at 0 dBFS.
                if (l > 0.89 || l < -0.89) l = DspMath.softClip(l * 1.12) * 0.89
                if (r > 0.89 || r < -0.89) r = DspMath.softClip(r * 1.12) * 0.89
                l = DspMath.clamp(l, -1.0, 1.0)
                r = DspMath.clamp(r, -1.0, 1.0)
            }
            buf[f * 2] = l.toFloat()
            buf[f * 2 + 1] = r.toFloat()
        }
    }
}
