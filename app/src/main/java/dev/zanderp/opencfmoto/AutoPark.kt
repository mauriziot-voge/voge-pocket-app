// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * «Dove ho parcheggiato?» that fills itself: when the link with the TFT ends (key off, or Scollega) the phone, still next
 * to the scooter, reads its position once. Off unless the rider turns it on in Voge Pocket. The GPS is used only then and
 * for [SEARCH_MS] at most, never during the ride; the spot stays in this phone and Voge Pocket's page picks it up.
 */
object AutoPark {
    private const val PREFS = "auto_park"
    private const val SEARCH_MS = 45_000L
    /** A position this fresh and this good needs no search. */
    private const val FRESH_MS = 15_000L
    private const val GOOD_M = 25f
    /** Underground: the last position before the GPS went away is the entrance, better than nothing. */
    private const val OLD_MS = 10 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var app: Context? = null
    private var search: Search? = null

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", false)

    fun setEnabled(ctx: Context, on: Boolean) {
        if (on) prefs(ctx).edit().putBoolean("on", true).apply()
        else { prefs(ctx).edit().clear().apply(); main.post { end() } }   // turned off: nothing is kept here
        LogBus.log("[PARK] automatic spot ${if (on) "on" else "off"}")
    }

    /** For the page: on, and the last spot if there is one. */
    fun json(ctx: Context): String {
        val p = prefs(ctx)
        val o = JSONObject().put("on", p.getBoolean("on", false))
        if (p.contains("lat")) o.put("lat", Double.fromBits(p.getLong("lat", 0))).put("lon", Double.fromBits(p.getLong("lon", 0)))
            .put("accuracy", p.getInt("acc", 0)).put("time", p.getLong("at", 0))
        return o.toString()
    }

    /** Every change of [ConnectionState]. */
    fun onPhase(old: Phase, new: Phase) {
        val ctx = app ?: return
        if (old == new) return
        if (new == Phase.STREAMING) { main.post { end() }; return }          // back at once: only a hiccup
        if (old != Phase.STREAMING || DirectLink.moving || !enabled(ctx)) return
        main.post { begin(ctx) }
    }

    private fun begin(ctx: Context) {
        end()
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            LogBus.log("[PARK] no permission for the position — spot not saved"); return
        }
        val now = System.currentTimeMillis()
        val known = last(ctx).minByOrNull { if (it.hasAccuracy()) it.accuracy else 999f }
        if (known != null && known.hasAccuracy() && known.accuracy <= GOOD_M) { save(ctx, known, now, "already known"); return }
        search = Search(ctx, now).also { it.start() }
    }

    private fun end() { search?.stop(); search = null }

    @SuppressLint("MissingPermission")
    private fun last(ctx: Context, maxAge: Long = FRESH_MS): List<Location> {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return emptyList()
        val now = System.currentTimeMillis()
        return providers(lm).mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Exception) { null } }.filter { now - it.time in 0..maxAge }
    }

    private fun providers(lm: LocationManager) = listOf(LocationManager.GPS_PROVIDER, "fused", LocationManager.NETWORK_PROVIDER)
        .filter { try { lm.isProviderEnabled(it) } catch (_: Exception) { false } }

    private fun save(ctx: Context, l: Location, at: Long, how: String) {
        if (!enabled(ctx)) return
        val acc = if (l.hasAccuracy()) l.accuracy.toInt() else 100
        prefs(ctx).edit().putLong("lat", l.latitude.toRawBits()).putLong("lon", l.longitude.toRawBits()).putInt("acc", acc).putLong("at", at).apply()
        LogBus.log("[PARK] spot saved, ±$acc m, position ${(at - l.time) / 1000} s before the key off ($how)")   // never the coordinates: this log is shared
    }

    private class Search(private val ctx: Context, private val at: Long) : LocationListener {
        private val lm = ctx.getSystemService(LocationManager::class.java)
        private var best: Location? = null
        private var over = false
        private val timeout = Runnable { finish() }

        @SuppressLint("MissingPermission")
        fun start() {
            val from = if (lm == null) emptyList() else providers(lm)
            LogBus.log("[PARK] link ended: looking for the position ($from)")
            for (p in from) try { lm!!.requestLocationUpdates(p, 1_000L, 0f, this, Looper.getMainLooper()) } catch (e: Exception) { LogBus.log("[PARK] $p: $e") }
            main.postDelayed(timeout, SEARCH_MS)
        }

        override fun onLocationChanged(l: Location) {
            if (over || l.time < at - FRESH_MS) return
            val b = best
            if (b == null || (l.hasAccuracy() && (!b.hasAccuracy() || l.accuracy < b.accuracy))) best = l
            if (l.hasAccuracy() && l.accuracy <= GOOD_M) finish()   // the first good one: the rider is already walking away
        }

        private fun finish() {
            if (over) return
            val l = best ?: last(ctx, OLD_MS).maxByOrNull { it.time }
            stop(); if (search === this) search = null
            if (l != null) save(ctx, l, at, if (best != null) "found" else "last one before losing the GPS") else LogBus.log("[PARK] no position found — spot not saved")
        }

        fun stop() { over = true; main.removeCallbacks(timeout); try { lm?.removeUpdates(this) } catch (_: Exception) {} }

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Needed before Android 11") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
}
