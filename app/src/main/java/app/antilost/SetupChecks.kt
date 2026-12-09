package app.antilost

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** One row on the setup screen: what it is, why we need it, is it OK, and how to fix it. */
class Check(
    val title: String,
    val why: String,
    val isOk: () -> Boolean,
    val fix: () -> Unit,
)

const val PERMISSION_REQUEST = 1

fun setupChecks(a: Activity): List<Check> {
    val sdk = Build.VERSION.SDK_INT
    fun granted(p: String) = a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    fun ask(vararg p: String) = a.requestPermissions(arrayOf(*p), PERMISSION_REQUEST)
    fun open(action: String, withPackage: Boolean = true) {
        val i = Intent(action)
        if (withPackage) i.data = Uri.parse("package:${a.packageName}")
        try {
            a.startActivity(i)
        } catch (e: Exception) {
            // Some phone makers remove a Settings page; fall back to the app's own page.
            a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
        }
    }
    val notifications = a.getSystemService(NotificationManager::class.java)

    return listOf(
        Check(
            "Location", "Find where this phone is.",
            { granted(Manifest.permission.ACCESS_FINE_LOCATION) },
            { ask(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) },
        ),
        Check(
            "Location: Allow all the time", "Check location while the app is closed.",
            { sdk < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
            {
                // Android only offers "all the time" after normal location is allowed.
                if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    ask(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                } else {
                    ask(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
            },
        ),
        Check(
            "Location switched on", "The phone's location (GPS) must be on.",
            { a.getSystemService(LocationManager::class.java).isLocationEnabled },
            { open(Settings.ACTION_LOCATION_SOURCE_SETTINGS, withPackage = false) },
        ),
        Check(
            "Nearby devices", "Sense the partner phone by Bluetooth.",
            {
                sdk < 31 || (granted(Manifest.permission.BLUETOOTH_SCAN) &&
                    granted(Manifest.permission.BLUETOOTH_ADVERTISE) &&
                    granted(Manifest.permission.BLUETOOTH_CONNECT))
            },
            {
                if (sdk >= 31) ask(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT,
                )
            },
        ),
        Check(
            "Bluetooth switched on", "Bluetooth must stay on.",
            { a.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true },
            { open(Settings.ACTION_BLUETOOTH_SETTINGS, withPackage = false) },
        ),
        Check(
            "Notifications", "Show questions and alerts.",
            {
                (sdk < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)) &&
                    notifications.areNotificationsEnabled()
            },
            {
                if (sdk >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
                    ask(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    a.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName)
                    )
                }
            },
        ),
        Check(
            "Alarms and reminders", "Wake up exactly every 15 minutes.",
            { sdk < 31 || a.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() },
            { if (sdk >= 31) open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) },
        ),
        Check(
            "Battery: Unrestricted", "Stop Android from putting the app to sleep for hours.",
            { a.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(a.packageName) },
            { open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) },
        ),
        Check(
            "Full-screen alarm", "Show the alarm over the lock screen.",
            { sdk < 34 || notifications.canUseFullScreenIntent() },
            { if (sdk >= 34) open(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) },
        ),
        Check(
            "Install updates", "Let Anti-Lost update itself from GitHub.",
            { a.packageManager.canRequestPackageInstalls() },
            { open(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) },
        ),
        Check(
            "Do Not Disturb access", "Let the alarm sound when Do Not Disturb is on.",
            { notifications.isNotificationPolicyAccessGranted },
            { open(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, withPackage = false) },
        ),
    )
}
