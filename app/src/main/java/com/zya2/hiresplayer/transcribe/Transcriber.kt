package com.zya2.hiresplayer.transcribe

import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Transcription backends.
 *
 * Implemented here: an OpenAI-compatible HTTP API client (works with
 * OpenAI's /v1/audio/transcriptions, a self-hosted faster-whisper server
 * exposing the same shape, Groq, etc.) — this is the "external API" row
 * of the design's comparison table, and it works today.
 *
 * Deliberately NOT faked: on-device whisper.cpp. It needs a native
 * library + a model file (75MB-1.5GB) that are not bundled in this
 * prototype; the interface below is where it will plug in, and the UI
 * says so instead of pretending. Android's SpeechRecognizer cannot be
 * fed a PCM file (it is microphone-only), so it is not used.
 */
interface Transcriber {
    fun transcribe(wav: File): String
}

class ExternalApiTranscriber(
    private val endpoint: String,
    private val model: String,
    private val apiKey: String
) : Transcriber {

    override fun transcribe(wav: File): String {
        require(endpoint.isNotBlank()) { "エンドポイントが未設定です" }
        require(apiKey.isNotBlank()) { "APIキーが未設定です" }
        val boundary = "----hiresplayer" + System.currentTimeMillis()
        val url = URL(endpoint)
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        conn.connectTimeout = 15000
        conn.readTimeout = 120000
        DataOutputStream(conn.outputStream).use { out ->
            // model field
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
            out.writeBytes((if (model.isBlank()) "whisper-1" else model) + "\r\n")
            // file field
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"tap.wav\"\r\n")
            out.writeBytes("Content-Type: audio/wav\r\n\r\n")
            wav.inputStream().use { it.copyTo(out) }
            out.writeBytes("\r\n--$boundary--\r\n")
            out.flush()
        }
        val code = conn.responseCode
        val body = try {
            (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.readBytes()?.toString(Charsets.UTF_8) ?: ""
        } catch (e: Exception) {
            ""
        }
        conn.disconnect()
        if (code !in 200..299) throw RuntimeException("APIエラー HTTP $code: ${body.take(300)}")
        // Minimal extraction of the "text" field without a JSON library.
        val key = "\"text\""
        val idx = body.indexOf(key)
        if (idx < 0) return body.take(2000)
        val colon = body.indexOf(':', idx + key.length)
        val start = body.indexOf('"', colon + 1)
        if (start < 0) return body.take(2000)
        val sb = StringBuilder()
        var i = start + 1
        while (i < body.length) {
            val c = body[i]
            if (c == '\\' && i + 1 < body.length) {
                when (body[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'u' -> {
                        if (i + 5 < body.length) {
                            val hex = body.substring(i + 2, i + 6)
                            try { sb.append(hex.toInt(16).toChar()) } catch (e: Exception) { }
                            i += 4
                        }
                    }
                    else -> sb.append(body[i + 1])
                }
                i += 2
            } else if (c == '"') {
                break
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }
}
