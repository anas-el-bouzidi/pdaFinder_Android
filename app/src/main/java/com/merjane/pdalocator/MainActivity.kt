package com.merjane.pdalocator

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "PDA_HUNTER"
        private const val TARGET_NAME_FRAGMENT = "MARJANE_PDA"
        private const val RSSI_HOT = -65
        private const val RSSI_WARM_MIN = -80
        private const val RADAR_RESET_DELAY_MS = 4000L
        private const val RING_TRIGGER_DURATION_MS = 6000L
        private const val RING_AUDIO_DURATION_MS = 10000L

        // RSSI smoothing: keep last N readings per device address, average before hot/warm/cold.
        // Warehouse has lots of metal/interference, so never trust a single reading.
        private const val RSSI_HISTORY_SIZE = 10

        private const val COLOR_HOT = "#F44336"
        private const val COLOR_WARM = "#FFC107"
        private const val COLOR_COLD = "#2196F3"
        private const val COLOR_IDLE = "#9E9E9E"

        // Target PDA number: radar and ring trigger only match this PDA's ID
        private const val DEFAULT_TARGET_PDA_ID = 0xFF  // 0xFF = ring all
    }

    private lateinit var statusText: TextView
    private lateinit var radarView: RadarView
    private lateinit var radarCaptionText: TextView
    private lateinit var targetPdaText: TextView
    private lateinit var ringTargetButton: Button
    private lateinit var startServiceButton: Button
    private lateinit var stopServiceButton: Button

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bleScanner: BluetoothLeScanner? = null
    private var isHunterScanning = false

    private var hunterAdvertiser: BluetoothLeAdvertiser? = null
    private var isRingTriggerActive = false

    // Target PDA number: 0xFF = ring all, otherwise only PDA with matching ID will ring
    private var targetPdaId: Int = DEFAULT_TARGET_PDA_ID

    // RSSI history per device address (key = address or device name when address unavailable).
    private val rssiHistory = mutableMapOf<String, MutableList<Int>>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val radarResetRunnable = Runnable { resetRadar() }
    private val stopRingTriggerRunnable = Runnable { stopRingTrigger() }

    private val requiredPermissions: Array<String> by lazy {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            perms.add(Manifest.permission.BLUETOOTH)
            perms.add(Manifest.permission.BLUETOOTH_ADMIN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        // ACCESS_BACKGROUND_LOCATION removed: on Android 11+ it can't be requested
        // together with the other permissions (the whole request fails), and a
        // foreground service doesn't need it.
        perms.toTypedArray()
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        if (allGranted) {
            statusText.text = "Status: Permissions OK — ready."
            startHunterRadar()
        } else {
            statusText.text = "Status: Missing permissions — some features disabled."
            Toast.makeText(
                this,
                "Some permissions were denied. BLE features may not work correctly.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter
        requestAllPermissions()
    }

    override fun onResume() {
        super.onResume()
        if (hasAllPermissions() && bluetoothAdapter?.isEnabled == true) {
            startHunterRadar()
        }
    }

    override fun onPause() {
        super.onPause()
        stopHunterRadar()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopHunterRadar()
        if (isRingTriggerActive) stopRingTrigger()
        mainHandler.removeCallbacksAndMessages(null)
        // Don't call Ringer.stop() here: the service may be ringing on its own
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(32, 64, 32, 32)
            setBackgroundColor(Color.WHITE)
        }

        val titleText = TextView(this).apply {
            text = "\uD83D\uDCE1 Marjane PDA Locator"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }

        statusText = TextView(this).apply {
            text = "Status: Initializing\u2026"
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 16)
        }

        radarView = RadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = 8
                bottomMargin = 8
            }
        }

        radarCaptionText = TextView(this).apply {
            text = "SEARCHING..."
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(COLOR_IDLE))
            setPadding(0, 8, 0, 16)
        }

        targetPdaText = TextView(this).apply {
            text = "Target PDA: ${if (targetPdaId == 0xFF) "ALL" else targetPdaId}"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#666666"))
            setPadding(0, 4, 0, 4)
        }

        ringTargetButton = Button(this).apply {
            text = "\uD83D\uDD14 Ring Target PDA"
            textSize = 16f
            setOnClickListener { onRingTargetClicked() }
        }

        startServiceButton = Button(this).apply {
            text = "Start Beacon Service"
            textSize = 16f
            setOnClickListener { onStartServiceClicked() }
        }

        stopServiceButton = Button(this).apply {
            text = "Stop Beacon Service"
            textSize = 16f
            setOnClickListener { onStopServiceClicked() }
        }

        root.addView(titleText)
        root.addView(statusText)
        root.addView(radarView)
        root.addView(radarCaptionText)
        root.addView(targetPdaText)
        root.addView(ringTargetButton)
        root.addView(startServiceButton)
        root.addView(stopServiceButton)

        setContentView(root)
    }

    private fun onStartServiceClicked() {
        if (!hasAllPermissions()) {
            requestAllPermissions()
            Toast.makeText(this, "Grant permissions first", Toast.LENGTH_SHORT).show()
            return
        }
        val serviceIntent = Intent(this, BleBackgroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(this, serviceIntent)
        } else {
            startService(serviceIntent)
        }
        statusText.text = "Status: Beacon ACTIVE (broadcasting MARJANE_PDA_01)"
        Toast.makeText(this, "Beacon service started", Toast.LENGTH_SHORT).show()
    }

    private fun onStopServiceClicked() {
        stopService(Intent(this, BleBackgroundService::class.java))
        statusText.text = "Status: Beacon stopped."
        Toast.makeText(this, "Beacon service stopped", Toast.LENGTH_SHORT).show()
    }

    private fun hasAllPermissions(): Boolean =
        requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestAllPermissions() {
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            statusText.text = "Status: Permissions OK — ready."
            startHunterRadar()
        }
    }

    // ==================== HUNTER SCAN (foreground only) ====================

    private fun startHunterRadar() {
        if (isHunterScanning) return
        if (!hasAllPermissions()) return

        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) {
            statusText.text = "Status: Bluetooth is OFF. Please enable it."
            return
        }

        bleScanner = adapter.bluetoothLeScanner
        if (bleScanner == null) {
            statusText.text = "Status: BLE scanner unavailable on this device."
            return
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            bleScanner?.startScan(null, settings, hunterScanCallback)
            isHunterScanning = true
            statusText.text = "Status: Beacon idle \u00b7 Hunter radar scanning\u2026"
            Log.d(TAG, "Hunter radar scan started")
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to start scan", e)
            statusText.text = "Status: Missing BLE permission."
        }
    }

    private fun stopHunterRadar() {
        if (!isHunterScanning) return
        try {
            bleScanner?.stopScan(hunterScanCallback)
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to stop scan", e)
        }
        isHunterScanning = false
    }

    private val hunterScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            // 1) Ring trigger: matched on manufacturer data (the packet has no name)
            val mfr = result.scanRecord?.getManufacturerSpecificData(BleProtocol.MANUFACTURER_ID)
            val ringTargetId: Int = if (mfr != null && mfr.size >= 2 && mfr[0] == BleProtocol.CMD_RING) {
                // New payload: [CMD_RING, targetId]
                (mfr[1].toInt() and 0xFF).toInt()
            } else if (mfr != null && mfr.contentEquals(BleProtocol.TRIGGER_PAYLOAD)) {
                // Legacy payload: ring all PDAs
                DEFAULT_TARGET_PDA_ID
            } else {
                -1
            }
            if (ringTargetId >= 0) {
                // Only ring if targetPdaId is 0xFF (ring all) or matches this PDA's ID
                val pdaId = PdaConfig.getPdaId(applicationContext)
                if (ringTargetId == DEFAULT_TARGET_PDA_ID || pdaId == ringTargetId) {
                    runOnUiThread {
                        statusText.text = "\uD83D\uDD14 RINGING! Someone is looking for this PDA!"
                        Ringer.start(this@MainActivity, RING_AUDIO_DURATION_MS)
                    }
                } else {
                    Log.d(TAG, "Ring trigger ignored: targetId=$ringTargetId but this PDA is $pdaId")
                }
                return
            }

            // 2) Normal radar logic: needs a name
            val deviceName = try {
                result.scanRecord?.deviceName ?: result.device?.name
            } catch (e: SecurityException) {
                null
            } ?: return

            if (deviceName.contains(TARGET_NAME_FRAGMENT, ignoreCase = true)) {
                val rssi = result.rssi
                val addressSeed = try {
                    result.device?.address
                } catch (e: SecurityException) {
                    null
                } ?: deviceName

                // Filter radar by target PDA ID: only show the selected PDA
                val beaconPdaId = try {
                    // Extract PDA ID from device name like "MARJANE_PDA_01"
                    val name = deviceName
                    if (name.contains(TARGET_NAME_FRAGMENT, ignoreCase = true)) {
                        val idx = name.lastIndexOf('_')
                        if (idx > 0) {
                            name.substring(idx + 1).toIntOrNull() ?: 0
                        } else 0
                    } else 0
                } catch (e: Exception) {
                    0
                }

                // Show only if targetPdaId is 0xFF (all) or matches this beacon's PDA ID
                if (targetPdaId == 0xFF || beaconPdaId == targetPdaId) {
                    runOnUiThread { updateRadar(rssi, deviceName, addressSeed) }
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Hunter scan failed with code $errorCode")
            runOnUiThread {
                statusText.text = "Status: Scan failed (code $errorCode)"
            }
        }
    }

    /** Returns a smoothed RSSI for `address` by averaging the last N readings. */
    private fun smoothedRssi(address: String, rssi: Int): Int {
        val history = rssiHistory.getOrPut(address) { mutableListOf() }
        history.add(rssi)
        if (history.size > RSSI_HISTORY_SIZE) {
            history.removeAt(0)
        }
        return history.sum() / history.size
    }

    private fun updateRadar(rssi: Int, deviceName: String, addressSeed: String) {
        mainHandler.removeCallbacks(radarResetRunnable)

        val smoothed = smoothedRssi(addressSeed, rssi)

        val (colorHex, label) = when {
            smoothed > RSSI_HOT -> COLOR_HOT to "\uD83D\uDD25 HOT! Target within 2m"
            smoothed in RSSI_WARM_MIN..RSSI_HOT -> COLOR_WARM to "\uD83C\uDF24\uFE0F WARM! Target in Aisle"
            else -> COLOR_COLD to "\u2744\uFE0F COLD! Move closer"
        }

        val color = Color.parseColor(colorHex)
        radarCaptionText.setTextColor(color)
        radarCaptionText.text = "$label\n($deviceName \u00b7 ${smoothed}dBm)"
        radarView.updateTarget(smoothed, addressSeed, color)

        mainHandler.postDelayed(radarResetRunnable, RADAR_RESET_DELAY_MS)
    }

    private fun resetRadar() {
        radarCaptionText.setTextColor(Color.parseColor(COLOR_IDLE))
        radarCaptionText.text = "SEARCHING..."
        radarView.clearTarget()
        // Drop stale history so a re-appearance starts from a fresh average.
        rssiHistory.clear()
    }

    // ==================== RING TRIGGER (hunter side) ====================

    private fun onRingTargetClicked() {
        if (isRingTriggerActive) return

        if (!hasAllPermissions()) {
            requestAllPermissions()
            Toast.makeText(this, "Grant permissions first", Toast.LENGTH_SHORT).show()
            return
        }

        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) {
            Toast.makeText(this, "Bluetooth is off", Toast.LENGTH_SHORT).show()
            return
        }

        hunterAdvertiser = adapter.bluetoothLeAdvertiser
        if (hunterAdvertiser == null) {
            Toast.makeText(this, "This device can't advertise BLE", Toast.LENGTH_SHORT).show()
            return
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .build()

        val data = AdvertiseData.Builder()
            .addManufacturerData(BleProtocol.MANUFACTURER_ID, BleProtocol.ringPayload(targetPdaId))
            .setIncludeDeviceName(false)
            .build()

        try {
            hunterAdvertiser?.startAdvertising(settings, data, ringAdvertiseCallback)
            isRingTriggerActive = true
            ringTargetButton.isEnabled = false
            ringTargetButton.text = "Ringing target\u2026"
            mainHandler.postDelayed(stopRingTriggerRunnable, RING_TRIGGER_DURATION_MS)
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to send ring trigger", e)
            Toast.makeText(this, "Missing BLE advertise permission", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopRingTrigger() {
        mainHandler.removeCallbacks(stopRingTriggerRunnable)
        try {
            hunterAdvertiser?.stopAdvertising(ringAdvertiseCallback)
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to stop ring trigger", e)
        }
        isRingTriggerActive = false
        ringTargetButton.isEnabled = true
        ringTargetButton.text = "\uD83D\uDD14 Ring Target PDA"
    }

    private val ringAdvertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.d(TAG, "Ring trigger advertising started")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.e(TAG, "Ring trigger advertising failed, error code: $errorCode")
            runOnUiThread {
                Toast.makeText(this@MainActivity, "Ring trigger failed to send", Toast.LENGTH_SHORT).show()
                stopRingTrigger()
            }
        }
    }
}