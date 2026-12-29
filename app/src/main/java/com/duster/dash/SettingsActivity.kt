package com.duster.dash

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.duster.dash.service.ObdForegroundService
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("dash_prefs", MODE_PRIVATE) }

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        val currentMode = prefs.getString("ui_mode", "dark") ?: "dark"
        when (currentMode) {
            "light" -> setTheme(R.style.Theme_DusterDash_Light)
            "night" -> setTheme(R.style.Theme_DusterDash_Night)
            else    -> setTheme(R.style.Theme_DusterDash_Dark)
        }
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }

        val spinner = findViewById<Spinner>(R.id.spinnerDevices)
        val btManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        val bonded = try {
            btManager.adapter?.bondedDevices?.toList() ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }

        val labels = mutableListOf("Auto-detect (OBD / ELM327)")
        val macs = mutableListOf("")
        for (dev in bonded) {
            labels.add("${dev.name ?: "Unknown"} (${dev.address})")
            macs.add(dev.address)
        }

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter

        val savedMac = prefs.getString("device_mac", "") ?: ""
        val idx = macs.indexOf(savedMac)
        if (idx >= 0) spinner.setSelection(idx)

        val switchDemoMode = findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchDemoMode)
        switchDemoMode.isChecked = prefs.getBoolean("demo_mode", false)

        findViewById<Button>(R.id.btnNotificationAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        findViewById<Button>(R.id.btnSaveSettings).setOnClickListener {
            val selectedMac = macs[spinner.selectedItemPosition]
            val isDemo = switchDemoMode.isChecked
            prefs.edit()
                .putString("device_mac", selectedMac)
                .putBoolean("demo_mode", isDemo)
                .apply()
            val intent = Intent(this, ObdForegroundService::class.java).apply {
                putExtra("FORCE_RECONNECT", true)
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "Saved & updating OBD2 service...", Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<Button>(R.id.btnScanDtc).setOnClickListener {
            val intent = Intent(this, ObdForegroundService::class.java).apply {
                putExtra("ACTION", "SCAN_DTC")
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "Scanning OBD2 fault codes...", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnClearDtc).setOnClickListener {
            val intent = Intent(this, ObdForegroundService::class.java).apply {
                putExtra("ACTION", "CLEAR_DTC")
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "Clearing OBD2 fault codes...", Toast.LENGTH_SHORT).show()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ObdForegroundService.dtcResults.collect { result ->
                    findViewById<TextView>(R.id.tvDtcResults).text = result
                }
            }
        }
    }
}
