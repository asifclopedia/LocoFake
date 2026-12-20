package dev.locofake

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Process-wide snapshot the UI polls (no lifecycle libs needed). */
object EngineState {
    @Volatile var running = false
    @Volatile var lat = 0.0
    @Volatile var lon = 0.0
    @Volatile var startElapsedMs = 0L
    @Volatile var targetMs = 0L
    @Volatile var lastFixWallMs = 0L
    @Volatile var fixCount = 0L
    @Volatile var providerStatus = "idle"
}

object Providers {
    val names = arrayOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)

    /** Idempotent: removeTestProvider throws if absent / not mock app, which we ignore. */
    fun clear(c: Context) {
        val lm = c.getSystemService(LocationManager::class.java)
        for (n in names) try { lm.removeTestProvider(n) } catch (_: Exception) {}
    }
}

/**
 * ===== OS LIMITATIONS (read before debugging "it doesn't work") =====
 * 1. Mock app selection is MANUAL: Developer options > "Select mock location app" > LocoFake.
 *    No API exists to self-grant it. Without it addTestProvider() throws SecurityException.
 * 2. Every injected Location is flagged mock: Location.isMock() (API 31+) / isFromMockProvider()
 *    returns true. Apps and servers can see and reject it. LocoFake does NOT hide this flag and
 *    must not be used to defeat checks in apps you don't own or aren't authorised to test.
 * 3. WhatsApp Live Location (and any Fused-provider consumer) may "rubber-band": Fused blends
 *    GPS + Wi-Fi/cell/BLE scan results, so a real radio-based fix can interleave with the mock
 *    one and the dot snaps back and forth. Mitigations: turn OFF Wi-Fi + Bluetooth scanning
 *    (Location settings), keep the service running at 1 s, and fall back to a static
 *    "Send your current location" pin if the live stream is unstable.
 * 4. A location foreground service cannot be started from BOOT_COMPLETED or after a background
 *    sticky restart on Android 12+/14+. A restart attempt may be refused; it is logged and a
 *    recovery notification is posted instead.
 * 5. OEM task killers / Doze can still stall the loop; set Battery to Unrestricted.
 */
class MockService : Service() {

    companion object {
        const val ACTION_START = "dev.locofake.START"
        const val ACTION_STOP = "dev.locofake.STOP"
        private const val NOTIF_ID = 1

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, MockService::class.java).setAction(ACTION_START))
        }

        fun stop(c: Context) {
            c.startService(Intent(c, MockService::class.java).setAction(ACTION_STOP))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wl: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var lm: LocationManager
    private lateinit var nm: NotificationManager
    private lateinit var pm: PowerManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        lm = getSystemService(LocationManager::class.java)
        nm = getSystemService(NotificationManager::class.java)
        pm = getSystemService(PowerManager::class.java)
        Notifs.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                teardown("Stop & Clear requested")
                return START_NOT_STICKY
            }
            ACTION_START -> return if (begin(resumed = false)) START_STICKY else START_NOT_STICKY
            else -> {
                // Null intent => the system recreated us after killing the process (START_STICKY).
                if (!Store.sessionActive) { stopSelf(); return START_NOT_STICKY }
                Store.restarts = Store.restarts + 1
                DiagLog.log("Service restarted by system after kill (#${Store.restarts}); trying to resume")
                return if (begin(resumed = true)) START_STICKY else START_NOT_STICKY
            }
        }
    }

    private fun begin(resumed: Boolean): Boolean {
        val p = Store.params
        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotif("Starting…", ""),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } catch (e: Exception) {
            // Typical: missing location permission, or background start refused (Android 12+/14).
            DiagLog.log("startForeground refused: ${e.javaClass.simpleName}: ${e.message}")
            Store.sessionActive = false
            Providers.clear(this)
            EngineState.running = false
            if (resumed) Notifs.postInterrupted(this)
            stopSelf()
            return false
        }
        job?.cancel()
        if (!installProviders()) {
            teardown("Provider install failed")
            return false
        }
        val nowWall = System.currentTimeMillis()
        if (!resumed) Store.sessionStartWall = nowWall
        val sinceStart = if (resumed) (nowWall - Store.sessionStartWall).coerceAtLeast(0L) else 0L
        EngineState.startElapsedMs = SystemClock.elapsedRealtime() - sinceStart
        EngineState.targetMs = (p.targetHours * 3_600_000.0).toLong()
        EngineState.fixCount = 0
        Store.sessionActive = true
        EngineState.running = true
        acquireWakeLock(p)
        DiagLog.log(
            (if (resumed) "Resumed" else "Started") + " session: %.6f, %.6f · %s · jitter %.1f m · every %d ms · target %.1f h"
                .format(Locale.US, p.lat, p.lon, p.routeName?.let { "route '$it'" } ?: "fixed pin",
                    p.jitterM, p.intervalMs, p.targetHours)
        )
        job = scope.launch { loop(p) }
        return true
    }

    @Suppress("DEPRECATION") // int-based addTestProvider works on all API levels we support
    private fun installProviders(): Boolean {
        for (name in Providers.names) {
            try { lm.removeTestProvider(name) } catch (_: Exception) {}
            try {
                val net = name == LocationManager.NETWORK_PROVIDER
                lm.addTestProvider(
                    name, net, !net, false, false, true, true, true,
                    Criteria.POWER_LOW, Criteria.ACCURACY_FINE
                )
                lm.setTestProviderEnabled(name, true)
            } catch (e: SecurityException) {
                EngineState.providerStatus = "FAILED: LocoFake is not the selected mock location app"
                DiagLog.log("addTestProvider($name) SecurityException -> select LocoFake in Developer options > Select mock location app")
                return false
            } catch (e: Exception) {
                EngineState.providerStatus = "FAILED: ${e.javaClass.simpleName}"
                DiagLog.log("addTestProvider($name) failed: ${e.javaClass.simpleName}: ${e.message}")
                return false
            }
        }
        EngineState.providerStatus = "gps + network test providers enabled"
        return true
    }

    private suspend fun loop(p: Params) {
        val route = p.routeName?.let { n -> Store.routes.firstOrNull { it.name == n } }?.let { Path(it.pts) }
        if (p.routeName != null && route == null) DiagLog.log("Route '${p.routeName}' not found; using fixed pin")
        var dist = 0.0
        var fails = 0
        var lastIdle = false
        var lastTick = SystemClock.elapsedRealtime()
        var lastNotif = 0L
        var lastBeat = lastTick

        while (currentCoroutineContext().isActive) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastTick > p.intervalMs * 3 + 2000) {
                DiagLog.log("Loop stall of ${(now - lastTick) / 1000}s (Doze / CPU throttling / OEM killer?)")
            }
            lastTick = now
            val idle = pm.isDeviceIdleMode
            if (idle != lastIdle) {
                DiagLog.log(if (idle) "WARN: device entered Doze (idle) mode" else "Device left Doze mode")
                lastIdle = idle
            }
            val elapsed = now - EngineState.startElapsedMs
            if (p.autoStop && elapsed >= EngineState.targetMs) {
                main.post { teardown("Target reached (${p.targetHours} h); auto-stop") }
                return
            }

            var lat = p.lat
            var lon = p.lon
            var alt = p.alt
            var brg = 0f
            var spd = 0f
            if (route != null) {
                dist += p.speedMps * p.intervalMs / 1000.0
                val f = route.at(dist, p.alt)
                lat = f.lat; lon = f.lon; alt = f.alt; brg = f.bearing; spd = p.speedMps.toFloat()
            }
            if (p.jitterM > 0f) {
                // Uniform random point inside a disc of radius jitterM (metres -> degrees).
                val r = p.jitterM.toDouble() * sqrt(Random.nextDouble())
                val th = Random.nextDouble(0.0, 2 * PI)
                lat += r * cos(th) / 111_320.0
                lon += r * sin(th) / (111_320.0 * cos(Math.toRadians(lat)))
            }

            if (inject(lat, lon, alt, brg, spd, p.accuracy)) {
                fails = 0
                EngineState.lat = lat
                EngineState.lon = lon
                EngineState.lastFixWallMs = System.currentTimeMillis()
                EngineState.fixCount++
                EngineState.providerStatus = "injecting (gps + network)"
            } else if (++fails >= 5) {
                main.post { teardown("Injection failed 5x in a row (mock app unassigned or provider removed)") }
                return
            }

            if (now - lastNotif >= 5000) {
                lastNotif = now
                val rem = EngineState.targetMs - elapsed
                val pos = "%.5f, %.5f".format(Locale.US, lat, lon)
                nm.notify(
                    NOTIF_ID,
                    buildNotif(
                        "$pos · ${Fmt.hms(elapsed)} · ${Fmt.hms(rem)} left",
                        "Position  $pos\nRuntime   ${Fmt.hms(elapsed)}\nTarget    ${p.targetHours} h · left ${Fmt.hms(rem)}"
                    )
                )
            }
            if (now - lastBeat >= 300_000) {
                lastBeat = now
                DiagLog.log("Heartbeat: ${EngineState.fixCount} fixes, doze=$idle")
            }
            delay(p.intervalMs)
        }
    }

    /**
     * Fresh time + elapsedRealtimeNanos on EVERY fix: Fused/consumers drop fixes whose
     * elapsedRealtimeNanos is old or non-monotonic, so never reuse a Location object.
     */
    private fun inject(lat: Double, lon: Double, alt: Double, brg: Float, spd: Float, acc: Float): Boolean {
        var ok = true
        for (name in Providers.names) {
            val l = Location(name)
            l.latitude = lat
            l.longitude = lon
            l.altitude = alt
            l.accuracy = acc
            l.bearing = brg
            l.speed = spd
            l.time = System.currentTimeMillis()
            l.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            if (Build.VERSION.SDK_INT >= 26) {
                l.verticalAccuracyMeters = acc
                l.speedAccuracyMetersPerSecond = 0.5f
                l.bearingAccuracyDegrees = 10f
            }
            try {
                lm.setTestProviderLocation(name, l)
            } catch (e: Exception) {
                ok = false
                EngineState.providerStatus = "inject error on $name: ${e.javaClass.simpleName}"
            }
        }
        return ok
    }

    private fun acquireWakeLock(p: Params) {
        wl?.let { if (it.isHeld) it.release() }
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "locofake:session")
        lock.setReferenceCounted(false)
        // Bounded timeout so a bug can never hold the CPU awake forever.
        lock.acquire(if (p.autoStop) EngineState.targetMs + 30 * 60_000L else 24 * 3_600_000L)
        wl = lock
    }

    private fun buildNotif(text: String, big: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MockService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, Notifs.CH_SESSION)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("LocoFake · MOCK LOCATION ACTIVE")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big.ifEmpty { text }))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop & Clear", stop)
            .build()
    }

    /** Mandatory cleanup: providers removed, flag cleared, wake lock released, service stopped. */
    private fun teardown(reason: String) {
        job?.cancel()
        job = null
        Providers.clear(this)
        EngineState.running = false
        if (!EngineState.providerStatus.startsWith("FAILED")) {
            EngineState.providerStatus = "removed (real providers restored)"
        }
        Store.sessionActive = false
        wl?.let { if (it.isHeld) it.release() }
        wl = null
        DiagLog.log("Teardown: $reason")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swipe-away from Recents = explicit "never leave stale providers" teardown.
        teardown("Task removed from Recents")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (Store.sessionActive) DiagLog.log("onDestroy while session still flagged active (system stopped the service)")
        job?.cancel()
        scope.cancel()
        Providers.clear(this)
        EngineState.running = false
        wl?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
