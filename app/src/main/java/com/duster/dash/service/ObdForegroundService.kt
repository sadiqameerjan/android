package com.duster.dash.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

data class DusterTelemetry(
    val isConnected: Boolean = false,
    val statusText: String = "Searching for ELM327...",
    val speedKmh: Int = 0,
    val rpm: Float = 0f,
    val coolantCelsius: Int = 40,
    val boostPsi: Float = 0f,
    val engineLoadPercent: Int = 0
)

class ObdForegroundService : LifecycleService() {

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val CHANNEL_ID = "duster_obd_channel"
        private const val NOTIF_ID = 101

        private val _telemetry = MutableStateFlow(DusterTelemetry())
        val telemetry: StateFlow<DusterTelemetry> = _telemetry

        private val _dtcResults = MutableStateFlow("No DTC scan performed yet")
        val dtcResults: StateFlow<String> = _dtcResults
    }

    private var socket: BluetoothSocket? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null
    private var pollingJob: Job? = null
    private var baroKpa: Int = 101

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Starting OBD2 service..."))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.getStringExtra("ACTION")
        if (action == "SCAN_DTC") {
            lifecycleScope.launch(Dispatchers.IO) { performScanDtc() }
            return START_STICKY
        } else if (action == "CLEAR_DTC") {
            lifecycleScope.launch(Dispatchers.IO) { performClearDtc() }
            return START_STICKY
        }

        val forceReconnect = intent?.getBooleanExtra("FORCE_RECONNECT", false) ?: false
        if (forceReconnect) {
            pollingJob?.cancel()
            closeSocket()
        }
        val prefs = getSharedPreferences("dash_prefs", MODE_PRIVATE)
        val savedMac = prefs.getString("device_mac", "")
        val isDemo = prefs.getBoolean("demo_mode", false)

        if (pollingJob?.isActive != true) {
            pollingJob = lifecycleScope.launch(Dispatchers.IO) {
                if (isDemo) {
                    demoSimulationLoop()
                } else {
                    connectionLoop(savedMac)
                }
            }
        }
        return START_STICKY
    }

    private suspend fun performScanDtc() {
        val isDemo = getSharedPreferences("dash_prefs", MODE_PRIVATE).getBoolean("demo_mode", false)
        if (isDemo) {
            delay(800)
            _dtcResults.value = "Demo Mode Scan:\n- P0299: Turbocharger/Supercharger A Underboost\n- P0115: Engine Coolant Temperature Sensor 1 Circuit"
            return
        }

        if (socket?.isConnected != true) {
            _dtcResults.value = "Error: OBD adapter not connected."
            return
        }

        try {
            _dtcResults.value = "Scanning ECU for diagnostic trouble codes..."
            val raw = sendCommand("03")
            val codes = parseDtcResponse(raw)
            if (codes.isEmpty()) {
                _dtcResults.value = "Scan complete: No fault codes found (System OK)."
            } else {
                _dtcResults.value = "Scan complete. Found ${codes.size} DTC(s):\n" + codes.joinToString("\n") { "- $it" }
            }
        } catch (e: Exception) {
            _dtcResults.value = "Scan failed: ${e.localizedMessage}"
        }
    }

    private suspend fun performClearDtc() {
        val isDemo = getSharedPreferences("dash_prefs", MODE_PRIVATE).getBoolean("demo_mode", false)
        if (isDemo) {
            delay(600)
            _dtcResults.value = "Demo Mode: All fault codes cleared successfully."
            return
        }

        if (socket?.isConnected != true) {
            _dtcResults.value = "Error: OBD adapter not connected."
            return
        }

        try {
            _dtcResults.value = "Clearing ECU fault codes..."
            val raw = sendCommand("04")
            if (raw.contains("44") || raw.contains("OK")) {
                _dtcResults.value = "Fault codes cleared successfully from ECU."
            } else {
                _dtcResults.value = "Clear response: $raw (Command executed)"
            }
        } catch (e: Exception) {
            _dtcResults.value = "Clear failed: ${e.localizedMessage}"
        }
    }

    private fun parseDtcResponse(response: String): List<String> {
        val dtcs = mutableListOf<String>()
        val clean = response.replace(" ", "").uppercase()
        val idx = clean.indexOf("43")
        if (idx == -1) return emptyList()

        val data = clean.substring(idx + 2)
        var i = 0
        while (i + 3 < data.length) {
            val chunk = data.substring(i, i + 4)
            if (chunk == "0000" || chunk.length < 4) {
                i += 4
                continue
            }
            val b1 = chunk.substring(0, 2).toIntOrNull(16) ?: 0
            val b2 = chunk.substring(2, 4).toIntOrNull(16) ?: 0

            if (b1 == 0 && b2 == 0) {
                i += 4
                continue
            }

            val typeChar = when (b1 and 0xC0) {
                0x00 -> 'P'
                0x40 -> 'C'
                0x80 -> 'B'
                else -> 'U'
            }
            val d1 = (b1 and 0x30) shr 4
            val d2 = b1 and 0x0F
            val d3 = (b2 and 0xF0) shr 4
            val d4 = b2 and 0x0F

            val code = "$typeChar$d1$d2$d3$d4"
            dtcs.add(code)
            i += 4
        }
        return dtcs
    }

    private suspend fun demoSimulationLoop() {
        updateStatus(true, "Demo Simulation Mode active")
        updateNotification("Demo Simulation Active")

        var time = 0f
        while (currentCoroutineContext().isActive) {
            time += 0.1f
            val speedVal = ((kotlin.math.sin(time * 0.5f) + 1.0f) * 60.0f).toInt().coerceIn(0, 180)
            val rpmVal = (0.8f + (speedVal / 180f) * 3.7f + (kotlin.math.sin(time * 3.0f) * 0.2f)).coerceIn(0.8f, 5.5f)
            val boostVal = ((kotlin.math.cos(time * 1.5f) * 12f) + (speedVal / 20f)).toFloat().coerceIn(-5f, 25f)
            
            val coolantCycle = (time % 45f)
            val coolantVal = if (coolantCycle in 28f..38f) {
                112
            } else if (coolantCycle < 28f) {
                (50 + (coolantCycle / 28f) * 40).toInt()
            } else {
                90
            }

            val loadVal = (20f + (rpmVal / 5f) * 60f + (kotlin.math.max(0f, boostVal) * 1.5f)).toInt().coerceIn(0, 100)

            _telemetry.value = DusterTelemetry(
                isConnected = true,
                statusText = "Demo Simulation Mode active",
                speedKmh = speedVal,
                rpm = rpmVal,
                coolantCelsius = coolantVal,
                boostPsi = boostVal,
                engineLoadPercent = loadVal
            )

            delay(100)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectionLoop(savedMac: String?) {
        val btManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        val adapter: BluetoothAdapter? = btManager.adapter

        while (currentCoroutineContext().isActive) {
            try {
                if (adapter == null || !adapter.isEnabled) {
                    updateStatus(false, "Bluetooth disabled on stereo")
                    delay(4000)
                    continue
                }

                val device = if (!savedMac.isNullOrEmpty()) {
                    adapter.bondedDevices.firstOrNull { it.address == savedMac }
                } else {
                    adapter.bondedDevices.firstOrNull {
                        val name = it.name?.uppercase() ?: ""
                        name.contains("OBD") || name.contains("ELM") || name.contains("VLINK")
                    }
                }

                if (device == null) {
                    updateStatus(false, "Pair ELM327 in Android Bluetooth settings")
                    delay(5000)
                    continue
                }

                updateStatus(false, "Connecting to ${device.name}...")
                socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket?.connect()

                inputStream = socket?.inputStream
                outputStream = socket?.outputStream

                if (initializeElm327()) {
                    updateStatus(true, "OBD adapter connected")
                    updateNotification("Connected to ${device.name}")
                    pollDusterPids()
                }
            } catch (e: Exception) {
                updateStatus(false, "OBD disconnected. Retrying...")
                closeSocket()
                delay(3000)
            }
        }
    }

    private suspend fun initializeElm327(): Boolean {
        val initCommands = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATSP0")
        for (cmd in initCommands) {
            sendCommand(cmd)
            delay(if (cmd == "ATZ") 800 else 150)
        }
        val baroResp = sendCommand("0133")
        parseSingleByte(baroResp, "4133")?.let { baroKpa = it }
        return true
    }

    private suspend fun pollDusterPids() {
        var cycle = 0
        while (currentCoroutineContext().isActive && socket?.isConnected == true) {
            val rpmRaw = sendCommand("010C")
            val rpmVal = parseRpm(rpmRaw) ?: _telemetry.value.rpm

            val speedRaw = sendCommand("010D")
            val speedVal = parseSingleByte(speedRaw, "410D") ?: _telemetry.value.speedKmh

            var boostVal = _telemetry.value.boostPsi
            var coolantVal = _telemetry.value.coolantCelsius
            var loadVal = _telemetry.value.engineLoadPercent

            if (cycle % 2 == 0) {
                val loadRaw = sendCommand("0104")
                parseSingleByte(loadRaw, "4104")?.let { loadByte ->
                    loadVal = (loadByte * 100) / 255
                }
            }

            if (cycle % 3 == 0) {
                val mapRaw = sendCommand("010B")
                parseSingleByte(mapRaw, "410B")?.let { mapKpa ->
                    val gaugeKpa = (mapKpa - baroKpa).coerceAtLeast(0)
                    boostVal = gaugeKpa * 0.145038f
                }
            }

            if (cycle % 15 == 0) {
                val coolantRaw = sendCommand("0105")
                parseSingleByte(coolantRaw, "4105")?.let { rawTemp ->
                    coolantVal = rawTemp - 40
                }
            }

            _telemetry.value = _telemetry.value.copy(
                isConnected = true,
                statusText = "OBD adapter connected",
                speedKmh = speedVal,
                rpm = rpmVal,
                boostPsi = boostVal,
                coolantCelsius = coolantVal,
                engineLoadPercent = loadVal
            )

            cycle = (cycle + 1) % 30
            delay(40)
        }
    }

    @Throws(IOException::class)
    private fun sendCommand(cmd: String): String {
        val out = outputStream ?: throw IOException("Output stream null")
        val inp = inputStream ?: throw IOException("Input stream null")

        out.write("$cmd\r".toByteArray(Charsets.US_ASCII))
        out.flush()

        val sb = StringBuilder()
        var byteRead: Int
        while (inp.read().also { byteRead = it } != -1) {
            val ch = byteRead.toChar()
            if (ch == '>') break
            sb.append(ch)
        }
        return sb.toString()
            .replace("\r", "")
            .replace("\n", "")
            .replace(" ", "")
            .trim()
            .uppercase()
    }

    private fun parseRpm(response: String): Float? {
        val idx = response.indexOf("410C")
        if (idx == -1 || response.length < idx + 8) return null
        val a = response.substring(idx + 4, idx + 6).toIntOrNull(16) ?: return null
        val b = response.substring(idx + 6, idx + 8).toIntOrNull(16) ?: return null
        return (((256 * a) + b) / 4f) / 1000f
    }

    private fun parseSingleByte(response: String, header: String): Int? {
        val idx = response.indexOf(header)
        if (idx == -1 || response.length < idx + 6) return null
        return response.substring(idx + 4, idx + 6).toIntOrNull(16)
    }

    private fun updateStatus(connected: Boolean, text: String) {
        _telemetry.value = _telemetry.value.copy(isConnected = connected, statusText = text)
    }

    private fun closeSocket() {
        try { inputStream?.close() } catch (_: Exception) {}
        try { outputStream?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Duster OBD2 Telemetry", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(content: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Renault Duster Dashboard")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(content: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(content))
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        closeSocket()
        super.onDestroy()
    }
}
