package dev.locofake

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Criteria
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast

/** ok: true = good, false = blocking, null = warning / unknown. */
data class Check(val label: String, val ok: Boolean?, val detail: String)

object Readiness {

    fun hasFine(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasNotif(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33)
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        else c.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    /**
     * OS LIMITATION: there is no public "am I the mock app?" API. The reliable probe is to try
     * adding a throwaway test provider: SecurityException => not selected. We use a private
     * provider name so a running session's gps/network providers are never touched.
     */
    @Suppress("DEPRECATION")
    fun isMockApp(c: Context): Boolean? {
        if (EngineState.running) return true
        val lm = c.getSystemService(LocationManager::class.java)
        val probe = "locofake_probe"
        return try {
            lm.addTestProvider(probe, false, false, false, false, true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
            true
        } catch (e: SecurityException) {
            false
        } catch (e: Exception) {
            null
        } finally {
            try { lm.removeTestProvider(probe) } catch (_: Exception) {}
        }
    }

    fun batteryUnrestricted(c: Context) =
        c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)

    fun devOptionsOn(c: Context) =
        Settings.Global.getInt(c.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** Settings.Global keys are readable by apps; they may be absent on some OEMs (=> 0). */
    fun wifiScanOn(c: Context) = Settings.Global.getInt(c.contentResolver, "wifi_scan_always_enabled", 0) == 1
    fun bleScanOn(c: Context) = Settings.Global.getInt(c.contentResolver, "ble_scan_always_enabled", 0) == 1

    fun all(c: Context, mock: Boolean?): List<Check> {
        val out = ArrayList<Check>()
        out += Check("Location permission", hasFine(c), if (hasFine(c)) "" else "Tap Grant permissions")
        out += Check(
            "Notifications", if (hasNotif(c)) true else null,
            if (hasNotif(c)) "" else "Denied: the service still runs but its notification may be hidden"
        )
        out += Check(
            "Mock location app = LocoFake", mock,
            when {
                mock == true -> ""
                !devOptionsOn(c) -> "Developer options are OFF (tap Build number 7x), then Select mock location app"
                mock == false -> "Developer options > Select mock location app > LocoFake"
                else -> "Could not verify; check manually in Developer options"
            }
        )
        out += Check(
            "Battery Unrestricted / never sleeping", if (batteryUnrestricted(c)) true else null,
            if (batteryUnrestricted(c)) "" else "Not exempt: Doze/OEM killers may end an 8 h session. App info > Battery > Unrestricted"
        )
        val wifi = wifiScanOn(c)
        val ble = bleScanOn(c)
        out += Check(
            "Wi-Fi / Bluetooth scanning off", if (!wifi && !ble) true else null,
            if (!wifi && !ble) "" else
                "Scanning ON (" + listOfNotNull(if (wifi) "Wi-Fi" else null, if (ble) "Bluetooth" else null).joinToString(" + ") +
                    "): Fused can blend real radio fixes -> rubber-banding. Location settings > scanning"
        )
        out += Check("Verify in Maps before sharing", null, "Manual: confirm the dot in Maps and in the target app")
        return out
    }

    fun devOptions() = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    fun locationSettings() = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)

    /** App info page; Battery is one tap deeper (OEM-specific, no public deep link). */
    fun batterySettings(c: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))

    fun launch(a: Activity, i: Intent) {
        try {
            a.startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(a, "Can't open that screen on this device (${e.javaClass.simpleName})", Toast.LENGTH_LONG).show()
        }
    }
}
