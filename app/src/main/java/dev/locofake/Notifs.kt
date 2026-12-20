package dev.locofake

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

object Notifs {
    const val CH_SESSION = "locofake_session"
    const val CH_ALERT = "locofake_alert"

    fun ensureChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SESSION, "Mock session", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Recovery prompts", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    /** "Session was interrupted" prompt. Never restarts anything on its own. */
    fun postInterrupted(c: Context) {
        ensureChannels(c)
        val open = PendingIntent.getActivity(
            c, 2, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(c, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("LocoFake session interrupted")
            .setContentText("Device restarted or the app was killed. Mock providers are cleared. Tap to review.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        c.getSystemService(NotificationManager::class.java).notify(2, n)
    }
}

/**
 * OS LIMITATION: after reboot, test providers are gone (they live in system_server memory) and
 * Android forbids starting a location foreground service from BOOT_COMPLETED. So we only
 * clear the flag and post a recovery prompt; the user restarts the session manually.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        Store.init(c)
        if (Store.sessionActive) {
            Store.sessionActive = false
            Store.restarts = Store.restarts + 1
            DiagLog.log("Boot: previous session was active; ended by reboot. Prompt posted, nothing auto-started.")
            Notifs.postInterrupted(c)
        }
    }
}
