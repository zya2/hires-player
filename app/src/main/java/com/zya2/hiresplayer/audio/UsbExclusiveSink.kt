package com.zya2.hiresplayer.audio

import android.content.Context
import com.decent.usbaudio.UsbAudioDevice
import com.decent.usbaudio.UsbAudioDeviceInfo
import com.decent.usbaudio.UsbAudioStream

/**
 * USB exclusive output sink backed by the decent-usb-audio-driver (MIT,
 * see THIRD_PARTY_NOTICES.md). Talks to a UAC2 DAC directly over usbdevfs
 * isochronous transfers, bypassing AudioFlinger / AudioTrack / AAudio and
 * the kernel snd-usb-audio driver entirely: no resampling, no float mixer,
 * no system volume in the path.
 *
 * The stream runs at the source sample rate (the DAC clock is set per
 * track via UAC2 SET_CUR), so the engine never resamples for this sink.
 * Construction throws on any failure (no device, no permission, open or
 * start failure, sample-rate readback mismatch) and the engine falls back
 * to the AudioTrack sink. On failure the USB device is always handed back
 * to the OS so the fallback route can use it.
 *
 * v0.7.1 safety fixes (a TTGK-module dongle, VID 0x3302, produced loud
 * noise on v0.7.0):
 * - Pick the alt setting that matches 16-bit PCM instead of the DAC's
 *   highest bit depth: the "best" alt on such modules can be a DSD raw
 *   alt, and PCM sent into a DSD alt is pure noise.
 * (A USB port reset was tried in v0.7.1 and removed in v0.7.3: after a
 * port reset the device re-enumerates, the stale UsbDevice handle can no
 * longer be opened, and the reopen failed on the real device.)
 * - Read the sample rate back (GET_CUR) after SET_CUR and abort instead
 *   of playing when it does not match.
 *
 * USB permission must have been granted beforehand (MainActivity requests
 * it when the user picks this driver); opening here is synchronous.
 */
class UsbExclusiveSink(
    context: Context,
    override val sampleRate: Int,
    override val channels: Int = 2
) : AudioSink {

    private val manager: UsbAudioDevice = UsbAudioDevice.getInstance(context)
    private var stream: UsbAudioStream? = null
    private var baseLog: String = ""
    private val deviceName: String
    private val bitDepth: Int
    private val vidPid: String

    override val actualFloatMode: Boolean = false
    override val backendLabel: String = "USB排他 (UAC2ドライバー)"
    override val detailLabel: String
        get() = "usbdevfs直接転送 / $deviceName / ${bitDepth}bit / $vidPid"

    init {
        val log = StringBuilder()
        var info: UsbAudioDeviceInfo? = null
        try {
            val device = manager.findUsbAudioDevice()
                ?: throw IllegalStateException("USBオーディオデバイスが見つかりません")
            vidPid = "VID %04X / PID %04X".format(device.vendorId, device.productId)
            log.append("${device.productName} ($vidPid)\n")
            val perm = manager.hasPermission(device)
            log.append("USB許可: ${if (perm) "あり" else "なし"}\n")
            check(perm) { "USB許可がありません" }
            info = manager.openDevice(device)
                ?: throw IllegalStateException("USBデバイスを開けませんでした")

            // Alt setting matched to 16-bit PCM (never the DSD/highest alt).
            val (alt, parsedBits) = manager.findAltSettingForBitDepth(16)
            // Never hand the native layer a bit depth it cannot convert:
            // its switch silently drops every buffer for unknown depths,
            // which made playback race through tracks with no sound.
            var bits = parsedBits
            if (bits != 16 && bits != 24 && bits != 32) {
                log.append("ビット深度パース値 ${parsedBits} は不正なため16に補正\n")
                bits = 16
            }
            bitDepth = bits
            deviceName = info.deviceName
            val uac1 = info.clockSourceId == -1
            log.append("alt=${alt} (${bits}bit, DAC最良=${info.bestAltSetting}/${info.bestBitDepth}bit), clockSource=0x${info.clockSourceId.toString(16)}${if (uac1) ", UAC1推定" else ""}\n")

            var s = newStream(info, bits)
            if (!s.isReady) {
                s.release()
                throw IllegalStateException("USBストリームを作成できませんでした")
            }
            // xHCI-verified transition sequence (from the driver's own
            // analysis): setAlt(0) frees old ISO rings -> SET_CUR rate ->
            // verify -> setAlt(0) again -> setAlt(N) allocates new rings ->
            // PLL lock wait -> start.
            if (!manager.setAltSetting(0)) {
                s.release()
                manager.closeDevice()
                info = manager.openDevice(device)
                    ?: throw IllegalStateException("USBデバイスを再オープンできませんでした")
                s = newStream(info, bits)
                if (!s.isReady) {
                    s.release()
                    throw IllegalStateException("USBストリームを再作成できませんでした")
                }
                manager.setAltSetting(0)
            }
            // UAC1 devices (no clock-source entity) take the rate on the
            // endpoint; UAC2 devices take it on the clock entity.
            val setRateOk: Boolean
            val actualRate: Int
            if (uac1) {
                setRateOk = manager.setSampleRateUac1(sampleRate, info.endpointOutAddress)
                actualRate = manager.readSampleRateUac1(info.endpointOutAddress)
                log.append("UAC1 endpoint SET_CUR ${sampleRate}Hz: ${if (setRateOk) "成功" else "失敗"}, GET_CUR: ${actualRate}Hz\n")
            } else {
                setRateOk = manager.setSampleRate(sampleRate)
                actualRate = manager.readSampleRate()
                log.append("SET_CUR ${sampleRate}Hz: ${if (setRateOk) "成功" else "失敗"}, GET_CUR: ${actualRate}Hz\n")
            }
            // Verify the DAC actually accepted the rate; playing into a
            // mismatched clock is noise, so abort to the fallback instead.
            if (actualRate > 0 && actualRate != sampleRate) {
                s.release()
                throw IllegalStateException("サンプレート不一致 (要求 $sampleRate / 実際 $actualRate)")
            }
            val clockValid = if (uac1) false else manager.readClockValid()
            manager.setAltSetting(0)
            val altOk = manager.setAltSetting(alt)
            log.append("CLOCK_VALID: $clockValid, setAlt($alt): $altOk\n")
            Thread.sleep(100)
            if (uac1) s.setFullSpeedHint(true)
            if (!s.start()) {
                s.release()
                throw IllegalStateException("USBストリームを開始できませんでした")
            }
            stream = s
            try { log.append("転送診断: ${s.diagInfo()}\n") } catch (e: Exception) { }
            log.append("開始: 成功")
            baseLog = log.toString()
            lastAttemptLog = baseLog
        } catch (e: Exception) {
            log.append("開始: 失敗 — ${e.message}")
            lastAttemptLog = log.toString()
            // Always hand the device back to the OS on failure.
            try { manager.closeDevice() } catch (ignored: Exception) { }
            throw e
        }
    }

    private fun newStream(info: UsbAudioDeviceInfo, bits: Int): UsbAudioStream =
        UsbAudioStream(
            fd = info.fd,
            interfaceId = info.interfaceId,
            endpointOut = info.endpointOutAddress,
            endpointFeedback = info.endpointFeedbackAddress,
            sampleRate = sampleRate,
            channelCount = channels,
            bitDepth = bits,
            maxPacketSize = info.maxPacketSize
        )

    override fun play() { /* stream runs continuously once started */ }

    override fun pause() { /* engine simply stops writing */ }

    override fun writeFloat(data: FloatArray, frames: Int): Int {
        val s = stream ?: return -1
        val n = frames * channels
        s.write(if (data.size == n) data else data.copyOf(n))
        return frames
    }

    override fun writePcm16(data: ByteArray): Int {
        val s = stream ?: return -1
        s.writeRaw(data, 2) // C.ENCODING_PCM_16BIT
        return data.size / (2 * channels)
    }

    override fun release() {
        try { stream?.stop() } catch (e: Exception) { }
        try { stream?.drainUrbs() } catch (e: Exception) { }
        try { stream?.release() } catch (e: Exception) { }
        stream = null
        try { manager.closeDevice() } catch (e: Exception) { }
    }

    // The driver pipeline holds ~80 URBs of 1ms each.
    override fun latencyMs(): Int = 80
    override fun bufferMs(): Int = 80
    override fun bufferFrames(): Int = sampleRate * 80 / 1000
    override fun setSpeed(speed: Float) { /* not supported on this driver */ }
    override fun audioSessionId(): Int = -1

    /** Refresh the shared log with live transfer counters (info page). */
    fun refreshDiag() {
        val st = stream ?: return
        try {
            lastAttemptLog = baseLog + "\n再生中: " + st.diagInfo()
        } catch (e: Exception) { }
    }

    companion object {
        /**
         * Ask the connected DAC which rate it actually runs at for a
         * desired rate (some UAC1 dongles are fixed at 48000 Hz and
         * silently keep that rate). Leaves the device open for the sink.
         * Returns the device rate, or -1 when unknown.
         */
        fun probeRate(context: Context, desiredRate: Int): Int {
            return try {
                val m = UsbAudioDevice.getInstance(context)
                val d = m.findUsbAudioDevice() ?: return -1
                if (!m.hasPermission(d)) return -1
                val info = m.openDevice(d) ?: return -1
                if (info.clockSourceId == -1) {
                    m.setSampleRateUac1(desiredRate, info.endpointOutAddress)
                    m.readSampleRateUac1(info.endpointOutAddress)
                } else {
                    m.setSampleRate(desiredRate)
                    m.readSampleRate()
                }
            } catch (e: Exception) {
                -1
            }
        }

        /** Step-by-step log of the most recent open attempt, for the info page. */
        @Volatile
        var lastAttemptLog: String = ""

        /** True when a USB audio device is connected and permission is granted. */
        fun isReady(context: Context): Boolean {
            return try {
                val m = UsbAudioDevice.getInstance(context)
                val d = m.findUsbAudioDevice()
                d != null && m.hasPermission(d)
            } catch (e: Exception) {
                false
            }
        }
    }
}
