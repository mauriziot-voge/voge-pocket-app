// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import dev.zanderp.opencfmoto.aa.AaInput
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the map looks like on the TFT. Android Auto likes to open on its summary (map, home and work, music): on a small
 * screen, and even more next to the camera, the rider wants the map alone (27 Dec 2026). A car's MAP button does just that.
 */
object TftMap {
    private const val PREFS = "tft_map"
    private val main = Handler(Looper.getMainLooper())

    fun fullFirst(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("full", true)
    fun setFullFirst(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("full", on).apply()

    /** The MAP button. False when Android Auto isn't there to hear it. */
    fun open(why: String): Boolean {
        val keys = AaVideoBridge.keySink ?: return false
        LogBus.log("[MAP] asking Android Auto for the map alone ($why)")
        keys(AaInput.KEY_NAVIGATION)
        return true
    }

    private var askedFor: Any? = null

    /** Once for each start of Android Auto: after that the rider is the one who chooses what to look at. */
    fun onPhase(ctx: Context, p: Phase) {
        if (p != Phase.STREAMING || !fullFirst(ctx)) return
        val session = AaVideoBridge.keySink ?: return
        if (askedFor === session) return
        askedFor = session
        main.postDelayed({ if (AaVideoBridge.keySink === session) open("the TFT is connected") }, 2_500L)
    }

    /** The camera, or «Il tuo quadro», has just taken its column: the map gets all the rest. */
    fun onColumn(ctx: Context) {
        if (fullFirst(ctx)) main.postDelayed({ if (AaVideoBridge.keySink != null) open("the column is there") }, 1_200L)
    }

    /**
     * Is it dark outside? From the sun where the phone is (or in the middle of Italy), not from the phone's own dark mode:
     * many keep that on all day, and their map was dark at noon.
     */
    @SuppressLint("MissingPermission")
    fun darkOutside(ctx: Context, atMs: Long = System.currentTimeMillis()): Boolean {
        val here = try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (_: Exception) { null }
        return sunAltitude(here?.latitude ?: 41.9, here?.longitude ?: 12.5, atMs) < -2.0
    }

    /** Degrees above the horizon, good to about half a degree. */
    internal fun sunAltitude(lat: Double, lon: Double, atMs: Long): Double {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = atMs }
        val hour = c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60.0
        val g = 2 * Math.PI / 365 * (c.get(Calendar.DAY_OF_YEAR) - 1 + (hour - 12) / 24)
        val eq = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val decl = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) - 0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val angle = Math.toRadians((hour * 60 + eq + 4 * lon) / 4 - 180)
        val la = Math.toRadians(lat)
        return Math.toDegrees(asin(sin(la) * sin(decl) + cos(la) * cos(decl) * cos(angle)))
    }
}
