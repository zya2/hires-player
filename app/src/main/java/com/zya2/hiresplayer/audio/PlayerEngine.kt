package com.zya2.hiresplayer.audio

import android.content.Context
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
}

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
    private var sink: DirectSink? = null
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
    var tapEnabled: Boolean = false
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
            durationMs = if (info.durationUs > 0) info.durationUs / 1000 else 0
            listener?.onTrackInfo(info)

            val option = outputOption
            val outRate = DeviceHelper.pickRate(outputMode, info.sampleRate, option)
            val device = option?.let { DeviceHelper.findDevice(context, it.id) }
            val needResample = outRate != info.sampleRate
            val bypassDirect = dsp.bypass && !needResample

            val s = DirectSink(
                sampleRate = outRate,
                channels = 2,
                floatMode = !bypassDirect,
                preferredDevice = device
            )
            sink = s
            s.play()

            dsp.setSampleRate(outRate)
            dsp.reset()
            val resampler = if (needResample) SincResampler(info.sampleRate, outRate, 2) else null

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

            var decodedFrames = 0L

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

    fun release() {
        stopInternal(joinThread = true)
    }
}
