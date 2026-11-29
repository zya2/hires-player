package com.zya2.hiresplayer.audio

/**
 * Stereo float DSP chain:
 *   preamp -> tone (bass/treble shelves) -> 10-band peaking EQ
 *          -> crossfeed -> balance -> fade -> limiter.
 *
 * Internal processing is Double, written back as Float (Poweramp shows
 * this as "Float64/Float32"). When [bypass] is true the chain is a pure
 * pass-through (the engine also takes a separate 16-bit direct path in
 * that case, see PlayerEngine).
 */
class DspChain(sampleRate: Int) {
    companion object {
        val BAND_FREQS = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
        const val BAND_Q = 1.50
        const val BASS_FREQ = 90.0
        const val BASS_Q = 0.80
        const val TREBLE_FREQ = 10000.0
        const val TREBLE_Q = 0.60
    }

    var bypass: Boolean = false
    var crossfeed: Boolean = false
    var limiter: Boolean = true
    var preampDb: Double = 0.0

    /** In-app volume 0..1 (DVC-style: applied in DSP, independent of the system volume). */
    @Volatile var volumeGain: Double = 1.0

    /** ReplayGain value (dB) of the current track, set by PlayerEngine from tags. */
    @Volatile var replayGainDb: Double = 0.0
    /** Whether ReplayGain is applied at all. */
    @Volatile var replayGainEnabled: Boolean = false

    /** Stereo expansion 0..1: boosts the side (difference) signal. */
    @Volatile var stereoExpand: Double = 0.0

    /** Reverb preset: 0 = off, 1 = room, 2 = hall. */
    @Volatile var reverbPreset: Int = 0
    private val reverb = Reverb()

    /** Copy all user settings (not filter state) from another chain. */
    fun copySettingsFrom(o: DspChain) {
        bypass = o.bypass; crossfeed = o.crossfeed; limiter = o.limiter
        preampDb = o.preampDb; volumeGain = o.volumeGain
        replayGainDb = o.replayGainDb; replayGainEnabled = o.replayGainEnabled
        stereoExpand = o.stereoExpand; reverbPreset = o.reverbPreset
        balancePercent = o.balancePercent
        for (i in gainsDb.indices) setBandGain(i, o.getBandGain(i))
        bassDb = o.bassDb; trebleDb = o.trebleDb
    }

    /** -100 (full left) .. 0 (centre) .. +100 (full right), in percent. */
    var balancePercent: Int = 0

    // Filters/shelves are declared before bassDb/trebleDb on purpose: the
    // tone setters below touch them, so they must exist first.
    private var rate: Int = sampleRate
    private val gainsDb = DoubleArray(BAND_FREQS.size)
    private var filters: Array<PeakingBiquad> = makeFilters(sampleRate)
    private var bassShelf = ShelfBiquad(sampleRate, BASS_FREQ, BASS_Q, 0.0, true)
    private var trebleShelf = ShelfBiquad(sampleRate, TREBLE_FREQ, TREBLE_Q, 0.0, false)

    var bassDb: Double = 0.0
        set(value) { field = value; bassShelf.set(rate, BASS_FREQ, BASS_Q, value) }
    var trebleDb: Double = 0.0
        set(value) { field = value; trebleShelf.set(rate, TREBLE_FREQ, TREBLE_Q, value) }

    /** Track fade envelope gain 0..1, driven by PlayerEngine (fade in/out). */
    @Volatile var fadeGain: Double = 1.0

    private fun makeFilters(sr: Int): Array<PeakingBiquad> =
        Array(BAND_FREQS.size) { i -> PeakingBiquad(sr, BAND_FREQS[i], BAND_Q, gainsDb[i]) }

    fun setSampleRate(sr: Int) {
        reverb.setSampleRate(sr)
        if (sr == rate) return
        rate = sr
        filters = makeFilters(sr)
        bassShelf = ShelfBiquad(sr, BASS_FREQ, BASS_Q, bassDb, true)
        trebleShelf = ShelfBiquad(sr, TREBLE_FREQ, TREBLE_Q, trebleDb, false)
    }

    fun setBandGain(band: Int, db: Double) {
        if (band !in gainsDb.indices) return
        gainsDb[band] = db
        filters[band].set(rate, BAND_FREQS[band], BAND_Q, db)
    }

    fun getBandGain(band: Int): Double = gainsDb[band]
    fun anyEqActive(): Boolean = gainsDb.any { it != 0.0 }
    fun anyToneActive(): Boolean = bassDb != 0.0 || trebleDb != 0.0

    private var curFade = 1.0

    fun reset() {
        for (f in filters) f.reset()
        bassShelf.reset(); trebleShelf.reset()
        reverb.reset()
        cfLowL = 0.0; cfLowR = 0.0
        curFade = fadeGain
    }

    // crossfeed state: one-pole lowpass of the opposite channel (Bauer-style, simplified)
    private var cfLowL = 0.0
    private var cfLowR = 0.0

    /** Process interleaved stereo float in place. [frames] frames in [buf]. */
    fun process(buf: FloatArray, frames: Int) {
        if (bypass) return
        val rg = if (replayGainEnabled) replayGainDb else 0.0
        val pre = DspMath.dbToGain(preampDb + rg) * volumeGain
        val expand = stereoExpand.coerceIn(0.0, 1.0)
        val reverbOn = reverbPreset in 1..2
        val anyEq = anyEqActive()
        val anyTone = anyToneActive()
        // Balance: constant-power-ish taper (simple linear attenuation).
        val bal = balancePercent.coerceIn(-100, 100) / 100.0
        val gainL = if (bal > 0) 1.0 - bal * 0.7 else 1.0
        val gainR = if (bal < 0) 1.0 + bal * 0.7 else 1.0
        val fadeTarget = fadeGain
        val fadeStep = if (rate > 0) 1.0 / (rate * 0.05) else 0.02 // ~50ms smoothing
        // Crossfeed coefficient: ~700 Hz one-pole at current rate.
        val cfA = if (rate > 0) (2.0 * Math.PI * 700.0 / rate).coerceIn(0.0, 1.0) else 0.1
        val cfMix = 0.22 // amount of lowpassed opposite channel mixed in
        for (f in 0 until frames) {
            var l = buf[f * 2].toDouble() * pre
            var r = buf[f * 2 + 1].toDouble() * pre
            if (anyTone) {
                l = bassShelf.process(0, l); r = bassShelf.process(1, r)
                l = trebleShelf.process(0, l); r = trebleShelf.process(1, r)
            }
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
            if (expand > 0.0) {
                val mid = (l + r) * 0.5
                val sideL = (l - r) * 0.5 * (1.0 + expand)
                val sideR = (r - l) * 0.5 * (1.0 + expand)
                l = mid + sideL
                r = mid + sideR
            }
            if (reverbOn) {
                val wet = reverb.process(l, r, reverbPreset)
                l = wet[0]; r = wet[1]
            }
            if (curFade < fadeTarget) curFade = kotlin.math.min(fadeTarget, curFade + fadeStep)
            else if (curFade > fadeTarget) curFade = kotlin.math.max(fadeTarget, curFade - fadeStep)
            l *= gainL * curFade
            r *= gainR * curFade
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

    /** DSP activity score (0..100, indicative): how much processing is engaged. */
    fun dspScore(): Int {
        if (bypass) return 0
        var s = 0
        if (anyEqActive()) s += 35
        if (anyToneActive()) s += 20
        if (crossfeed) s += 15
        if (stereoExpand > 0.0) s += 10
        if (reverbPreset > 0) s += 10
        if (limiter) s += 15
        if (preampDb != 0.0) s += 10
        if (balancePercent != 0) s += 5
        return s.coerceIn(0, 100)
    }
}

/**
 * Small Schroeder-style reverb: 4 parallel feedback comb filters into
 * 2 series allpass filters, per channel. Presets differ in feedback
 * (decay) and wet mix. Delays are scaled to the sample rate.
 */
class Reverb {
    private var rate = 44100
    private val combDelays = intArrayOf(1116, 1188, 1277, 1356)
    private val apDelays = intArrayOf(556, 225)
    private var combsL: Array<DoubleArray> = emptyArray()
    private var combsR: Array<DoubleArray> = emptyArray()
    private var apsL: Array<DoubleArray> = emptyArray()
    private var apsR: Array<DoubleArray> = emptyArray()
    private val combIdx = IntArray(4)
    private val apIdx = IntArray(2)

    init { setSampleRate(44100) }

    fun setSampleRate(sr: Int) {
        if (sr <= 0) return
        rate = sr
        val scale = sr / 44100.0
        combsL = Array(4) { DoubleArray((combDelays[it] * scale).toInt().coerceAtLeast(1)) }
        combsR = Array(4) { DoubleArray((combDelays[it] * scale).toInt().coerceAtLeast(1)) }
        apsL = Array(2) { DoubleArray((apDelays[it] * scale).toInt().coerceAtLeast(1)) }
        apsR = Array(2) { DoubleArray((apDelays[it] * scale).toInt().coerceAtLeast(1)) }
    }

    fun reset() {
        for (a in combsL) a.fill(0.0)
        for (a in combsR) a.fill(0.0)
        for (a in apsL) a.fill(0.0)
        for (a in apsR) a.fill(0.0)
    }

    private fun comb(buf: DoubleArray, idx: Int, input: Double, feedback: Double, dampState: DoubleArray, ch: Int): Double {
        val out = buf[idx]
        // one-pole lowpass in the feedback path (damping)
        dampState[ch] += 0.3 * (out - dampState[ch])
        buf[idx] = input + dampState[ch] * feedback
        return out
    }

    private val dampL = DoubleArray(4)
    private val dampR = DoubleArray(4)

    private fun allpass(buf: DoubleArray, idx: Int, input: Double, gain: Double): Double {
        val buffered = buf[idx]
        val out = -gain * input + buffered
        buf[idx] = input + gain * out
        return out
    }

    /** Process one stereo frame; returns [l, r] with dry+wet mixed. */
    fun process(lIn: Double, rIn: Double, preset: Int): DoubleArray {
        val feedback = if (preset == 2) 0.84 else 0.78
        val wet = if (preset == 2) 0.33 else 0.22
        var l = 0.0
        var r = 0.0
        for (i in 0 until 4) {
            combIdx[i] = (combIdx[i] + 1) % combsL[i].size
            l += comb(combsL[i], combIdx[i], lIn, feedback, dampL, i)
            r += comb(combsR[i], combIdx[i], rIn, feedback, dampR, i)
        }
        l *= 0.25; r *= 0.25
        for (i in 0 until 2) {
            apIdx[i] = (apIdx[i] + 1) % apsL[i].size
            l = allpass(apsL[i], apIdx[i], l, 0.5)
            r = allpass(apsR[i], apIdx[i], r, 0.5)
        }
        return doubleArrayOf(lIn + l * wet, rIn + r * wet)
    }
}
