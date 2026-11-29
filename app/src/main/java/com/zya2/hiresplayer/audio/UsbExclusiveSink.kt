package com.zya2.hiresplayer.audio

import android.content.Context
import com.decent.usbaudio.UsbAudioDevice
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
 * start failure) and the engine falls back to the AudioTrack sink.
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
    private val deviceName: String
    private val bitDepth: Int

    override val actualFloatMode: Boolean = false
    override val backendLabel: String = "USB排他 (UAC2ドライバー)"
    override val detailLabel: String
        get() = "usbdevfs直接転送 / $deviceName / ${bitDepth}bit"

    init {
        val device = manager.findUsbAudioDevice()
            ?: throw IllegalStateException("USBオーディオデバイスが見つかりません")
        check(manager.hasPermission(device)) { "USB許可がありません" }
        var info = manager.openDevice(device)
            ?: throw IllegalStateException("USBデバイスを開けませんでした")
        bitDepth = info.bestBitDepth
        deviceName = info.deviceName
        var s = newStream(info)
        if (!s.isReady) {
            s.release()
            throw IllegalStateException("USBストリームを作成できませんでした")
        }
        // xHCI-verified transition sequence (from the driver's own analysis):
        // setAlt(0) frees old ISO rings -> SET_CUR rate -> setAlt(0) again ->
        // setAlt(N) allocates new rings -> PLL lock wait -> start.
        if (!manager.setAltSetting(0)) {
            // Stale fd: reopen the device once and rebuild the stream.
            s.release()
            manager.closeDevice()
            info = manager.openDevice(device)
                ?: throw IllegalStateException("USBデバイスを再オープンできませんでした")
            s = newStream(info)
            if (!s.isReady) {
                s.release()
                throw IllegalStateException("USBストリームを再作成できませんでした")
            }
            manager.setAltSetting(0)
        }
        manager.setSampleRate(sampleRate)
        manager.readClockValid()
        manager.setAltSetting(0)
        manager.setAltSetting(info.bestAltSetting)
        Thread.sleep(50)
        if (!s.start()) {
            s.release()
            throw IllegalStateException("USBストリームを開始できませんでした")
        }
        stream = s
    }

    private fun newStream(info: com.decent.usbaudio.UsbAudioDeviceInfo): UsbAudioStream =
        UsbAudioStream(
            fd = info.fd,
            interfaceId = info.interfaceId,
            endpointOut = info.endpointOutAddress,
            endpointFeedback = info.endpointFeedbackAddress,
            sampleRate = sampleRate,
            channelCount = channels,
            bitDepth = info.bestBitDepth,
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

    companion object {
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
