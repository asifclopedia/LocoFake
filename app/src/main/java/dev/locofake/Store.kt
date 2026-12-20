package dev.locofake

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Session parameters. Doubles as "last used" state and as the payload of a preset. */
data class Params(
    val lat: Double = 51.4769,
    val lon: Double = 0.0,
    val alt: Double = 50.0,
    val accuracy: Float = 5f,
    val jitterM: Float = 0f,            // 0..5 m stationary drift
    val intervalMs: Long = 1000L,       // 1000 or 2000
    val targetHours: Double = 8.0,
    val autoStop: Boolean = true,
    val routeName: String? = null,      // null = fixed pin
    val speedMps: Double = 1.4          // route playback speed
) {
    fun toJson(): JSONObject = JSONObject()
        .put("lat", lat).put("lon", lon).put("alt", alt)
        .put("acc", accuracy.toDouble()).put("jit", jitterM.toDouble())
        .put("int", intervalMs).put("hrs", targetHours).put("auto", autoStop)
        .put("speed", speedMps)
        .also { if (routeName != null) it.put("route", routeName) }

    companion object {
        fun fromJson(o: JSONObject): Params {
            val d = Params()
            return Params(
                o.optDouble("lat", d.lat), o.optDouble("lon", d.lon), o.optDouble("alt", d.alt),
                o.optDouble("acc", d.accuracy.toDouble()).toFloat(),
                o.optDouble("jit", d.jitterM.toDouble()).toFloat(),
                o.optLong("int", d.intervalMs), o.optDouble("hrs", d.targetHours),
                o.optBoolean("auto", d.autoStop),
                if (o.has("route")) o.getString("route") else null,
                o.optDouble("speed", d.speedMps)
            )
        }
    }
}

data class Pin(val name: String, val lat: Double, val lon: Double, val alt: Double) {
    fun toJson(): JSONObject = JSONObject().put("n", name).put("lat", lat).put("lon", lon).put("alt", alt)
    companion object {
        fun fromJson(o: JSONObject) = Pin(o.getString("n"), o.getDouble("lat"), o.getDouble("lon"), o.optDouble("alt", 0.0))
    }
}

/** Route stored as parsed points (lat, lon, ele-or-NaN), not raw XML, to keep prefs small. */
data class Route(val name: String, val pts: List<DoubleArray>) {
    fun toJson(): JSONObject = JSONObject().put("n", name).put("p", pts.joinToString(";") {
        "%.6f,%.6f,%s".format(Locale.US, it[0], it[1], if (it[2].isNaN()) "" else "%.1f".format(Locale.US, it[2]))
    })

    companion object {
        fun fromJson(o: JSONObject) = Route(
            o.getString("n"),
            o.getString("p").split(';').filter { it.isNotBlank() }.map { s ->
                val a = s.split(',')
                doubleArrayOf(a[0].toDouble(), a[1].toDouble(), a.getOrNull(2)?.toDoubleOrNull() ?: Double.NaN)
            }
        )
    }
}

data class Preset(val name: String, val params: Params) {
    fun toJson(): JSONObject = JSONObject().put("n", name).put("p", params.toJson())
    companion object {
        fun fromJson(o: JSONObject) = Preset(o.getString("n"), Params.fromJson(o.getJSONObject("p")))
    }
}

object Fmt {
    /** hh:mm:ss; negative values (past the target) are prefixed with '+'. */
    fun hms(ms: Long): String {
        val a = abs(ms) / 1000
        return (if (ms < 0) "+" else "") + "%02d:%02d:%02d".format(a / 3600, (a / 60) % 60, a % 60)
    }
}

/**
 * Persistence: SharedPreferences + org.json (zero extra dependencies).
 * Deliberate trade-off vs Room/DataStore: this data set is tiny, and it keeps the
 * build free of kapt/ksp and extra artifacts.
 */
object Store {
    private lateinit var sp: SharedPreferences

    @Synchronized
    fun init(c: Context) {
        if (::sp.isInitialized) return
        sp = c.applicationContext.getSharedPreferences("locofake", Context.MODE_PRIVATE)
        DiagLog.load(sp.getString("log", "") ?: "")
    }

    fun saveLog(s: String) = sp.edit().putString("log", s).apply()

    var params: Params
        get() = sp.getString("params", null)
            ?.let { runCatching { Params.fromJson(JSONObject(it)) }.getOrNull() } ?: Params()
        set(v) = sp.edit().putString("params", v.toJson().toString()).apply()

    /** True from session start until a clean teardown. If true at launch/boot => it was killed. */
    var sessionActive: Boolean
        get() = sp.getBoolean("active", false)
        set(v) = sp.edit().putBoolean("active", v).apply()

    var sessionStartWall: Long
        get() = sp.getLong("startWall", 0L)
        set(v) = sp.edit().putLong("startWall", v).apply()

    var restarts: Int
        get() = sp.getInt("restarts", 0)
        set(v) = sp.edit().putInt("restarts", v).apply()

    var seeded: Boolean
        get() = sp.getBoolean("seeded", false)
        set(v) = sp.edit().putBoolean("seeded", v).apply()

    var pins: List<Pin>
        get() = readArr("pins") { Pin.fromJson(it) }
        set(v) = writeArr("pins", v.map { it.toJson() })

    var routes: List<Route>
        get() = readArr("routes") { Route.fromJson(it) }
        set(v) = writeArr("routes", v.map { it.toJson() })

    var presets: List<Preset>
        get() = readArr("presets") { Preset.fromJson(it) }
        set(v) = writeArr("presets", v.map { it.toJson() })

    private fun <T> readArr(key: String, f: (JSONObject) -> T): List<T> {
        val a = runCatching { JSONArray(sp.getString(key, "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { i -> runCatching { f(a.getJSONObject(i)) }.getOrNull() }
    }

    private fun writeArr(key: String, items: List<JSONObject>) {
        sp.edit().putString(key, JSONArray(items).toString()).apply()
    }
}

/** Small persisted ring buffer so kills/restarts remain visible after the process dies. */
object DiagLog {
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    private val lines = mutableListOf<String>()

    @Synchronized
    fun load(s: String) {
        lines.clear()
        if (s.isNotEmpty()) lines.addAll(s.split('\n'))
    }

    @Synchronized
    fun log(msg: String) {
        lines.add("${fmt.format(Date())}  $msg")
        while (lines.size > 200) lines.removeAt(0)
        Store.saveLog(lines.joinToString("\n"))
    }

    /** Newest first. */
    @Synchronized
    fun text(): String = if (lines.isEmpty()) "(empty)" else lines.asReversed().joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        Store.saveLog("")
    }
}
