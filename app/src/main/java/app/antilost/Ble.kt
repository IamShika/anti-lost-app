package app.antilost

import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.security.MessageDigest

/**
 * Bluetooth Low Energy presence. Each phone broadcasts a short private ID made from its
 * Firebase user id, and listens only for its partner's ID. No connection, no pairing in
 * Android's Bluetooth settings. The signal strength (RSSI, in dBm) tells roughly how close.
 */
@Suppress("MissingPermission") // permissions are checked on the setup screen
object Ble {
    // Fixed ID for this app's broadcasts (random, not registered anywhere).
    private val SERVICE = ParcelUuid.fromString("6f1c2a52-6d5e-4b0e-9a57-3c1c7f9e2b41")

    /** 8 bytes from a hash of the user id: stable, and does not reveal the id itself. */
    fun token(uid: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(uid.toByteArray()).copyOf(8)

    private fun adapter(ctx: Context) = ctx.getSystemService(BluetoothManager::class.java)?.adapter

    /** Start broadcasting this phone's ID. Returns a handle for stopAdvertising, or null if not possible. */
    fun startAdvertising(ctx: Context, myUid: String): AdvertiseCallback? {
        val advertiser = adapter(ctx)?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser ?: return null
        val callback = object : AdvertiseCallback() {}
        return try {
            advertiser.startAdvertising(
                AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                    .setConnectable(false)
                    .build(),
                AdvertiseData.Builder().addServiceData(SERVICE, token(myUid)).build(),
                callback,
            )
            callback
        } catch (e: Exception) {
            null
        }
    }

    fun stopAdvertising(ctx: Context, callback: AdvertiseCallback?) {
        if (callback == null) return
        try { adapter(ctx)?.bluetoothLeAdvertiser?.stopAdvertising(callback) } catch (e: Exception) {}
    }

    /** Listen for the partner's ID; calls onSignal(rssi) for each sighting. Returns a handle for stopScan. */
    fun startScan(ctx: Context, partnerUid: String, onSignal: (Int) -> Unit): ScanCallback? {
        val scanner = adapter(ctx)?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return null
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) = onSignal(result.rssi)
        }
        return try {
            // A filter is required: Android drops unfiltered scans when the screen is off.
            scanner.startScan(
                listOf(ScanFilter.Builder().setServiceData(SERVICE, token(partnerUid)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                callback,
            )
            callback
        } catch (e: Exception) {
            null
        }
    }

    fun stopScan(ctx: Context, callback: ScanCallback?) {
        if (callback == null) return
        try { adapter(ctx)?.bluetoothLeScanner?.stopScan(callback) } catch (e: Exception) {}
    }

    /** Rough meaning of a signal strength. shortcut: fixed cut-offs, calibrate on the real phones in milestone 5. */
    fun describe(rssi: Int): String = when {
        rssi >= -55 -> "very close (about 1 m)"
        rssi >= -70 -> "near (a few metres)"
        rssi >= -85 -> "in range (same area)"
        else -> "weak (far, or behind walls)"
    }
}
