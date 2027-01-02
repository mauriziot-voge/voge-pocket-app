// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Locale

/**
 * How the ride went, second by second, without saying where: kilometres, lean, height. Two things use it.
 *
 * «Nastro» draws the last kilometres as a line of heights: always there, in memory only.
 *
 * «Il film del giro» looks for the moments worth showing. Only if the rider has switched it on, and then it is kept in a file
 * that only Plancia can read, that Android's backup doesn't take and that goes away with the next ride. No position is written.
 */
object RideTrace {
    private const val PREFS = "ride_film"
    private const val FILE = "film.bin"
    private const val ROW = 24
    /** Eight hours of riding. */
    private const val MAX = 30_000
    private const val STEP_M = 30.0
    private const val HEIGHTS = 420
    /** Shorter than this, there aren't six moments to choose from. */
    private const val TELL_KM = 5.0
    private const val CHANNEL = "film"
    private const val NOTE_ID = 4751

    internal class Pt(val at: Long, val m: Float, val kmh: Float, val lean: Float, val alt: Float)
    /** Metres from the start of the ride, and metres above the sea, smoothed. */
    internal class Height(val m: Float, val alt: Float)

    private val line = ArrayList<Pt>()
    private val heights = ArrayDeque<Height>()
    private var level = Double.NaN
    private var saved = 0
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, FILE)

    fun on(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("on", on).apply()
        if (!on) clear(ctx)
        LogBus.log("[FILM] ${if (on) "the moments of the ride are kept" else "off, the moments are deleted"}")
        TftPanel.refresh(ctx)
    }

    @Synchronized internal fun heights(): List<Height> = ArrayList(heights)

    /** One good position of a scooter that is moving, from [RideMeter]: [metres] since the start of the ride. */
    @Synchronized
    fun add(ctx: Context, l: Location, metres: Double, lean: Float) {
        val high = RideMeter.height(l)
        if (high != null) {
            // The GPS is right about the height only on average: ten seconds or so take the steps away.
            level = if (level.isNaN()) high else level + (high - level) * 0.12
            if (heights.isEmpty() || metres - heights.last().m >= STEP_M) { heights.addLast(Height(metres.toFloat(), level.toFloat())); while (heights.size > HEIGHTS) heights.removeFirst() }
        }
        if (!on(ctx)) return
        load(ctx)
        if (line.size >= MAX) return
        if (line.isEmpty()) prefs(ctx).edit().putLong("sets", Sun.day(l.latitude, l.longitude, System.currentTimeMillis())?.second ?: 0L).apply()
        line.add(Pt(System.currentTimeMillis(), metres.toFloat(), if (l.hasSpeed()) l.speed * 3.6f else 0f, lean, if (level.isNaN()) Float.NaN else level.toFloat()))
    }

    @Synchronized
    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true; line.clear()
        try {
            val f = file(ctx)
            if (f.isFile) DataInputStream(f.inputStream().buffered()).use { d -> repeat((f.length() / ROW).toInt().coerceAtMost(MAX)) { line.add(Pt(d.readLong(), d.readFloat(), d.readFloat(), d.readFloat(), d.readFloat())) } }
        } catch (e: Exception) { LogBus.log("[FILM] moments unreadable: $e") }
        saved = line.size
    }

    @Synchronized
    fun save(ctx: Context) {
        if (!loaded || saved >= line.size) return
        try {
            val b = ByteArrayOutputStream()
            DataOutputStream(b).use { d -> for (i in saved until line.size) { val p = line[i]; d.writeLong(p.at); d.writeFloat(p.m); d.writeFloat(p.kmh); d.writeFloat(p.lean); d.writeFloat(p.alt) } }
            file(ctx).appendBytes(b.toByteArray())
            saved = line.size
        } catch (e: Exception) { LogBus.log("[FILM] moments not saved: $e") }
    }

    /** A new ride. */
    @Synchronized
    fun clear(ctx: Context) {
        line.clear(); heights.clear(); level = Double.NaN; saved = 0; loaded = true
        try { file(ctx).delete() } catch (_: Exception) {}
        try { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID) } catch (_: Exception) {}
    }

    /** The TFT has gone off after a real ride: the film can be made, and the dashcam still has its clips. */
    fun onRideOver(ctx: Context) {
        if (!on(ctx)) return
        save(ctx)
        val km = RideMeter.savedKm(ctx)
        if (km < TELL_KM || km - prefs(ctx).getFloat("told", 0f) in -0.05..2.0) return
        prefs(ctx).edit().putFloat("told", km.toFloat()).apply()
        LogBus.log("[FILM] ${TftPanel.kmText(km)} km, ${synchronized(this) { line.size }} moments")
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Il film del giro", NotificationManager.IMPORTANCE_LOW))
        val open = Intent(ctx, it.vogepocket.app.MainActivity::class.java).putExtra("page", "film").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val text = "Accendi il quadro e tocca qui: scelgo i momenti migliori e li monto in mezzo minuto di video."
        nm.notify(NOTE_ID, Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome).setContentTitle("Il film del giro: ${TftPanel.kmText(km)} km")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, NOTE_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }

    /** For the page that makes the film: [[time, metres, km/h, lean, height], …], at most one a second. */
    @Synchronized
    fun json(ctx: Context, full: Boolean): JSONObject {
        load(ctx)
        val o = JSONObject().put("on", on(ctx)).put("km", RideMeter.savedKm(ctx)).put("ms", RideMeter.savedMs(ctx)).put("riding", RideMeter.counting)
            .put("name", TftWelcome.name(ctx)).put("sets", prefs(ctx).getLong("sets", 0L)).put("count", line.size)
        if (line.isNotEmpty()) o.put("from", line.first().at).put("to", line.last().at)
        if (full) o.put("line", JSONArray().also { a ->
            for (p in line) a.put(JSONArray().put(p.at).put(Math.round(p.m)).put(Math.round(p.kmh)).put(String.format(Locale.ROOT, "%.1f", p.lean).toDouble()).put(if (p.alt.isNaN()) JSONObject.NULL else Math.round(p.alt)))
        })
        return o
    }
}
