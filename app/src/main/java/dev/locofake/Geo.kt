package dev.locofake

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Gpx {
    /**
     * Returns points as [lat, lon, ele-or-NaN]. Prefers track/route points; falls back to
     * waypoints. Files with >20k points are down-sampled by stride.
     */
    fun parse(xml: String): List<DoubleArray> {
        val p = Xml.newPullParser()
        p.setInput(StringReader(xml))
        val track = ArrayList<DoubleArray>()
        val wpts = ArrayList<DoubleArray>()
        var cur: DoubleArray? = null
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "trkpt", "rtept", "wpt" -> {
                        val la = p.getAttributeValue(null, "lat")?.toDoubleOrNull()
                        val lo = p.getAttributeValue(null, "lon")?.toDoubleOrNull()
                        cur = if (la != null && lo != null) doubleArrayOf(la, lo, Double.NaN) else null
                        val c = cur
                        if (c != null) { if (p.name == "wpt") wpts.add(c) else track.add(c) }
                    }
                    "ele" -> {
                        val c = cur
                        val v = p.nextText().trim().toDoubleOrNull() ?: Double.NaN
                        if (c != null) c[2] = v
                    }
                }
            }
            ev = p.next()
        }
        val all = if (track.isNotEmpty()) track else wpts
        if (all.size <= 20000) return all
        val stride = (all.size + 19999) / 20000
        return all.filterIndexed { i, _ -> i % stride == 0 }
    }
}

class Fix(val lat: Double, val lon: Double, val alt: Double, val bearing: Float)

/** Polyline playback at constant speed. Ping-pongs at the ends so there is never a teleport. */
class Path(private val pts: List<DoubleArray>) {
    val n = pts.size
    private val cum = DoubleArray(n)
    val total: Double

    init {
        for (i in 1 until n) cum[i] = cum[i - 1] + dist(pts[i - 1], pts[i])
        total = if (n > 0) cum[n - 1] else 0.0
    }

    fun at(d: Double, fallbackAlt: Double): Fix {
        if (n == 0) return Fix(0.0, 0.0, fallbackAlt, 0f)
        if (n == 1 || total <= 0.0) return Fix(pts[0][0], pts[0][1], altOf(pts[0], fallbackAlt), 0f)
        val period = 2 * total
        var m = d % period
        var rev = false
        if (m > total) { m = period - m; rev = true }
        var i = 1
        while (i < n - 1 && cum[i] < m) i++
        val a = pts[i - 1]
        val b = pts[i]
        val seg = cum[i] - cum[i - 1]
        val t = if (seg > 0) (m - cum[i - 1]) / seg else 0.0
        var brg = bearing(a, b)
        if (rev) brg = (brg + 180.0) % 360.0
        val alt = if (!a[2].isNaN() && !b[2].isNaN()) a[2] + (b[2] - a[2]) * t else fallbackAlt
        return Fix(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, alt, brg.toFloat())
    }

    private fun altOf(p: DoubleArray, fb: Double) = if (p[2].isNaN()) fb else p[2]

    companion object {
        fun dist(a: DoubleArray, b: DoubleArray): Double {
            val r = 6371000.0
            val dLat = Math.toRadians(b[0] - a[0])
            val dLon = Math.toRadians(b[1] - a[1])
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(a[0])) * cos(Math.toRadians(b[0])) * sin(dLon / 2) * sin(dLon / 2)
            return 2 * r * asin(sqrt(h))
        }

        fun bearing(a: DoubleArray, b: DoubleArray): Double {
            val la1 = Math.toRadians(a[0])
            val la2 = Math.toRadians(b[0])
            val dLon = Math.toRadians(b[1] - a[1])
            val y = sin(dLon) * cos(la2)
            val x = cos(la1) * sin(la2) - sin(la1) * cos(la2) * cos(dLon)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }
    }
}
