package com.noel.ocamino

import org.osmdroid.util.GeoPoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/** A route as one line along the streets, measured in metres from its start. */
class RoutePath(val points: List<GeoPoint>, stops: List<GeoPoint>) {
    /** Nearest place on the route: [m] metres along it, [off] metres away from it. */
    class Snap(val m: Double, val off: Double)

    private val cum = DoubleArray(points.size)
    private val kx = 111_320.0 * cos(Math.toRadians(points.firstOrNull()?.latitude ?: 42.88))
    private val ky = 110_540.0

    init {
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            cum[i] = cum[i - 1] + hypot((b.longitude - a.longitude) * kx, (b.latitude - a.latitude) * ky)
        }
    }

    val total get() = cum.lastOrNull() ?: 0.0

    /**
     * [heading] (degrees) only accepts stretches the bus could be driving along, which tells apart
     * the two ways of one street. [from]/[drift]: only from there on, each metre further costing
     * [drift], so a stop on a street passed twice lands on the right pass.
     */
    fun snap(g: GeoPoint, heading: Int? = null, from: Double = 0.0, drift: Double = 0.0): Snap? {
        val x = g.longitude * kx
        val y = g.latitude * ky
        var best: Snap? = null
        var cost = Double.MAX_VALUE
        for (i in 1 until points.size) {
            if (cum[i] < from) continue
            val ax = points[i - 1].longitude * kx
            val ay = points[i - 1].latitude * ky
            val dx = points[i].longitude * kx - ax
            val dy = points[i].latitude * ky - ay
            val n = dx * dx + dy * dy
            if (n == 0.0) continue
            if (heading != null) {
                val d = abs((Math.toDegrees(atan2(dx, dy)) - heading + 900) % 360 - 180)
                if (d > 60) continue
            }
            // If the previous stop lies inside this segment, project onto its remaining part.
            // Clamping only m would measure the distance to a point behind the previous stop.
            val length = cum[i] - cum[i - 1]
            if (length <= 0.0) continue
            val start = ((from - cum[i - 1]) / length).coerceIn(0.0, 1.0)
            val t = (((x - ax) * dx + (y - ay) * dy) / n).coerceIn(start, 1.0)
            val off = hypot(x - ax - t * dx, y - ay - t * dy)
            val m = maxOf(from, cum[i - 1] + t * length)
            val c = off + drift * (m - from)
            if (c < cost) {
                cost = c
                best = Snap(m, off)
            }
        }
        return best
    }

    /** Metres along the route of each of its stops, never going back. */
    val stopM: DoubleArray = DoubleArray(stops.size).also { out ->
        var at = 0.0
        stops.forEachIndexed { i, s ->
            snap(s, from = at, drift = 0.03)?.let { at = it.m }
            out[i] = at
        }
    }

    fun nextStopAfter(m: Double): Double = stopM.firstOrNull { it > m + 5 } ?: total

    fun pointAt(m: Double): GeoPoint {
        if (points.size < 2) return points.firstOrNull() ?: GeoPoint(0.0, 0.0)
        val t = m.coerceIn(0.0, total)
        var lo = 0
        var hi = cum.lastIndex
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (cum[mid] <= t) lo = mid else hi = mid
        }
        val seg = cum[hi] - cum[lo]
        val f = if (seg > 0) (t - cum[lo]) / seg else 0.0
        val a = points[lo]
        val b = points[hi]
        return GeoPoint(a.latitude + (b.latitude - a.latitude) * f, a.longitude + (b.longitude - a.longitude) * f)
    }
}
