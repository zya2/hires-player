package com.zya2.hiresplayer.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** One output device as the user can pick it. id == -1 means "system default route". */
data class OutputOption(
    val id: Int,
    val name: String,
    val typeLabel: String,
    val sampleRates: IntArray,
    val isUsbOrWired: Boolean
) {
    fun describe(): String {
        val rates = if (sampleRates.isEmpty()) "レート情報なし"
        else sampleRates.sorted().joinToString(", ") { "${it / 1000.0}k" }
        return "$typeLabel / 対応レート: $rates Hz"
    }
}

object DeviceHelper {

    fun typeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB DAC"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USBヘッドセット"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有線イヤホン/ヘッドホン"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "内蔵スピーカー"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "内蔵イヤピース"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        else -> "出力デバイス($type)"
    }

    fun listOutputs(context: Context): List<OutputOption> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val result = ArrayList<OutputOption>()
        result.add(OutputOption(-1, "自動 (システム既定ルート)", "Auto", intArrayOf(), false))
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (d in devices) {
            if (!d.isSink) continue
            val name = try {
                d.productName?.toString()?.takeIf { it.isNotBlank() } ?: typeLabel(d.type)
            } catch (e: Exception) {
                typeLabel(d.type)
            }
            val usbOrWired = d.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                d.type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
                d.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
            result.add(
                OutputOption(
                    id = d.id,
                    name = name,
                    typeLabel = typeLabel(d.type),
                    sampleRates = try { d.sampleRates ?: intArrayOf() } catch (e: Exception) { intArrayOf() },
                    isUsbOrWired = usbOrWired
                )
            )
        }
        return result
    }

    /** First connected USB audio sink, or null. Used by bit-perfect mode. */
    fun findUsbDevice(context: Context): AudioDeviceInfo? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.isSink && (it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET)
        }
    }

    fun isUsb(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET

    fun findDevice(context: Context, id: Int): AudioDeviceInfo? {
        if (id < 0) return null
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }
    }

    /**
     * Pick the output sample rate for a device.
     *  mode DIRECT   : source rate if the device lists it, else the closest listed rate, else source rate.
     *  mode UPSAMPLE : highest listed rate (<=384kHz), at least the source rate if listed.
     *  mode COMPAT   : 48000.
     * If the device reports no rates (common for cheap dongles), fall back to
     * the source rate (DIRECT/UPSAMPLE) and let AudioTrack negotiate.
     */
    fun pickRate(mode: OutputMode, sourceRate: Int, option: OutputOption?): Int {
        val rates = option?.sampleRates?.filter { it > 0 }?.sorted() ?: emptyList()
        return when (mode) {
            OutputMode.COMPAT -> 48000
            OutputMode.DIRECT -> when {
                rates.isEmpty() -> sourceRate
                rates.contains(sourceRate) -> sourceRate
                else -> rates.minByOrNull { kotlin.math.abs(it - sourceRate) } ?: sourceRate
            }
            OutputMode.UPSAMPLE -> when {
                rates.isEmpty() -> sourceRate
                // Highest rate the device offers (<=384k). If that is below the
                // source rate it becomes a downsample target instead, which is
                // still better done by our sinc resampler than by the mixer.
                else -> rates.filter { it <= 384000 }.maxOrNull() ?: sourceRate
            }
        }
    }

    fun sdkAtLeast(sdk: Int): Boolean = Build.VERSION.SDK_INT >= sdk
}

enum class OutputMode { DIRECT, UPSAMPLE, COMPAT }
