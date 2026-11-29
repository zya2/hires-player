package com.zya2.hiresplayer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.zya2.hiresplayer.audio.DeviceHelper
import com.zya2.hiresplayer.audio.DspChain
import com.zya2.hiresplayer.audio.OutputMode
import com.zya2.hiresplayer.audio.OutputOption
import com.zya2.hiresplayer.audio.PlayerEngine
import com.zya2.hiresplayer.audio.PlayerListener
import com.zya2.hiresplayer.audio.TrackInfo
import com.zya2.hiresplayer.transcribe.ExternalApiTranscriber

class MainActivity : Activity(), PlayerListener {

    private lateinit var engine: PlayerEngine

    private lateinit var trackTitle: TextView
    private lateinit var trackMeta: TextView
    private lateinit var outputInfo: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var btnPlayPause: Button
    private lateinit var spinnerDevice: Spinner
    private lateinit var spinnerMode: Spinner
    private lateinit var deviceInfo: TextView
    private lateinit var switchBypass: Switch
    private lateinit var switchCrossfeed: Switch
    private lateinit var switchLimiter: Switch
    private lateinit var switchTap: Switch
    private lateinit var tapInfo: TextView
    private lateinit var preampBar: SeekBar
    private lateinit var preampLabel: TextView
    private lateinit var eqContainer: LinearLayout
    private lateinit var editEndpoint: EditText
    private lateinit var editModel: EditText
    private lateinit var editApiKey: EditText
    private lateinit var transcriptText: TextView
    private lateinit var listTracks: ListView

    private var devices: List<OutputOption> = emptyList()
    private var libraryUris: List<Uri> = emptyList()
    private var seeking = false
    private var currentTitle = ""

    companion object {
        private const val REQ_PICK = 1001
        private const val REQ_PERM = 1002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        engine = PlayerEngine(this)
        engine.listener = this

        trackTitle = findViewById(R.id.trackTitle)
        trackMeta = findViewById(R.id.trackMeta)
        outputInfo = findViewById(R.id.outputInfo)
        seekBar = findViewById(R.id.seekBar)
        timeLabel = findViewById(R.id.timeLabel)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        spinnerDevice = findViewById(R.id.spinnerDevice)
        spinnerMode = findViewById(R.id.spinnerMode)
        deviceInfo = findViewById(R.id.deviceInfo)
        switchBypass = findViewById(R.id.switchBypass)
        switchCrossfeed = findViewById(R.id.switchCrossfeed)
        switchLimiter = findViewById(R.id.switchLimiter)
        switchTap = findViewById(R.id.switchTap)
        tapInfo = findViewById(R.id.tapInfo)
        preampBar = findViewById(R.id.preampBar)
        preampLabel = findViewById(R.id.preampLabel)
        eqContainer = findViewById(R.id.eqContainer)
        editEndpoint = findViewById(R.id.editEndpoint)
        editModel = findViewById(R.id.editModel)
        editApiKey = findViewById(R.id.editApiKey)
        transcriptText = findViewById(R.id.transcriptText)
        listTracks = findViewById(R.id.listTracks)

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        editEndpoint.setText(prefs.getString("endpoint", "https://api.openai.com/v1/audio/transcriptions"))
        editModel.setText(prefs.getString("model", "whisper-1"))
        editApiKey.setText(prefs.getString("apikey", ""))

        findViewById<Button>(R.id.btnPick).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            intent.addCategory(Intent.CATEGORY_OPENABLE)
            intent.type = "audio/*"
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            startActivityForResult(intent, REQ_PICK)
        }

        btnPlayPause.setOnClickListener {
            when {
                engine.isPlaying -> engine.pause()
                engine.isActive -> engine.resume()
                engine.currentUri != null -> engine.play(engine.currentUri!!)
                else -> Toast.makeText(this, "まずファイルを選んでください", Toast.LENGTH_SHORT).show()
            }
            updatePlayButton()
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            engine.stop()
            PlaybackService.stop(this)
            updatePlayButton()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) { }
            override fun onStartTrackingTouch(sb: SeekBar?) { seeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                seeking = false
                val dur = engine.durationMs
                if (dur > 0) engine.seekTo(dur * (sb?.progress ?: 0) / 1000)
            }
        })

        setupDeviceSpinner()
        setupModeSpinner()
        setupDspControls()
        buildEqUi()

        findViewById<Button>(R.id.btnTranscribe).setOnClickListener { runTranscription() }

        listTracks.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            if (pos in libraryUris.indices) playUri(libraryUris[pos], null)
        }

        requestAudioPermission()
        loadLibrary()
    }

    override fun onResume() {
        super.onResume()
        // USB DACs appear/disappear while the app is open; refresh the list.
        setupDeviceSpinner()
    }

    override fun onPause() {
        super.onPause()
        getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putString("endpoint", editEndpoint.text.toString())
            .putString("model", editModel.text.toString())
            .putString("apikey", editApiKey.text.toString())
            .apply()
    }

    override fun onDestroy() {
        engine.release()
        super.onDestroy()
    }

    // ---------- UI setup ----------

    private fun setupDeviceSpinner() {
        val selectedId = engine.outputOption?.id ?: -1
        devices = DeviceHelper.listOutputs(this)
        val labels = devices.map { "${it.name} (${it.typeLabel})" }
        spinnerDevice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val idx = devices.indexOfFirst { it.id == selectedId }
        if (idx >= 0) spinnerDevice.setSelection(idx)
        spinnerDevice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (pos in devices.indices) {
                    engine.outputOption = devices[pos]
                    deviceInfo.text = devices[pos].describe()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
    }

    private fun setupModeSpinner() {
        val labels = listOf(
            "ダイレクト (ソースのレートで出力)",
            "アップサンプル (DACの最大レートへ高品質SRC)",
            "互換 (48kHz固定)"
        )
        spinnerMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spinnerMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                engine.outputMode = when (pos) {
                    1 -> OutputMode.UPSAMPLE
                    2 -> OutputMode.COMPAT
                    else -> OutputMode.DIRECT
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
    }

    private fun setupDspControls() {
        switchBypass.setOnCheckedChangeListener { _, checked -> engine.dsp.bypass = checked }
        switchCrossfeed.setOnCheckedChangeListener { _, checked -> engine.dsp.crossfeed = checked }
        switchLimiter.isChecked = true
        switchLimiter.setOnCheckedChangeListener { _, checked -> engine.dsp.limiter = checked }
        switchTap.setOnCheckedChangeListener { _, checked ->
            engine.tapEnabled = checked
            tapInfo.text = if (checked) "次の再生から分岐録音します" else ""
        }
        preampBar.progress = 120 // 0 dB
        preampBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val db = (progress - 120) / 10.0
                engine.dsp.preampDb = db
                preampLabel.text = "プリアンプ: $db dB"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { }
            override fun onStopTrackingTouch(sb: SeekBar?) { }
        })
    }

    private fun buildEqUi() {
        eqContainer.removeAllViews()
        for (band in DspChain.BAND_FREQS.indices) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            val label = TextView(this)
            label.text = formatFreq(DspChain.BAND_FREQS[band])
            label.width = 140
            label.textSize = 11f
            val bar = SeekBar(this)
            bar.max = 240
            bar.progress = 120
            bar.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val value = TextView(this)
            value.text = "0.0"
            value.width = 90
            value.textSize = 11f
            val b = band
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val db = (progress - 120) / 10.0
                    engine.dsp.setBandGain(b, db)
                    value.text = db.toString()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { }
                override fun onStopTrackingTouch(sb: SeekBar?) { }
            })
            row.addView(label); row.addView(bar); row.addView(value)
            eqContainer.addView(row)
        }
        findViewById<Button>(R.id.btnEqReset).setOnClickListener {
            buildEqUi()
            for (band in DspChain.BAND_FREQS.indices) engine.dsp.setBandGain(band, 0.0)
        }
    }

    private fun formatFreq(hz: Double): String =
        if (hz >= 1000) "${(hz / 1000).toInt()}k" else hz.toInt().toString()

    // ---------- Library / picking ----------

    private fun requestAudioPermission() {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), REQ_PERM)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_PERM)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM) loadLibrary()
    }

    private fun loadLibrary() {
        val uris = ArrayList<Uri>()
        val names = ArrayList<String>()
        try {
            val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST)
            val cursor = contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection, null, null,
                MediaStore.Audio.Media.TITLE + " ASC"
            )
            cursor?.use {
                val idCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                while (it.moveToNext()) {
                    val id = it.getLong(idCol)
                    val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                    uris.add(uri)
                    val t = it.getString(titleCol) ?: "不明"
                    val a = it.getString(artistCol) ?: ""
                    names.add(if (a.isBlank()) t else "$t — $a")
                }
            }
        } catch (e: Exception) {
            // Permission not granted yet; the picker still works.
        }
        libraryUris = uris
        listTracks.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) { }
            playUri(uri, queryDisplayName(uri))
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun playUri(uri: Uri, title: String?) {
        currentTitle = title ?: "再生中"
        trackTitle.text = currentTitle
        engine.play(uri)
        PlaybackService.start(this, currentTitle)
        updatePlayButton()
    }

    private fun updatePlayButton() {
        btnPlayPause.text = if (engine.isPlaying) "一時停止" else "再生"
    }

    // ---------- Transcription ----------

    private fun runTranscription() {
        val wav = engine.lastTapFile
        if (wav == null || !wav.exists() || wav.length() <= 44) {
            Toast.makeText(this, "分岐録音がまだありません。「分岐録音」をONにして再生してください", Toast.LENGTH_LONG).show()
            return
        }
        transcriptText.text = "文字起こし中… (${wav.length() / 1024} KB)"
        val endpoint = editEndpoint.text.toString()
        val model = editModel.text.toString()
        val key = editApiKey.text.toString()
        Thread {
            try {
                val text = ExternalApiTranscriber(endpoint, model, key).transcribe(wav)
                runOnUiThread { transcriptText.text = text }
            } catch (e: Exception) {
                runOnUiThread { transcriptText.text = "失敗: ${e.message}" }
            }
        }.start()
    }

    // ---------- PlayerListener (called from engine thread) ----------

    override fun onTrackInfo(info: TrackInfo) {
        runOnUiThread {
            trackMeta.text = info.describe()
            if (currentTitle.isBlank() || currentTitle == "再生中") {
                // keep user-provided title if we have one
            }
        }
    }

    override fun onOutputInfo(text: String) {
        runOnUiThread {
            outputInfo.text = text
            val tapFile = engine.lastTapFile
            if (engine.tapEnabled && tapFile != null) {
                tapInfo.text = "分岐録音中: ${tapFile.name} (再生終了時に確定)"
            }
        }
    }

    override fun onProgress(positionMs: Long, durationMs: Long) {
        runOnUiThread {
            if (!seeking && durationMs > 0) {
                seekBar.progress = (positionMs * 1000 / durationMs).toInt().coerceIn(0, 1000)
            }
            timeLabel.text = "${formatTime(positionMs)} / ${formatTime(durationMs)}"
            updatePlayButton()
        }
    }

    override fun onEnded() {
        runOnUiThread {
            updatePlayButton()
            val tapFile = engine.lastTapFile
            if (tapFile != null && tapFile.exists()) {
                tapInfo.text = "分岐録音: ${tapFile.name} (${tapFile.length() / 1024} KB) — 文字起こしできます"
            }
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            Toast.makeText(this, "エラー: $message", Toast.LENGTH_LONG).show()
            updatePlayButton()
        }
    }

    private fun formatTime(ms: Long): String {
        if (ms <= 0) return "0:00"
        val sec = ms / 1000
        return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
    }
}
