package com.zya2.hiresplayer.audio

/**
 * Common output-sink interface so the engine can drive either the
 * AudioTrack sink or the self-built native AAudio sink.
 */
interface AudioSink {
    val sampleRate: Int
    val channels: Int
    /** True when the sink outputs Float32 samples. */
    val actualFloatMode: Boolean
    /** Short backend label for the audio-info chain, e.g. "AAudio". */
    val backendLabel: String
    /** Extra one-line detail (sharing mode, format, xRuns), may be blank. */
    val detailLabel: String

    fun play()
    fun pause()
    fun release()
    fun writeFloat(data: FloatArray, frames: Int): Int
    fun writePcm16(data: ByteArray): Int
    fun latencyMs(): Int
    fun bufferMs(): Int
    fun bufferFrames(): Int
    fun setSpeed(speed: Float)
    fun audioSessionId(): Int
}

enum class OutputDriver { AUTO, AAUDIO, AUDIOTRACK, USB_EXCLUSIVE }
