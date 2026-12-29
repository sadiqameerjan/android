package com.duster.dash

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.duster.dash.service.MediaNotificationListener
import com.duster.dash.service.ObdForegroundService
import com.duster.dash.ui.DialView
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("dash_prefs", MODE_PRIVATE) }
    private var activeMediaController: MediaController? = null
    private val toneGenerator by lazy { android.media.ToneGenerator(android.media.AudioManager.STREAM_ALARM, 100) }
    private var lastWarningBeepTime = 0L

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { startObdService() }

    override fun onCreate(savedInstanceState: Bundle?) {
        val currentMode = prefs.getString("ui_mode", "dark") ?: "dark"
        when (currentMode) {
            "light" -> setTheme(R.style.Theme_DusterDash_Light)
            "night" -> setTheme(R.style.Theme_DusterDash_Night)
            else    -> setTheme(R.style.Theme_DusterDash_Dark)
        }

        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyWindowBrightness(currentMode)

        val tvObdStatus = findViewById<TextView>(R.id.tvObdStatus)
        val tvCoolantAlert = findViewById<TextView>(R.id.tvCoolantAlert)
        val dialBoost = findViewById<DialView>(R.id.dialBoost)
        val dialSpeed = findViewById<DialView>(R.id.dialSpeed)
        val dialRpm = findViewById<DialView>(R.id.dialRpm)
        val dialCoolant = findViewById<DialView>(R.id.dialCoolant)

        // Theme toggle buttons
        val btnLight = findViewById<Button>(R.id.btnLight)
        val btnDark = findViewById<Button>(R.id.btnDark)
        val btnNight = findViewById<Button>(R.id.btnNight)

        btnLight.isSelected = (currentMode == "light")
        btnDark.isSelected = (currentMode == "dark")
        btnNight.isSelected = (currentMode == "night")

        btnLight.setOnClickListener { switchMode("light") }
        btnDark.setOnClickListener { switchMode("dark") }
        btnNight.setOnClickListener { switchMode("night") }

        // Bottom Navigation Buttons
        findViewById<Button>(R.id.btnHome).setOnClickListener {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(homeIntent)
        }

        findViewById<Button>(R.id.btnMaps).setOnClickListener {
            val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))
            startActivity(mapIntent)
        }

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Media Controls
        findViewById<ImageButton>(R.id.btnPrev).setOnClickListener {
            activeMediaController?.transportControls?.skipToPrevious()
        }
        findViewById<ImageButton>(R.id.btnNext).setOnClickListener {
            activeMediaController?.transportControls?.skipToNext()
        }
        findViewById<ImageButton>(R.id.btnPlayPause).setOnClickListener {
            val state = activeMediaController?.playbackState?.state
            if (state == PlaybackState.STATE_PLAYING) {
                activeMediaController?.transportControls?.pause()
            } else {
                activeMediaController?.transportControls?.play()
            }
        }

        setupMediaSession()
        checkBluetoothPermissionsAndStart()

        // Collect live OBD2 telemetry
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ObdForegroundService.telemetry.collect { data ->
                    tvObdStatus.text = data.statusText
                    dialSpeed.setValue(data.speedKmh.toFloat())
                    dialRpm.setValue(data.rpm)
                    dialBoost.setValue(data.boostPsi)
                    dialCoolant.setValue(data.coolantCelsius.toFloat())
                    findViewById<TextView>(R.id.tvEngineLoadVal).text = "${data.engineLoadPercent}%"
                    findViewById<ProgressBar>(R.id.progressEngineLoad).progress = data.engineLoadPercent

                    if (data.coolantCelsius >= 110) {
                        tvCoolantAlert.text = "WARNING: High Coolant Temp (${data.coolantCelsius} °C)!"
                        tvCoolantAlert.setTextColor(Color.RED)

                        val currentTime = System.currentTimeMillis()
                        if (currentTime - lastWarningBeepTime > 3000) {
                            try {
                                toneGenerator.startTone(android.media.ToneGenerator.TONE_CDMA_HIGH_PBX_L, 300)
                            } catch (_: Exception) {}
                            lastWarningBeepTime = currentTime
                        }

                        val isFlashOn = (currentTime / 300) % 2 == 0L
                        tvCoolantAlert.alpha = if (isFlashOn) 1.0f else 0.2f
                    } else {
                        tvCoolantAlert.text = "Coolant normal. Warning above 110 °C"
                        tvCoolantAlert.alpha = 1.0f
                        val tv = android.util.TypedValue()
                        theme.resolveAttribute(R.attr.dashTextPrimary, tv, true)
                        tvCoolantAlert.setTextColor(tv.data)
                    }
                }
            }
        }
    }

    private fun setupMediaSession() {
        try {
            val msm = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            val listener = ComponentName(this, MediaNotificationListener::class.java)
            val controllers = msm.getActiveSessions(listener)
            if (controllers.isNotEmpty()) {
                attachController(controllers[0])
            }
            msm.addOnActiveSessionsChangedListener({ list ->
                if (!list.isNullOrEmpty()) attachController(list[0])
            }, listener)
        } catch (_: SecurityException) {
            // Notification access not yet granted in Settings
        }
    }

    private fun attachController(controller: MediaController) {
        activeMediaController = controller
        updateMediaUi(controller.metadata, controller.playbackState)
        controller.registerCallback(object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                updateMediaUi(metadata, controller.playbackState)
            }
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                updateMediaUi(controller.metadata, state)
            }
        })
    }

    private fun updateMediaUi(metadata: MediaMetadata?, state: PlaybackState?) {
        val tvTitle = findViewById<TextView>(R.id.tvSongTitle)
        val tvArtistAlbum = findViewById<TextView>(R.id.tvArtistAlbum)
        val btnPlayPause = findViewById<ImageButton>(R.id.btnPlayPause)
        val progress = findViewById<ProgressBar>(R.id.progressSong)

        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "No track playing"
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val pos = state?.position ?: 0L

        tvTitle.text = title
        tvArtistAlbum.text = listOf(artist, album).filter { it.isNotBlank() }.joinToString(" · ")
        if (duration > 0) {
            progress.progress = ((pos * 100) / duration).toInt().coerceIn(0, 100)
        }

        val isPlaying = state?.state == PlaybackState.STATE_PLAYING
        btnPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow)
    }

    private fun checkBluetoothPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
            val missing = needed.any {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing) {
                btPermissionLauncher.launch(needed)
                return
            }
        }
        startObdService()
    }

    private fun startObdService() {
        val intent = Intent(this, ObdForegroundService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun switchMode(mode: String) {
        if (prefs.getString("ui_mode", "dark") == mode) return
        prefs.edit().putString("ui_mode", mode).apply()
        recreate()
    }

    private fun applyWindowBrightness(mode: String) {
        val params = window.attributes
        params.screenBrightness = if (mode == "night") 0.25f else -1.0f
        window.attributes = params
    }
}
