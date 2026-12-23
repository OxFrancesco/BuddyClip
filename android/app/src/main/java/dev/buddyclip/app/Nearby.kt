package dev.buddyclip.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat

/**
 * Feels for paired devices close by over Bluetooth while the app is open. Each one advertises a
 * code that changes every quarter of an hour and that only paired devices can recognise.
 */
@SuppressLint("MissingPermission")
class Nearby(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var on = false
    private var seen = emptySet<String>()

    private val advertising = object : AdvertiseCallback() {}
    private val scanning = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            for (id in result.scanRecord?.serviceUuids.orEmpty()) {
                val uuid = id.uuid.toString()
                if (uuid in seen) SyncRepository.heard(uuid, result.rssi)
            }
        }
    }
    private val renew = Runnable { if (on) SyncRepository.askForBeacons() }

    fun start() {
        if (on || !allowed(context) || adapter?.isEnabled != true) return
        on = true
        SyncRepository.onBeacons = ::use
        SyncRepository.askForBeacons()
    }

    fun stop() {
        if (!on) return
        on = false
        SyncRepository.onBeacons = null
        main.removeCallbacks(renew)
        quiet()
    }

    private fun quiet() {
        runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertising) }
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanning) }
    }

    /** [codes] starts with our own, then every code a paired device may be using. */
    private fun use(codes: List<String>, untilMs: Long) {
        main.post {
            if (!on || codes.isEmpty()) return@post
            quiet()
            seen = codes.drop(1).toSet()
            runCatching {
                adapter?.bluetoothLeAdvertiser?.startAdvertising(
                    AdvertiseSettings.Builder()
                        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                        .setConnectable(false)
                        .build(),
                    AdvertiseData.Builder().addServiceUuid(ParcelUuid.fromString(codes.first())).build(),
                    advertising,
                )
            }
            if (seen.isNotEmpty()) {
                runCatching {
                    adapter?.bluetoothLeScanner?.startScan(
                        seen.map { ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(it)).build() },
                        ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                        scanning,
                    )
                }
            }
            main.removeCallbacks(renew)
            main.postDelayed(renew, (untilMs - System.currentTimeMillis()).coerceIn(10_000, 900_000))
        }
    }

    companion object {
        val permissions: Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        fun allowed(context: Context) = permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }
}
