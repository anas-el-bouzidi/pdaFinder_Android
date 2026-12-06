package com.merjane.pdalocator

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class BleBackgroundService : Service() {

    companion object {
        private const val TAG = "BleService"
        private const val CHANNEL_ID = "pda_locator_channel"
        private const val NOTIFICATION_ID = 1
        private const val BEACON_NAME = "MARJANE_PDA_01"
        private const val RING_DURATION_MS = 10_000L
    }

    private var adapter: BluetoothAdapter? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var originalAdapterName: String? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var beaconRunning = false
    private var triggerScanRunning = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

        // Keep the CPU alive so scan callbacks aren't delayed in Doze
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pdalocator:ble").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startBeacon()
        startTriggerScan()
        return START_STICKY
    }

    override fun onDestroy() {
        stopTriggerScan()
        stopBeacon()
        Ringer.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    // ==================== BEACON (so the hunter can find this PDA) ====================

    private fun startBeacon() {
        if (beaconRunning) return
        val bt = adapter ?: return
        if (!bt.isEnabled) return

        try {
            if (hasConnectPermission()) {
                if (originalAdapterName == null) originalAdapterName = bt.name
                bt.name = BEACON_NAME
            }

            advertiser = bt.bluetoothLeAdvertiser
            if (advertiser == null) {
                Log.e(TAG, "BLE advertising not supported")
                return
            }

            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(false)
                .setTimeout(0)
                .build()

            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(true)
                .build()

            advertiser?.startAdvertising(settings, data, beaconCallback)
            beaconRunning = true
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to start beacon", e)
        }
    }

    private fun stopBeacon() {
        if (!beaconRunning) return
        try {
            advertiser?.stopAdvertising(beaconCallback)
            if (hasConnectPermission()) {
                originalAdapterName?.let { adapter?.name = it }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to stop beacon", e)
        }
        beaconRunning = false
    }

    private val beaconCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.d(TAG, "Beacon advertising started")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.e(TAG, "Beacon advertising failed: $errorCode")
            beaconRunning = false
        }
    }

    // ==================== TRIGGER SCAN (works with screen off) ====================

    private fun startTriggerScan() {
        if (triggerScanRunning) return
        val bt = adapter ?: return
        if (!bt.isEnabled) return

        scanner = bt.bluetoothLeScanner
        if (scanner == null) {
            Log.e(TAG, "BLE scanner unavailable")
            return
        }

        // A filter is REQUIRED: Android blocks unfiltered scans when the screen is off
        val filter = ScanFilter.Builder()
            .setManufacturerData(BleProtocol.MANUFACTURER_ID, BleProtocol.TRIGGER_PAYLOAD)
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .build()

        try {
            scanner?.startScan(listOf(filter), settings, triggerCallback)
            triggerScanRunning = true
            Log.d(TAG, "Trigger scan started")
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to scan", e)
        }
    }

    private fun stopTriggerScan() {
        if (!triggerScanRunning) return
        try {
            scanner?.stopScan(triggerCallback)
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission to stop scan", e)
        }
        triggerScanRunning = false
    }

    private val triggerCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            Log.d(TAG, "Ring trigger received")
            Ringer.start(this@BleBackgroundService, RING_DURATION_MS)
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Trigger scan failed: $errorCode")
            triggerScanRunning = false
        }
    }

    // ==================== HELPERS ====================

    private fun hasConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        else true

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PDA Locator",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Merjane PDA Locator")
            .setContentText("Beacon active · listening for ring requests")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
}