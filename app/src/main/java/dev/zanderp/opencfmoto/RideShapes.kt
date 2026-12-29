// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** Sunrise and sunset worked out on the phone (sunrise equation, within a couple of minutes): no request for them. */
internal object Sun {
    private const val DAY = 86_400_000.0
    private const val J2000 = 946_728_000_000.0       // 1 January 2000, 12:00 UTC
    private fun rad(d: Double) = Math.toRadians(d)

    /** Sunrise and sunset of the day whose solar noon is the nearest to [at], in milliseconds. Null: the sun doesn't rise or set. */
    fun day(lat: Double, lon: Double, at: Long): Pair<Long, Long>? {
        val n = Math.rint((at - J2000) / DAY + lon / 360.0)
        val noon = n - lon / 360.0
        val m = rad((357.5291 + 0.98560028 * noon) % 360)
        val c = 1.9148 * sin(m) + 0.0200 * sin(2 * m) + 0.0003 * sin(3 * m)
        val l = rad((Math.toDegrees(m) + c + 180 + 102.9372) % 360)
        val transit = noon + 0.0053 * sin(m) - 0.0069 * sin(2 * l)
        val dec = asin(sin(l) * sin(rad(23.4397)))
        val h = (sin(rad(-0.833)) - sin(rad(lat)) * sin(dec)) / (cos(rad(lat)) * cos(dec))
        if (h < -1 || h > 1) return null
        val half = Math.toDegrees(acos(h)) / 360.0
        return (J2000 + (transit - half) * DAY).toLong() to (J2000 + (transit + half) * DAY).toLong()
    }

    /** What the sun does next: its time, and true when it is the sunset. */
    fun next(lat: Double, lon: Double, now: Long): Pair<Long, Boolean>? {
        for (d in -1..1) {
            val (rise, set) = day(lat, lon, now + d * 86_400_000L) ?: return null
            if (rise > now) return rise to false
            if (set > now) return set to true
        }
        return null
    }
}

/** A ride as a line, for its card: lengths in metres, no Android and no map. */
internal object Track {
    class Pt(val lat: Double, val lon: Double, val alt: Float)

    /** Around the start and the end nothing is drawn: that is where people live. */
    const val HIDDEN_M = 500.0

    fun metres(a: Pt, b: Pt): Double {
        val k = 111_195.0
        return hypot((b.lat - a.lat) * k, (b.lon - a.lon) * k * cos(Math.toRadians((a.lat + b.lat) / 2)))
    }

    fun trimmed(t: List<Pt>): List<Pt> {
        if (t.size < 3) return emptyList()
        val first = t.first(); val last = t.last()
        val from = t.indexOfFirst { metres(first, it) >= HIDDEN_M }
        val to = t.indexOfLast { metres(last, it) >= HIDDEN_M }
        return if (from < 0 || to - from < 8) emptyList() else t.subList(from, to + 1).toList()
    }

    /** x to the right and y down, in metres from the middle of the ride. */
    fun plane(t: List<Pt>): List<Pair<Double, Double>> {
        if (t.isEmpty()) return emptyList()
        val la = (t.minOf { it.lat } + t.maxOf { it.lat }) / 2; val lo = (t.minOf { it.lon } + t.maxOf { it.lon }) / 2
        val k = 111_195.0; val kx = k * cos(Math.toRadians(la))
        return t.map { (it.lon - lo) * kx to (la - it.lat) * k }
    }

    /** Bends of at least [BEND] degrees, whatever their radius: a hairpin is one, two in a row the other way are two. */
    fun bends(t: List<Pt>): Int {
        val p = even(smooth(smooth(plane(t))), 14.0)
        if (p.size < 4) return 0
        var count = 0; var sum = 0.0; var straight = 0
        var before = heading(p[0], p[1])
        for (i in 1 until p.size - 1) {
            val h = heading(p[i], p[i + 1])
            var d = h - before; before = h
            while (d > 180) d -= 360.0
            while (d < -180) d += 360.0
            if (abs(d) < 2.0) { if (++straight >= 3) { if (abs(sum) >= BEND) count++; sum = 0.0 }; continue }
            straight = 0
            if (sum != 0.0 && (sum > 0) != (d > 0)) { if (abs(sum) >= BEND) count++; sum = 0.0 }
            sum += d
        }
        return if (abs(sum) >= BEND) count + 1 else count
    }
    private const val BEND = 30.0

    /** Metres climbed. The altitude of a GPS trembles: only what goes up by [STEP] or more counts. */
    fun climb(t: List<Pt>): Int {
        val a = t.map { it.alt }.filter { !it.isNaN() }
        if (a.size < 12) return 0
        val s = a.indices.map { i -> a.subList(maxOf(0, i - 5), minOf(a.size, i + 6)).average() }
        var up = 0.0; var low = s[0]; var high = s[0]
        for (v in s) {
            if (v > high) high = v
            if (high - v >= STEP) { if (high - low >= STEP) up += high - low; low = v; high = v }
            if (v < low) { low = v; high = v }
        }
        if (high - low >= STEP) up += high - low
        return up.toInt()
    }
    private const val STEP = 7.0

    private fun heading(a: Pair<Double, Double>, b: Pair<Double, Double>) = Math.toDegrees(atan2(b.first - a.first, a.second - b.second))

    private fun smooth(p: List<Pair<Double, Double>>) = if (p.size < 3) p else p.indices.map { i ->
        if (i == 0 || i == p.size - 1) p[i] else ((p[i - 1].first + 2 * p[i].first + p[i + 1].first) / 4 to (p[i - 1].second + 2 * p[i].second + p[i + 1].second) / 4)
    }

    /** The same line with a point every [step] metres. */
    private fun even(p: List<Pair<Double, Double>>, step: Double): List<Pair<Double, Double>> {
        if (p.size < 2) return p
        val out = ArrayList<Pair<Double, Double>>(); out.add(p[0])
        var left = step
        for (i in 1 until p.size) {
            var ax = p[i - 1].first; var ay = p[i - 1].second
            val bx = p[i].first; val by = p[i].second
            var len = hypot(bx - ax, by - ay)
            while (len >= left && len > 0) {
                ax += (bx - ax) * left / len; ay += (by - ay) * left / len
                out.add(ax to ay); len = hypot(bx - ax, by - ay); left = step
            }
            left -= len
        }
        return out
    }
}

/** The eight winds, from the direction of travel. */
internal fun windRose(deg: Float): String = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")[(floor((deg + 22.5) / 45).toInt() % 8 + 8) % 8]
