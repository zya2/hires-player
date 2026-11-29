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
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.ImageView
import android.view.Gravity
import com.zya2.hiresplayer.audio.ChainInfo
import com.zya2.hiresplayer.audio.OutputDriver
import com.zya2.hiresplayer.audio.PeakScanner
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
    private lateinit var chainContainer: LinearLayout
    private lateinit var fidelityValue: TextView
    private lateinit var dspScoreValue: TextView
    private lateinit var libraryChainInfo: TextView
    private lateinit var driverStatus: TextView
    private lateinit var switchFloat: Switch
    private lateinit var spinnerDither: Spinner
    private lateinit var spinnerRate: Spinner
    private lateinit var switchBitPerfect: Switch
    private lateinit var waveformView: WaveformView
    private lateinit var lyricsView: TextView
    private lateinit var spinnerEqPreset: Spinner
    private lateinit var expandBar: SeekBar
    private lateinit var expandLabel: TextView
    private lateinit var spinnerReverb: Spinner
    private lateinit var switchRg: Switch
    private val eqBars = ArrayList<SeekBar>()
    private val eqValues = ArrayList<TextView>()
    private var currentUri: Uri? = null
    private lateinit var spinnerBuffer: Spinner
    private lateinit var spinnerCutoff: Spinner
    private lateinit var spinnerFade: Spinner
    private lateinit var balanceBar: SeekBar
    private lateinit var balanceLabel: TextView
    private lateinit var bassBar: SeekBar
    private lateinit var bassLabel: TextView
    private lateinit var trebleBar: SeekBar
    private lateinit var trebleLabel: TextView
    private lateinit var artView: ImageView
    private lateinit var trackArtist: TextView
    private lateinit var spectrumView: SpectrumView
    private lateinit var volumeBar: SeekBar
    private lateinit var volumeLabel: TextView
    private lateinit var tempoBar: SeekBar
    private lateinit var tempoLabel: TextView
    private lateinit var spinnerCrossfade: Spinner
    private lateinit var spinnerDriver: Spinner
    private lateinit var spinnerSleep: Spinner
    private lateinit var editSearch: EditText
    private lateinit var btnShuffle: Button
    private lateinit var btnRepeat: Button
    private var pages: List<View> = emptyList()
    private var navButtons: List<Button> = emptyList()

    // queue / playback state
    private var allUris: List<Uri> = emptyList()
    private var allNames: List<String> = emptyList()
    private var displayUris: List<Uri> = emptyList()
    private var queueUris: List<Uri> = emptyList()
    private var queueIndex: Int = -1
    private var shuffleOn: Boolean = false
    private var repeatMode: Int = 0 // 0=off 1=all 2=one
    private var crossfadeMs: Int = 0
    private var crossfading: Boolean = false
    private var fadingEngine: PlayerEngine? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var crossfadeRunnable: Runnable? = null
    private var sleepRunnable: Runnable? = null
    private var visualizer: Visualizer? = null
    // spinner indices persisted across launches
    private var idxBuffer = 1
    private var idxCutoff = 2
    private var idxFade = 0
    private var idxCrossfade = 0
    private var idxMode = 0
    private var idxDriver = 0
    private var idxRate = 0
    private var idxReverb = 0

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
        chainContainer = findViewById(R.id.chainContainer)
        fidelityValue = findViewById(R.id.fidelityValue)
        dspScoreValue = findViewById(R.id.dspScoreValue)
        libraryChainInfo = findViewById(R.id.libraryChainInfo)
        driverStatus = findViewById(R.id.driverStatus)
        switchFloat = findViewById(R.id.switchFloat)
        spinnerDither = findViewById(R.id.spinnerDither)
        spinnerRate = findViewById(R.id.spinnerRate)
        switchBitPerfect = findViewById(R.id.switchBitPerfect)
        waveformView = findViewById(R.id.waveformView)
        lyricsView = findViewById(R.id.lyricsView)
        spinnerEqPreset = findViewById(R.id.spinnerEqPreset)
        expandBar = findViewById(R.id.expandBar)
        expandLabel = findViewById(R.id.expandLabel)
        spinnerReverb = findViewById(R.id.spinnerReverb)
        switchRg = findViewById(R.id.switchRg)
        spinnerBuffer = findViewById(R.id.spinnerBuffer)
        spinnerCutoff = findViewById(R.id.spinnerCutoff)
        spinnerFade = findViewById(R.id.spinnerFade)
        balanceBar = findViewById(R.id.balanceBar)
        balanceLabel = findViewById(R.id.balanceLabel)
        bassBar = findViewById(R.id.bassBar)
        bassLabel = findViewById(R.id.bassLabel)
        trebleBar = findViewById(R.id.trebleBar)
        trebleLabel = findViewById(R.id.trebleLabel)
        artView = findViewById(R.id.artView)
        trackArtist = findViewById(R.id.trackArtist)
        spectrumView = findViewById(R.id.spectrumView)
        volumeBar = findViewById(R.id.volumeBar)
        volumeLabel = findViewById(R.id.volumeLabel)
        tempoBar = findViewById(R.id.tempoBar)
        tempoLabel = findViewById(R.id.tempoLabel)
        spinnerCrossfade = findViewById(R.id.spinnerCrossfade)
        spinnerDriver = findViewById(R.id.spinnerDriver)
        spinnerSleep = findViewById(R.id.spinnerSleep)
        editSearch = findViewById(R.id.editSearch)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnRepeat = findViewById(R.id.btnRepeat)
        pages = listOf(
            findViewById(R.id.pageMusic), findViewById(R.id.pageDsp),
            findViewById(R.id.pageSettings), findViewById(R.id.pageInfo)
        )
        navButtons = listOf(
            findViewById(R.id.navMusic), findViewById(R.id.navDsp),
            findViewById(R.id.navSettings), findViewById(R.id.navInfo)
        )
        loadSettings()
        setupNav()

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
            cancelCrossfade()
            engine.stop()
            PlaybackService.stop(this)
            spectrumView.clearLevels()
            updatePlayButton()
        }

        findViewById<Button>(R.id.btnNext).setOnClickListener { playNext(manual = true) }
        findViewById<Button>(R.id.btnPrev).setOnClickListener { playPrev() }
        btnShuffle.setOnClickListener {
            shuffleOn = !shuffleOn
            btnShuffle.text = if (shuffleOn) "シャッフル: ON" else "シャッフル: OFF"
        }
        btnRepeat.setOnClickListener {
            repeatMode = (repeatMode + 1) % 3
            btnRepeat.text = when (repeatMode) { 1 -> "リピート: 全曲"; 2 -> "リピート: 1曲"; else -> "リピート: OFF" }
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
        setupOutputControls()
        setupDspControls()
        setupToneControls()
        setupPlaybackExtras()
        buildEqUi()

        findViewById<Button>(R.id.btnTranscribe).setOnClickListener { runTranscription() }

        listTracks.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            if (pos in displayUris.indices) {
                queueUris = displayUris
                playUri(displayUris[pos], null)
            }
        }

        editSearch.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { applySearch(e?.toString() ?: "") }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) { }
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) { }
        })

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
        val ed = getSharedPreferences("settings", MODE_PRIVATE).edit()
        ed.putString("endpoint", editEndpoint.text.toString())
        ed.putString("model", editModel.text.toString())
        ed.putString("apikey", editApiKey.text.toString())
        saveSettings(ed)
        ed.apply()
    }

    override fun onDestroy() {
        try { visualizer?.release() } catch (e: Exception) { }
        visualizer = null
        fadingEngine?.release()
        engine.release()
        super.onDestroy()
    }

    // ---------- UI setup ----------

    /** Ask for USB permission up front when the exclusive driver is picked. */
    private fun requestUsbPermissionIfNeeded() {
        try {
            val mgr = com.decent.usbaudio.UsbAudioDevice.getInstance(this)
            val dev = mgr.findUsbAudioDevice() ?: run {
                Toast.makeText(this, "USBオーディオデバイスが接続されていません", Toast.LENGTH_SHORT).show()
                return
            }
            if (!mgr.hasPermission(dev)) {
                mgr.requestPermission(dev) { granted ->
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (granted) "USB許可OK。次の再生から排他出力します"
                            else "USB許可が得られませんでした",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        } catch (e: Exception) { }
    }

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
        spinnerMode.setSelection(idxMode)
        spinnerMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxMode = pos
                engine.outputMode = when (pos) {
                    1 -> OutputMode.UPSAMPLE
                    2 -> OutputMode.COMPAT
                    else -> OutputMode.DIRECT
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
    }

    private fun setupOutputControls() {
        switchFloat.isChecked = engine.floatOutput
        switchFloat.setOnCheckedChangeListener { _, checked -> engine.floatOutput = checked }
        val ditherLabels = listOf("なし", "TPDF", "ノイズシェーピング")
        spinnerDither.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ditherLabels)
        spinnerDither.setSelection(engine.ditherMode)
        spinnerDither.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) { engine.ditherMode = pos }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
        switchBitPerfect.isChecked = engine.bitPerfect
        switchBitPerfect.setOnCheckedChangeListener { _, checked -> engine.bitPerfect = checked }
        val rateLabels = listOf("自動", "トラックと同一 (Follow Track)", "48 kHz", "96 kHz", "192 kHz")
        spinnerRate.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, rateLabels)
        spinnerRate.setSelection(idxRate)
        spinnerRate.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxRate = pos
                engine.forcedRateHz = when (pos) { 1 -> -1; 2 -> 48000; 3 -> 96000; 4 -> 192000; else -> 0 }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }

        val bufferLabels = listOf("1x", "2x (標準)", "4x")
        spinnerBuffer.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, bufferLabels)
        spinnerBuffer.setSelection(idxBuffer)
        spinnerBuffer.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxBuffer = pos
                engine.bufferMultiplier = when (pos) { 0 -> 1; 2 -> 4; else -> 2 }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }

        val cutoffLabels = listOf("90%", "95%", "97% (標準)", "99%")
        spinnerCutoff.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, cutoffLabels)
        spinnerCutoff.setSelection(idxCutoff)
        spinnerCutoff.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxCutoff = pos
                engine.resamplerCutoff = when (pos) { 0 -> 0.90; 1 -> 0.95; 3 -> 0.99; else -> 0.97 }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }

        val fadeLabels = listOf("フェードしない", "短いフェード (250ms)", "フェード (1秒)")
        spinnerFade.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, fadeLabels)
        spinnerFade.setSelection(idxFade)
        spinnerFade.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxFade = pos
                engine.fadeMs = when (pos) { 1 -> 250; 2 -> 1000; else -> 0 }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
    }

    private fun setupToneControls() {
        balanceBar.progress = engine.dsp.balancePercent + 100
        balanceLabel.text = "バランス: ${engine.dsp.balancePercent}%"
        balanceBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress - 100
                engine.dsp.balancePercent = pct
                balanceLabel.text = "バランス: $pct%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { }
            override fun onStopTrackingTouch(sb: SeekBar?) { }
        })
        bassBar.progress = (engine.dsp.bassDb * 10 + 120).toInt()
        bassLabel.text = "低音 90Hz, Q: 0.80 — ${engine.dsp.bassDb} dB"
        bassBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val db = (progress - 120) / 10.0
                engine.dsp.bassDb = db
                bassLabel.text = "低音 90Hz, Q: 0.80 — $db dB"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { }
            override fun onStopTrackingTouch(sb: SeekBar?) { }
        })
        trebleBar.progress = (engine.dsp.trebleDb * 10 + 120).toInt()
        trebleLabel.text = "高音 10.0K, Q: 0.60 — ${engine.dsp.trebleDb} dB"
        trebleBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val db = (progress - 120) / 10.0
                engine.dsp.trebleDb = db
                trebleLabel.text = "高音 10.0K, Q: 0.60 — $db dB"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { }
            override fun onStopTrackingTouch(sb: SeekBar?) { }
        })
    }

    private fun setupDspControls() {
        switchBypass.isChecked = engine.dsp.bypass
        switchBypass.setOnCheckedChangeListener { _, checked -> engine.dsp.bypass = checked }
        switchCrossfeed.isChecked = engine.dsp.crossfeed
        switchCrossfeed.setOnCheckedChangeListener { _, checked -> engine.dsp.crossfeed = checked }
        switchLimiter.isChecked = engine.dsp.limiter
        switchLimiter.setOnCheckedChangeListener { _, checked -> engine.dsp.limiter = checked }
        switchTap.setOnCheckedChangeListener { _, checked ->
            engine.tapEnabled = checked
            tapInfo.text = if (checked) "次の再生から分岐録音します" else ""
        }
        preampBar.progress = (engine.dsp.preampDb * 10 + 120).toInt()
        preampLabel.text = "プリアンプ: ${engine.dsp.preampDb} dB"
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
        eqBars.clear()
        eqValues.clear()
        eqContainer.removeAllViews()
        for (band in DspChain.BAND_FREQS.indices) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            val label = TextView(this)
            label.text = formatFreq(DspChain.BAND_FREQS[band])
            label.width = 140
            label.textSize = 11f
            label.setTextColor(Color.parseColor("#A7A7B3"))
            val bar = SeekBar(this)
            bar.max = 240
            bar.progress = (engine.dsp.getBandGain(band) * 10 + 120).toInt()
            bar.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val value = TextView(this)
            value.text = engine.dsp.getBandGain(band).toString()
            value.width = 90
            value.textSize = 11f
            value.setTextColor(Color.parseColor("#F2F2F5"))
            val b = band
            eqBars.add(bar)
            eqValues.add(value)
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
            for (band in DspChain.BAND_FREQS.indices) engine.dsp.setBandGain(band, 0.0)
            buildEqUi()
        }
    }

    private fun formatFreq(hz: Double): String =
        if (hz >= 1000) "${(hz / 1000).toInt()}k" else hz.toInt().toString()


    // ---------- Pages / navigation ----------

    private fun setupNav() {
        for ((i, b) in navButtons.withIndex()) {
            val idx = i
            b.setOnClickListener { showPage(idx) }
        }
        showPage(0)
    }

    private fun showPage(index: Int) {
        for ((i, page) in pages.withIndex()) {
            page.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        for ((i, b) in navButtons.withIndex()) {
            if (i == index) {
                b.setBackgroundResource(R.drawable.btn_primary_bg)
                b.setTextColor(Color.parseColor("#1A1208"))
            } else {
                b.setBackgroundResource(R.drawable.btn_ghost_bg)
                b.setTextColor(Color.parseColor("#F2F2F5"))
            }
        }
    }

    // ---------- Settings persistence ----------

    private fun loadSettings() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        try {
            val eq = prefs.getString("eq", null)
            if (eq != null) {
                val parts = eq.split(",")
                for (i in parts.indices) {
                    if (i < DspChain.BAND_FREQS.size) engine.dsp.setBandGain(i, parts[i].toDoubleOrNull() ?: 0.0)
                }
            }
            engine.dsp.preampDb = prefs.getFloat("preamp", 0f).toDouble()
            engine.dsp.balancePercent = prefs.getInt("balance", 0)
            engine.dsp.bassDb = prefs.getFloat("bass", 0f).toDouble()
            engine.dsp.trebleDb = prefs.getFloat("treble", 0f).toDouble()
            engine.dsp.bypass = prefs.getBoolean("bypass", false)
            engine.dsp.crossfeed = prefs.getBoolean("crossfeed", false)
            engine.dsp.limiter = prefs.getBoolean("limiter", true)
            engine.dsp.volumeGain = prefs.getFloat("volume", 1f).toDouble()
            engine.playbackSpeed = prefs.getFloat("speed", 1f)
            engine.floatOutput = prefs.getBoolean("floatOut", true)
            engine.ditherMode = prefs.getInt("ditherMode", if (prefs.getBoolean("dither", true)) 1 else 0)
            engine.dsp.stereoExpand = prefs.getFloat("expand", 0f).toDouble()
            engine.dsp.reverbPreset = prefs.getInt("reverb", 0)
            idxReverb = engine.dsp.reverbPreset
            engine.dsp.replayGainEnabled = prefs.getBoolean("rgEnabled", false)
            idxRate = prefs.getInt("idxRate", 0)
            engine.bitPerfect = prefs.getBoolean("bitPerfect", false)
            engine.forcedRateHz = when (idxRate) { 1 -> -1; 2 -> 48000; 3 -> 96000; 4 -> 192000; else -> 0 }
            idxBuffer = prefs.getInt("idxBuffer", 1)
            idxCutoff = prefs.getInt("idxCutoff", 2)
            idxFade = prefs.getInt("idxFade", 0)
            idxCrossfade = prefs.getInt("idxCrossfade", 0)
            idxMode = prefs.getInt("idxMode", 0)
            idxDriver = prefs.getInt("idxDriver", 0)
            engine.outputDriver = when (idxDriver) { 1 -> OutputDriver.AAUDIO; 2 -> OutputDriver.AUDIOTRACK; 3 -> OutputDriver.USB_EXCLUSIVE; else -> OutputDriver.AUTO }
            engine.bufferMultiplier = when (idxBuffer) { 0 -> 1; 2 -> 4; else -> 2 }
            engine.resamplerCutoff = when (idxCutoff) { 0 -> 0.90; 1 -> 0.95; 3 -> 0.99; else -> 0.97 }
            engine.fadeMs = when (idxFade) { 1 -> 250; 2 -> 1000; else -> 0 }
            crossfadeMs = when (idxCrossfade) { 1 -> 2000; 2 -> 5000; else -> 0 }
        } catch (e: Exception) { }
    }

    private fun saveSettings(ed: android.content.SharedPreferences.Editor) {
        val eq = (0 until DspChain.BAND_FREQS.size).joinToString(",") { engine.dsp.getBandGain(it).toString() }
        ed.putString("eq", eq)
        ed.putFloat("preamp", engine.dsp.preampDb.toFloat())
        ed.putInt("balance", engine.dsp.balancePercent)
        ed.putFloat("bass", engine.dsp.bassDb.toFloat())
        ed.putFloat("treble", engine.dsp.trebleDb.toFloat())
        ed.putBoolean("bypass", engine.dsp.bypass)
        ed.putBoolean("crossfeed", engine.dsp.crossfeed)
        ed.putBoolean("limiter", engine.dsp.limiter)
        ed.putFloat("volume", engine.dsp.volumeGain.toFloat())
        ed.putFloat("speed", engine.playbackSpeed)
        ed.putBoolean("floatOut", engine.floatOutput)
        ed.putInt("ditherMode", engine.ditherMode)
        ed.putFloat("expand", engine.dsp.stereoExpand.toFloat())
        ed.putInt("reverb", engine.dsp.reverbPreset)
        ed.putBoolean("rgEnabled", engine.dsp.replayGainEnabled)
        ed.putInt("idxRate", idxRate)
        ed.putBoolean("bitPerfect", engine.bitPerfect)
        ed.putInt("idxBuffer", idxBuffer)
        ed.putInt("idxCutoff", idxCutoff)
        ed.putInt("idxFade", idxFade)
        ed.putInt("idxCrossfade", idxCrossfade)
        ed.putInt("idxMode", idxMode)
        ed.putInt("idxDriver", idxDriver)
    }

    private fun applyEqPreset(pos: Int) {
        val presets = arrayOf(
            doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(4.0, 3.0, 2.0, 0.0, -1.0, 0.0, 2.0, 3.0, 4.0, 4.0),
            doubleArrayOf(3.0, 2.0, 1.0, 0.0, 1.0, 2.0, 2.0, 1.0, 0.0, 0.0),
            doubleArrayOf(3.0, 2.0, 1.0, 1.0, 0.0, 0.0, 1.0, 2.0, 3.0, 3.0),
            doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2.0, 3.0),
            doubleArrayOf(6.0, 5.0, 4.0, 2.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 2.0, 4.0, 5.0, 6.0),
            doubleArrayOf(-2.0, -1.0, 0.0, 2.0, 4.0, 4.0, 3.0, 2.0, 0.0, -1.0)
        )
        if (pos !in presets.indices) return
        val gains = presets[pos]
        for (i in gains.indices) {
            engine.dsp.setBandGain(i, gains[i])
            if (i < eqBars.size) {
                eqBars[i].progress = (gains[i] * 10 + 120).toInt()
                eqValues[i].text = gains[i].toString()
            }
        }
    }

    // ---------- Playback extras: volume / tempo / sleep / crossfade ----------

    private fun setupPlaybackExtras() {
        volumeBar.progress = (engine.dsp.volumeGain * 100).toInt()
        volumeLabel.text = "音量 (アプリ内 / DVC相当): ${(engine.dsp.volumeGain * 100).toInt()}%"
        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                engine.dsp.volumeGain = progress / 100.0
                volumeLabel.text = "音量 (アプリ内 / DVC相当): $progress%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { }
            override fun onStopTrackingTouch(sb: SeekBar?) { }
        })
        tempoBar.progress = ((engine.playbackSpeed - 0.5f) * 100).toInt()
        tempoLabel.text = "テンポ: ${engine.playbackSpeed}x"
        tempoBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val speed = 0.5f + progress / 100f
                engine.setSpeed(speed)
                tempoLabel.text = "テンポ: ${String.format("%.2f", speed)}x"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { }
            override fun onStopTrackingTouch(sb: SeekBar?) { }
        })
        val drvLabels = listOf("自動 (AAudio優先)", "AAudio (ネイティブ)", "AudioTrack", "USB排他 (UAC2ドライバー)")
        spinnerDriver.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, drvLabels)
        spinnerDriver.setSelection(idxDriver)
        spinnerDriver.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxDriver = pos
                engine.outputDriver = when (pos) {
                    1 -> OutputDriver.AAUDIO
                    2 -> OutputDriver.AUDIOTRACK
                    3 -> OutputDriver.USB_EXCLUSIVE
                    else -> OutputDriver.AUTO
                }
                if (pos == 3) requestUsbPermissionIfNeeded()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
        val xfLabels = listOf("なし", "2秒", "5秒")
        spinnerCrossfade.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, xfLabels)
        spinnerCrossfade.setSelection(idxCrossfade)
        spinnerCrossfade.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxCrossfade = pos
                crossfadeMs = when (pos) { 1 -> 2000; 2 -> 5000; else -> 0 }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
        val presetNames = listOf("カスタム", "フラット", "ロック", "ポップ", "ジャズ", "クラシック", "ベースブースト", "トレブルブースト", "ボーカル")
        spinnerEqPreset.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, presetNames)
        spinnerEqPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (pos > 0) applyEqPreset(pos)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
        expandBar.progress = (engine.dsp.stereoExpand * 100).toInt()
        expandLabel.text = "ステレオ拡張 (Stereo eXpansion): ${(engine.dsp.stereoExpand * 100).toInt()}%"
        expandBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                engine.dsp.stereoExpand = progress / 100.0
                expandLabel.text = "ステレオ拡張 (Stereo eXpansion): $progress%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { }
            override fun onStopTrackingTouch(sb: SeekBar?) { }
        })
        val reverbLabels = listOf("なし", "ルーム", "ホール")
        spinnerReverb.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, reverbLabels)
        spinnerReverb.setSelection(idxReverb)
        spinnerReverb.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                idxReverb = pos
                engine.dsp.reverbPreset = pos
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
        switchRg.isChecked = engine.dsp.replayGainEnabled
        switchRg.setOnCheckedChangeListener { _, checked -> engine.dsp.replayGainEnabled = checked }
        waveformView.onSeek = { frac ->
            val dur = engine.durationMs
            if (dur > 0) engine.seekTo((frac * dur).toLong())
        }
        val sleepLabels = listOf("なし", "15分", "30分", "60分")
        spinnerSleep.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sleepLabels)
        spinnerSleep.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                sleepRunnable?.let { uiHandler.removeCallbacks(it) }
                sleepRunnable = null
                if (pos > 0) {
                    val minutes = when (pos) { 1 -> 15L; 2 -> 30L; else -> 60L }
                    val r = Runnable {
                        engine.pause()
                        updatePlayButton()
                        Toast.makeText(this@MainActivity, "スリープタイマーで一時停止しました", Toast.LENGTH_SHORT).show()
                    }
                    sleepRunnable = r
                    uiHandler.postDelayed(r, minutes * 60_000L)
                    Toast.makeText(this@MainActivity, "スリープタイマー: $minutes 分", Toast.LENGTH_SHORT).show()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
    }

    // ---------- Queue / next / prev / crossfade ----------

    private fun peekNextIndex(auto: Boolean): Int {
        if (queueUris.isEmpty() || queueIndex < 0) return -1
        if (auto && repeatMode == 2) return queueIndex
        if (shuffleOn && queueUris.size > 1) {
            var n = queueIndex
            val rnd = java.util.Random()
            while (n == queueIndex) n = rnd.nextInt(queueUris.size)
            return n
        }
        val n = queueIndex + 1
        if (n < queueUris.size) return n
        return if (repeatMode == 1 || !auto) 0 else -1
    }

    private fun playNext(manual: Boolean) {
        val n = peekNextIndex(auto = !manual)
        if (n in queueUris.indices) playUri(queueUris[n], null)
    }

    private fun playPrev() {
        if (queueUris.isEmpty() || queueIndex < 0) return
        // Within the first 3 seconds, prev means "previous track"; later it restarts.
        if (engine.positionMs > 3000) {
            engine.seekTo(0)
            return
        }
        val n = if (queueIndex - 1 >= 0) queueIndex - 1 else queueUris.size - 1
        playUri(queueUris[n], null)
    }

    private fun startCrossfade(nextUri: Uri, nextIndex: Int) {
        crossfading = true
        val old = engine
        old.listener = null
        old.manualFade = true
        val neo = PlayerEngine(this)
        neo.adoptSettingsFrom(old)
        neo.manualFade = true
        neo.dsp.fadeGain = 0.0
        neo.listener = this
        engine = neo
        fadingEngine = old
        queueIndex = nextIndex
        currentUri = nextUri
        lyricsView.text = ""
        lyricsView.visibility = View.GONE
        waveformView.peaks = PeakScanner.cached(nextUri) ?: FloatArray(0)
        waveformView.progress = 0f
        PeakScanner.scan(this, nextUri) { peaks ->
            if (currentUri == nextUri) runOnUiThread { waveformView.peaks = peaks }
        }
        setMetadata(nextUri, null)
        neo.play(nextUri)
        PlaybackService.start(this, currentTitle)
        updatePlayButton()
        val total = crossfadeMs.toLong()
        var elapsed = 0L
        val step = 100L
        val r = object : Runnable {
            override fun run() {
                elapsed += step
                val t = (elapsed.toDouble() / total).coerceIn(0.0, 1.0)
                try { old.dsp.fadeGain = 1.0 - t } catch (e: Exception) { }
                try { neo.dsp.fadeGain = t } catch (e: Exception) { }
                if (elapsed < total) {
                    uiHandler.postDelayed(this, step)
                } else {
                    try { old.stop(); old.release() } catch (e: Exception) { }
                    if (fadingEngine === old) fadingEngine = null
                    neo.manualFade = false
                    crossfading = false
                    crossfadeRunnable = null
                }
            }
        }
        crossfadeRunnable = r
        uiHandler.postDelayed(r, step)
    }

    private fun cancelCrossfade() {
        crossfadeRunnable?.let { uiHandler.removeCallbacks(it) }
        crossfadeRunnable = null
        val old = fadingEngine
        fadingEngine = null
        if (old != null) {
            try { old.stop(); old.release() } catch (e: Exception) { }
        }
        if (crossfading) {
            engine.manualFade = false
            engine.dsp.fadeGain = 1.0
            crossfading = false
        }
    }

    // ---------- Metadata / art / search ----------

    private fun setMetadata(uri: Uri, fallbackTitle: String?) {
        var title: String? = null
        var artistLine = ""
        var art: android.graphics.Bitmap? = null
        try {
            val r = MediaMetadataRetriever()
            r.setDataSource(this, uri)
            title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
            val album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: ""
            artistLine = listOf(artist, album).filter { it.isNotBlank() }.joinToString(" — ")
            val pic = r.embeddedPicture
            if (pic != null) art = BitmapFactory.decodeByteArray(pic, 0, pic.size)
            r.release()
        } catch (e: Exception) { }
        currentTitle = title?.takeIf { it.isNotBlank() } ?: fallbackTitle ?: currentTitle.ifBlank { "再生中" }
        trackTitle.text = currentTitle
        trackArtist.text = artistLine
        if (art != null) artView.setImageBitmap(art) else artView.setImageDrawable(null)
    }

    private fun applySearch(q: String) {
        if (q.isBlank()) {
            displayUris = allUris
            listTracks.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, allNames)
            return
        }
        val idx = allNames.indices.filter { allNames[it].contains(q, ignoreCase = true) }
        displayUris = idx.map { allUris[it] }
        listTracks.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, idx.map { allNames[it] })
    }

    override fun onTagInfo(replayGainDb: Double?, lyrics: String?) {
        runOnUiThread {
            if (!lyrics.isNullOrBlank()) {
                lyricsView.text = "歌詞\n" + lyrics
                lyricsView.visibility = View.VISIBLE
            } else {
                lyricsView.text = ""
                lyricsView.visibility = View.GONE
            }
        }
    }

    // ---------- Visualizer ----------

    override fun onAudioSession(sessionId: Int) {
        if (sessionId <= 0) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        try {
            visualizer?.release()
            val v = Visualizer(sessionId)
            v.captureSize = Visualizer.getCaptureSizeRange()[1]
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(viz: Visualizer?, data: ByteArray?, rate: Int) { }
                override fun onFftDataCapture(viz: Visualizer?, data: ByteArray?, rate: Int) {
                    if (data != null) spectrumView.setFft(data)
                }
            }, Visualizer.getMaxCaptureRate() / 2, false, true)
            v.enabled = true
            visualizer = v
        } catch (e: Exception) {
            visualizer = null
        }
    }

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
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERM)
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
        allUris = uris
        allNames = names
        displayUris = uris
        listTracks.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        libraryChainInfo.text = "ライブラリ\n全楽曲 - ${uris.size}"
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
        cancelCrossfade()
        val qi = queueUris.indexOf(uri)
        if (qi >= 0) queueIndex = qi
        else {
            queueUris = listOf(uri)
            queueIndex = 0
        }
        currentUri = uri
        lyricsView.text = ""
        lyricsView.visibility = View.GONE
        waveformView.peaks = PeakScanner.cached(uri) ?: FloatArray(0)
        waveformView.progress = 0f
        PeakScanner.scan(this, uri) { peaks ->
            if (currentUri == uri) runOnUiThread { waveformView.peaks = peaks }
        }
        setMetadata(uri, title)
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

    override fun onChainInfo(chain: ChainInfo) {
        runOnUiThread {
            fidelityValue.text = chain.fidelityScore.toString()
            dspScoreValue.text = chain.dspScore.toString()
            driverStatus.text = "ステータス: アクティブ\n" +
                "サンプリング周波数: ${chain.outputRate} Hz\n" +
                "サンプルフォーマット: ${if (chain.outputFloat) "Float32" else "PCM16"}\n" +
                "レイテンシ: ${if (chain.latencyMs >= 0) "${chain.latencyMs}ms" else "-"}"
            chainContainer.removeAllViews()
            for ((index, node) in chain.nodes.withIndex()) {
                if (index > 0) {
                    val arrow = TextView(this)
                    arrow.text = "↓"
                    arrow.gravity = Gravity.CENTER
                    arrow.textSize = 14f
                    arrow.setTextColor(Color.parseColor("#6E6E7A"))
                    chainContainer.addView(arrow)
                }
                val title = TextView(this)
                title.text = node.title
                title.textSize = 15f
                title.setTextColor(Color.parseColor("#F2F2F5"))
                title.setTypeface(null, android.graphics.Typeface.BOLD)
                chainContainer.addView(title)
                val body = TextView(this)
                body.text = node.body
                body.textSize = 12.5f
                body.setTextColor(Color.parseColor("#A7A7B3"))
                chainContainer.addView(body)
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
        if (crossfadeMs > 0 && !crossfading && durationMs > 0 && positionMs > 0 &&
            durationMs - positionMs in 1..crossfadeMs.toLong()
        ) {
            val n = peekNextIndex(auto = true)
            if (n in queueUris.indices && n != queueIndex) {
                val nextUri = queueUris[n]
                runOnUiThread { startCrossfade(nextUri, n) }
                return
            }
        }
        runOnUiThread {
            if (durationMs > 0) waveformView.progress = positionMs.toFloat() / durationMs
            if (!seeking && durationMs > 0) {
                seekBar.progress = (positionMs * 1000 / durationMs).toInt().coerceIn(0, 1000)
            }
            timeLabel.text = "${formatTime(positionMs)} / ${formatTime(durationMs)}"
            updatePlayButton()
        }
    }

    override fun onEnded() {
        runOnUiThread {
            spectrumView.clearLevels()
            if (!crossfading) {
                val n = peekNextIndex(auto = true)
                if (n in queueUris.indices) {
                    playUri(queueUris[n], null)
                    return@runOnUiThread
                }
            }
            updatePlayButton()
            driverStatus.text = "ステータス: 非アクティブ\nサンプリング周波数: -\nサンプルフォーマット: -\nサンプルレート/フォーマットは再生状態の時のみ検出されます"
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
