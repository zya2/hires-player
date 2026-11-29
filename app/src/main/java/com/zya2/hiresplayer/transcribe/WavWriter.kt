package com.zya2.hiresplayer.transcribe

import java.io.File
import java.io.RandomAccessFile

/** Minimal streaming WAV (PCM16) writer with header fix-up on close. */
class WavWriter(private val file: File, private val sampleRate: Int, private val channels: Int) {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytes: Long = 0

    init {
        raf.setLength(0)
        writeHeader(0)
    }

    private fun writeHeader(dataLen: Long) {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        raf.seek(0)
        raf.writeBytes("RIFF")
        writeIntLE((36 + dataLen).toInt())
        raf.writeBytes("WAVE")
        raf.writeBytes("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(channels)
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(blockAlign)
        writeShortLE(16)
        raf.writeBytes("data")
        writeIntLE(dataLen.toInt())
    }

    private fun writeIntLE(v: Int) {
        raf.write(v and 0xFF); raf.write((v shr 8) and 0xFF)
        raf.write((v shr 16) and 0xFF); raf.write((v shr 24) and 0xFF)
    }

    private fun writeShortLE(v: Int) {
        raf.write(v and 0xFF); raf.write((v shr 8) and 0xFF)
    }

    fun writeFloatAsPcm16(data: FloatArray, count: Int) {
        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            var v = data[i]
            if (v > 1f) v = 1f; if (v < -1f) v = -1f
            val s = (v * 32767f).toInt()
            bytes[i * 2] = (s and 0xFF).toByte()
            bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        raf.write(bytes)
        dataBytes += bytes.size
    }

    fun close() {
        writeHeader(dataBytes)
        raf.close()
    }
}
