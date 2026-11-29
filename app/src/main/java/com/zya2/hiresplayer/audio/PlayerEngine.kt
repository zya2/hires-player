package com.zya2.hiresplayer.audio

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import com.zya2.hiresplayer.transcribe.TapRecorder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface PlayerListener {
    fun onTrackInfo(info: TrackInfo)
    fun onOutputInfo(text: String)
    fun onProgress(positionMs: Long, durationMs: Long)
    fun onEnded()
    fun onError(message: String)
    fun onChainInfo(chain: ChainInfo) { }
    fun onAudioSession(sessionId: Int) { }
    /** ReplayGain / lyrics found in the file's tags (either may be null). */
    fun onTagInfo(replayGainDb: Double?, lyrics: String?) { }
}

/** One node of the Poweramp-style audio chain display. */
data class ChainNode(val title: String, val body: String)

/** Everything the audio-info screen shows, in playback order. */
data class ChainInfo(
    val nodes: List<ChainNode>,
    val fidelityScore: Int,
    val dspScore: Int,
    val latencyMs: Int,
    val outputRate: Int,
    val outputFloat: Boolean
)

/**
 * Playback engine: Decoder (PCM16) -> [tap: 16kHz mono branch]
 *                                  -> float convert -> DSP -> sinc resample
 *                                  -> DirectSink (AudioTrack at device rate)
 *
 * Bypass path: when DSP is bypassed AND no resampling is needed, the
 * decoded PCM16 bytes are written to the sink untouched.
 */
class PlayerEngine(private val context: Context) {

    val dsp = DspChain(44100)

    @Volatile var listener: PlayerListener? = null
    @Volatile private var running = false
    @Volatile private var paused = false
    private var thread: Thread? = null
    private var sink: AudioSink? = null
    private var decoder: Decoder? = null

    var currentUri: Uri? = null
        private set
    var currentInfo: TrackInfo? = null
        private set
    @Volatile var positionMs: Long = 0
        private set
    @Volatile var durationMs: Long = 0
        private set

    var outputOption: OutputOption? = null
    var outputMode: OutputMode = OutputMode.DIRECT
    /** Output driver: AUTO (AAudio native first), AAUDIO, or AUDIOTRACK. */
    var outputDriver: OutputDriver = OutputDriver.AUTO
    /** Output sample format: true = Float32, false = PCM16 (+ optional dither). */
    var floatOutput: Boolean = true
    /** Dither for float -> PCM16: 0 = none, 1 = TPDF, 2 = noise shaping. */
    var ditherMode: Int = 1
    /** Forced output sample rate in Hz; 0 = automatic (mode/device logic). */
    var forcedRateHz: Int = 0
    /**
     * USB bit-perfect mode (Android 14+ AudioMixerAttributes): forces the
     * AudioTrack driver, follow-track rate, PCM16 direct path and DSP
     * bypass, targeting a USB DAC (selected device, else first USB sink).
     */
    var bitPerfect: Boolean = false
    /** Current track's tag info (ReplayGain / lyrics), set per track. */
    @Volatile var currentTag: TagInfo? = null
    /** AudioTrack buffer as a multiple of the platform minimum (1, 2 or 4). */
    var bufferMultiplier: Int = 2
    /** Sinc resampler cutoff, 0.90 / 0.95 / 0.97 / 0.99. */
    var resamplerCutoff: Double = 0.97
    /** Short fade in/out at track start/end, in ms (0 = off). */
    var fadeMs: Int = 0
    /** When true, dsp.fadeGain is driven externally (crossfade overlap). */
    @Volatile var manualFade: Boolean = false
    /** Playback tempo, 1.0 = normal. */
    @Volatile var playbackSpeed: Float = 1.0f
    var tapEnabled: Boolean = false

    fun setSpeed(speed: Float) {
        playbackSpeed = speed
        try { sink?.setSpeed(speed) } catch (e: Exception) { }
    }

    private fun deviceFramesPerBuffer(): Int {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 0
        } catch (e: Exception) { 0 }
    }

    fun audioSessionId(): Int = try { sink?.audioSessionId() ?: -1 } catch (e: Exception) { -1 }

    /** Copy output + DSP settings from another engine (crossfade hand-over). */
    fun adoptSettingsFrom(o: PlayerEngine) {
        outputOption = o.outputOption
        outputMode = o.outputMode
        floatOutput = o.floatOutput
        ditherMode = o.ditherMode
        forcedRateHz = o.forcedRateHz
        bitPerfect = o.bitPerfect
        bufferMultiplier = o.bufferMultiplier
        resamplerCutoff = o.resamplerCutoff
        fadeMs = o.fadeMs
        outputDriver = o.outputDriver
        playbackSpeed = o.playbackSpeed
        tapEnabled = false // only one engine may tap at a time
        dsp.copySettingsFrom(o.dsp)
    }
    var lastTapFile: File? = null
        private set
    private var tap: TapRecorder? = null

    val isPlaying: Boolean get() = running && !paused
    val isActive: Boolean get() = running

    fun play(uri: Uri) {
        playFrom(uri, 0)
    }

    fun seekTo(ms: Long) {
        val uri = currentUri ?: return
        playFrom(uri, ms)
    }

    private fun playFrom(uri: Uri, startMs: Long) {
        stopInternal(joinThread = true)
        currentUri = uri
        running = true
        paused = false
        positionMs = startMs
        thread = Thread({ runLoop(uri, startMs) }, "player-engine").apply { start() }
    }

    fun pause() {
        if (!running) return
        paused = true
        sink?.pause()
    }

    fun resume() {
        if (!running) return
        paused = false
        sink?.play()
    }

    fun stop() {
        stopInternal(joinThread = true)
        currentUri = null
    }

    private fun stopInternal(joinThread: Boolean) {
        running = false
        paused = false
        val t = thread
        thread = null
        if (joinThread && t != null && t !== Thread.currentThread()) {
            try { t.join(1500) } catch (e: Exception) { }
        }
        try { sink?.release() } catch (e: Exception) { }
        sink = null
        try { decoder?.release() } catch (e: Exception) { }
        decoder = null
        stopTap()
    }

    private fun stopTap() {
        val tp = tap
        tap = null
        if (tp != null) {
            try { lastTapFile = tp.stop() } catch (e: Exception) { }
        }
    }

    private fun runLoop(uri: Uri, startMs: Long) {
        val dec = Decoder(context)
        decoder = dec
        try {
            val info = dec.open(uri, startMs * 1000)
            currentInfo = info
            val tag = TagReader.read(context, uri)
            currentTag = tag
            dsp.replayGainDb = tag.replayGainDb ?: 0.0
            listener?.onTagInfo(tag.replayGainDb, tag.lyrics)
            durationMs = if (info.durationUs > 0) info.durationUs / 1000 else 0
            listener?.onTrackInfo(info)

            val option = outputOption
            var outRate = DeviceHelper.pickRate(outputMode, info.sampleRate, option)
            if (forcedRateHz > 0) outRate = forcedRateHz
            else if (forcedRateHz == -1) outRate = info.sampleRate // Follow Track
            if (bitPerfect) outRate = info.sampleRate
            // USB exclusive normally runs at the source rate (DAC clock
            // follows), but some dongles are fixed-rate (e.g. 48000 Hz
            // only): negotiate first and resample in-app when the DAC
            // refuses the source rate.
            if (outputDriver == OutputDriver.USB_EXCLUSIVE) {
                val devRate = UsbExclusiveSink.probeRate(context, info.sampleRate)
                outRate = if (devRate > 0) devRate else info.sampleRate
            }
            var device = option?.let { DeviceHelper.findDevice(context, it.id) }
            if (bitPerfect && device == null) {
                device = DeviceHelper.findUsbDevice(context)
            }
            val needResample = outRate != info.sampleRate
            // Never bypass the DSP chain into the USB sink: the exclusive
            // path has no system volume, so a raw PCM16 bypass would play
            // at full scale regardless of the in-app volume.
            val bypassDirect = (dsp.bypass || bitPerfect) && !needResample &&
                outputDriver != OutputDriver.USB_EXCLUSIVE

            // Driver selection: the native AAudio sink is used when the
            // driver setting allows it AND no explicit device was picked
            // (device routing stays an AudioTrack feature). Any native
            // failure falls back to AudioTrack for this track.
            // USB exclusive (decent UAC2 driver over usbdevfs) is tried
            // first when selected; any failure falls through to the
            // AAudio / AudioTrack selection below for this track.
            var usbSink: UsbExclusiveSink? = null
            if (outputDriver == OutputDriver.USB_EXCLUSIVE) {
                usbSink = try {
                    UsbExclusiveSink(context, outRate, 2)
                } catch (e: Exception) {
                    null
                }
            }
            var nativeSink: NativeSink? = null
            if (usbSink == null && !bitPerfect && outputDriver != OutputDriver.AUDIOTRACK && outputDriver != OutputDriver.USB_EXCLUSIVE && device == null && NativeSink.isAvailable()) {
                nativeSink = try {
                    NativeSink(
                        sampleRate = outRate,
                        channels = 2,
                        floatMode = !bypassDirect && floatOutput,
                        exclusive = true,
                        framesPerCallback = deviceFramesPerBuffer()
                    )
                } catch (e: Exception) {
                    null
                }
            }
            val s: AudioSink = usbSink ?: nativeSink ?: DirectSink(
                sampleRate = outRate,
                channels = 2,
                floatMode = !bypassDirect && floatOutput && !bitPerfect,
                preferredDevice = device,
                bufferMultiplier = bufferMultiplier,
                ditherMode = ditherMode,
                context = context,
                bitPerfect = bitPerfect && device != null && DeviceHelper.isUsb(device.type)
            )
            sink = s
            s.play()
            s.setSpeed(playbackSpeed)
            listener?.onAudioSession(s.audioSessionId())

            dsp.setSampleRate(outRate)
            dsp.fadeGain = if (manualFade) dsp.fadeGain else if (fadeMs > 0) 0.0 else 1.0
            dsp.reset()
            val resampler = if (needResample) SincResampler(info.sampleRate, outRate, 2, cutoffPercent = resamplerCutoff) else null

            if (tapEnabled) {
                val f = File(context.cacheDir, "tap_${System.currentTimeMillis()}.wav")
                val tp = TapRecorder(f)
                tp.start(info.sampleRate)
                tap = tp
                lastTapFile = f
            }

            listener?.onOutputInfo(
                "出力: ${outRate}Hz / ${if (s.actualFloatMode) "float" else "PCM16"}" +
                    " / モード=${outputMode.name}" +
                    (if (needResample) " / ソフトウェアSRC ${info.sampleRate}→${outRate}Hz" else " / レート一致 (ミキサーSRC回避)") +
                    (if (bypassDirect) " / DSPバイパス直接出力" else "") +
                    " / デバイス=${option?.name ?: "自動"}"
            )

            listener?.onChainInfo(buildChain(info, outRate, needResample, bypassDirect, s))

            var decodedFrames = 0L
            var diagEmitted = false

            dec.decodeLoop(
                shouldContinue = {
                    while (running && paused) {
                        try { Thread.sleep(30) } catch (e: Exception) { }
                    }
                    running
                },
                onPcm = { bytes, _ ->
                    val srcChannels = if (info.channels <= 0) 2 else info.channels
                    val frames = bytes.size / (2 * srcChannels)
                    if (frames <= 0) return@decodeLoop
                    decodedFrames += frames
                    positionMs = startMs + decodedFrames * 1000 / info.sampleRate
                    if (!diagEmitted && usbSink != null &&
                        decodedFrames > info.sampleRate * 3L) {
                        diagEmitted = true
                        usbSink.refreshDiag()
                        listener?.onChainInfo(buildChain(info, outRate, needResample, bypassDirect, s))
                    }

                    // Convert to interleaved stereo float.
                    val floats = FloatArray(frames * 2)
                    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    val sb = bb.asShortBuffer()
                    if (srcChannels >= 2) {
                        for (i in 0 until frames * 2) floats[i] = sb.get(i) / 32768f
                    } else {
                        for (i in 0 until frames) {
                            val v = sb.get(i) / 32768f
                            floats[i * 2] = v; floats[i * 2 + 1] = v
                        }
                    }

                    // Transcription branch: pre-DSP, straight after decode.
                    tap?.feed(floats, frames)

                    if (bypassDirect) {
                        // Untouched PCM16. (Mono sources are duplicated by the
                        // sink's channel mask mismatch risk; in practice the
                        // decoder reports the real channel count and stereo
                        // sources take this path exactly.)
                        if (srcChannels >= 2) {
                            s.writePcm16(bytes)
                        } else {
                            dsp.bypass = true
                            s.writeFloat(floats, frames)
                        }
                    } else {
                        val outFloats: FloatArray
                        val outFrames: Int
                        if (resampler != null) {
                            outFloats = resampler.process(floats, frames)
                            outFrames = outFloats.size / 2
                        } else {
                            outFloats = floats
                            outFrames = frames
                        }
                        if (outFrames > 0) {
                            if (fadeMs > 0 && !manualFade) {
                                val pos = positionMs
                                val inGain = (pos.toDouble() / fadeMs).coerceIn(0.0, 1.0)
                                val outGain = if (durationMs > 0)
                                    ((durationMs - pos).toDouble() / fadeMs).coerceIn(0.0, 1.0) else 1.0
                                dsp.fadeGain = kotlin.math.min(inGain, outGain)
                            }
                            dsp.process(outFloats, outFrames)
                            s.writeFloat(outFloats, outFrames)
                        }
                    }
                    listener?.onProgress(positionMs, durationMs)
                }
            )
            val wasRunning = running
            stopTap()
            try { s.release() } catch (e: Exception) { }
            if (sink === s) sink = null
            running = false
            if (wasRunning) listener?.onEnded()
        } catch (e: Exception) {
            running = false
            stopTap()
            listener?.onError(e.message ?: e.toString())
        } finally {
            try { dec.release() } catch (e: Exception) { }
            if (decoder === dec) decoder = null
        }
    }

    private fun fmtRate(hz: Int): String =
        if (hz % 1000 == 0) "${hz / 1000} khz" else "${hz / 1000.0} khz"

    private fun buildChain(
        info: TrackInfo, outRate: Int, needResample: Boolean,
        bypassDirect: Boolean, s: AudioSink
    ): ChainInfo {
        val nodes = ArrayList<ChainNode>()
        nodes.add(ChainNode("トラック",
            "${info.codecLabel()} ${info.channels} チャンネル ${if (info.bitrate > 0) "${info.bitrate / 1000} kbps" else ""}\n" +
                "${fmtRate(info.sampleRate)}\n16 bit (プラットフォームデコード)"))
        nodes.add(ChainNode("デコーダー",
            "Platform MediaCodec Decoder" + (if (info.codecName.isNotBlank()) "\n${info.codecName}" else "")))
        if (needResample) {
            nodes.add(ChainNode("アップサンプリング / リサンプリング",
                "ソフトウェアリサンプラー (Blackman窓 sinc)\n" +
                    "カットオフ周波数: ${(resamplerCutoff * 100).toInt()}%\n" +
                    "${fmtRate(info.sampleRate)} → ${fmtRate(outRate)}\n16 bit → Float32"))
        } else {
            nodes.add(ChainNode("リサンプリング",
                "なし (レート一致 — ミキサーSRC回避)\n${fmtRate(info.sampleRate)}"))
        }
        val dspBody = StringBuilder()
        dspBody.append("${fmtRate(outRate)}\nFloat64/Float32\n")
        if (dsp.bypass) {
            dspBody.append("DSPバイパス")
        } else {
            dspBody.append("イコライザー\nイコライザーモード: グラフィック 10 (31 - 16K, Q: 1.50)\n")
            dspBody.append("リミッター: ${if (dsp.limiter) "ON" else "OFF"}, バランス (${dsp.balancePercent}%)\n")
            dspBody.append("トーン\n低音 90, Q: 0.80 (${dsp.bassDb} dB)\n高音 10.0K, Q: 0.60 (${dsp.trebleDb} dB)\n")
            dspBody.append("クロスフィード: ${if (dsp.crossfeed) "ON" else "OFF"}\n")
            if (dsp.stereoExpand > 0.0) dspBody.append("ステレオ拡張: ${(dsp.stereoExpand * 100).toInt()}%\n")
            if (dsp.reverbPreset > 0) dspBody.append("リバーブ: ${if (dsp.reverbPreset == 2) "ホール" else "ルーム"}\n")
            val rgTag = currentTag?.replayGainDb
            if (rgTag != null) {
                dspBody.append("リプレイゲイン: ${rgTag} dB (タグ)${if (dsp.replayGainEnabled) "" else " — 適用OFF"}\n")
            }
            dspBody.append("フェード: ${if (fadeMs > 0) "短いフェード (${fadeMs}ms)" else "フェードしない"}\n")
            if (s is DirectSink) {
                dspBody.append("バッファ\n${bufferMultiplier}x (${s.bufferMs()}ms, ${s.bufferFrames()} オーディオフレーム)")
            } else {
                dspBody.append("バッファ\n${s.bufferMs()}ms, ${s.bufferFrames()} オーディオフレーム")
            }
        }
        nodes.add(ChainNode("DSP", dspBody.toString()))
        nodes.add(ChainNode("音量調節",
            "プリアンプ\n${dsp.preampDb} dB" + (if (dsp.bypass) "\n(DSPバイパス中)" else "")))
        val latency = s.latencyMs()
        nodes.add(ChainNode("出力",
            "${s.backendLabel} Output\n${s.detailLabel}\n${fmtRate(outRate)}\n" +
                (if (s.actualFloatMode) "Float32 サンプルフォーマット" else ("PCM16" + when (ditherMode) { 1 -> " (TPDFディザ)"; 2 -> " (ノイズシェーピング)"; else -> "" })) + "\n" +
                "フラグ\nLOW_LATENCY" + (if (bypassDirect) ", DSP_BYPASS" else "") + "\n" +
                "レイテンシ\n${if (latency >= 0) "${latency}ms" else "—"}"))
        val opt = outputOption
        val bpNote = if (bitPerfect) {
            val applied = (s as? DirectSink)?.bitPerfectApplied == true
            if (applied) "\nビットパーフェクト: BIT_PERFECT適用 (ミキサー/音量/効果バイパス)"
            else "\nビットパーフェクト: 要求したが非対応 (通常経路)"
        } else ""
        val usbNote = if (outputDriver == OutputDriver.USB_EXCLUSIVE) {
            if (s is UsbExclusiveSink) "\nUSB排他: 接続中\n${UsbExclusiveSink.lastAttemptLog}"
            else "\nUSB排他: 失敗のため通常経路で再生中\n${UsbExclusiveSink.lastAttemptLog}"
        } else ""
        nodes.add(ChainNode("出力デバイス",
            "${opt?.name ?: "自動 (システム既定)"}\n${fmtRate(outRate)}\n${if (s.actualFloatMode) "Float32" else "16 bit"}$bpNote$usbNote"))
        // Fidelity (indicative): starts high, loses points for mixer-rate
        // conversion, non-float output without dither, and heavy DSP.
        var fidelity = 100
        if (needResample && outputMode == OutputMode.COMPAT) fidelity -= 40
        else if (needResample) fidelity -= 15
        if (!s.actualFloatMode && ditherMode == 0) fidelity -= 10
        if (!dsp.bypass && dsp.anyEqActive()) fidelity -= 10
        if (info.bitrate in 1..160000) fidelity -= 20 // lossy source ceiling
        fidelity = fidelity.coerceIn(0, 100)
        return ChainInfo(nodes, fidelity, dsp.dspScore(), latency, outRate, s.actualFloatMode)
    }

    fun release() {
        stopInternal(joinThread = true)
    }
}
