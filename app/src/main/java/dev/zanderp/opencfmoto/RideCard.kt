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
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.location.Location
import android.os.Build
import android.util.Base64
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Cartolina del giro»: a picture of the ride to send to the friends, with its line, the kilometres and the bends.
 *
 * Off until the rider asks for it: it is the only thing of «Il tuo quadro» that keeps the route. One ride at a time, in a file
 * that only Plancia can read and that Android's backup doesn't take; it goes away with the next ride, with «Azzera» and when
 * the card is switched off. The picture has no map and no street names, and leaves out the first and last 500 metres.
 */
object RideCard {
    private const val PREFS = "ride_card"
    private const val FILE = "giro.bin"
    private const val APART_M = 12.0
    private const val MAX = 12_000
    private const val MIN_KM = 1.0
    /** Below this a stop isn't worth a notification. */
    private const val TELL_KM = 5.0
    private const val CHANNEL = "cartolina"
    private const val NOTE_ID = 4750
    const val EXTRA_OPEN = "plancia_cartolina"

    private val line = ArrayList<Track.Pt>()
    private var saved = 0
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, FILE)

    fun on(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("on", on).apply()
        if (!on) clear(ctx)
        LogBus.log("[GIRO] card ${if (on) "on" else "off, its line deleted"}")
        TftPanel.refresh(ctx)
    }

    fun json(ctx: Context): JSONObject {
        val km = RideMeter.savedKm(ctx)
        return JSONObject().put("on", on(ctx)).put("ready", on(ctx) && km >= MIN_KM).put("km", TftPanel.kmText(km))
            // When the page draws it again: at every kilometre while riding, exactly at the end.
            .put("mark", "${if (RideMeter.counting) km.toInt().toString() else TftPanel.kmText(km)}|${TftWelcome.name(ctx)}|${RideMeter.counting}")
    }

    // ---------- the line ----------

    @Synchronized
    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true; line.clear()
        try {
            val f = file(ctx)
            if (f.isFile) DataInputStream(f.inputStream().buffered()).use { d -> repeat((f.length() / 20).toInt().coerceAtMost(MAX * 2)) { line.add(Track.Pt(d.readDouble(), d.readDouble(), d.readFloat())) } }
        } catch (e: Exception) { LogBus.log("[GIRO] line unreadable: $e") }
        saved = line.size
    }

    /** One good position of a scooter that is moving, from [RideMeter]. */
    @Synchronized
    fun add(ctx: Context, l: Location) {
        load(ctx)
        val p = Track.Pt(l.latitude, l.longitude, if (l.hasAltitude()) l.altitude.toFloat() else Float.NaN)
        if (line.isNotEmpty() && Track.metres(line.last(), p) < APART_M) return
        line.add(p)
        if (line.size > MAX) {                                      // a very long day: half the points are plenty
            val half = line.filterIndexed { i, _ -> i % 2 == 0 }; line.clear(); line.addAll(half); saved = -1
        }
    }

    @Synchronized
    fun save(ctx: Context) {
        if (!loaded || saved == line.size) return
        try {
            val again = saved < 0
            val b = ByteArrayOutputStream()
            DataOutputStream(b).use { d -> for (i in (if (again) 0 else saved) until line.size) { val p = line[i]; d.writeDouble(p.lat); d.writeDouble(p.lon); d.writeFloat(p.alt) } }
            if (again) file(ctx).writeBytes(b.toByteArray()) else file(ctx).appendBytes(b.toByteArray())
            saved = line.size
        } catch (e: Exception) { LogBus.log("[GIRO] line not saved: $e") }
    }

    @Synchronized
    fun clear(ctx: Context) {
        line.clear(); saved = 0; loaded = true
        try { file(ctx).delete() } catch (_: Exception) {}
        try { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID) } catch (_: Exception) {}
    }

    // ---------- the end of the ride ----------

    /** The TFT has gone off: the card is ready, without a sound. */
    fun onRideOver(ctx: Context) {
        if (!on(ctx)) return
        save(ctx)
        val km = RideMeter.savedKm(ctx)
        if (km < TELL_KM || km - prefs(ctx).getFloat("told", 0f) in -0.05..2.0) return   // «told» is kept with less precision: a hair less isn't a new ride
        prefs(ctx).edit().putFloat("told", km.toFloat()).apply()
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Cartolina del giro", NotificationManager.IMPORTANCE_LOW))
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_OPEN, true)
        nm.notify(NOTE_ID, Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome).setContentTitle("La cartolina del giro è pronta")
            .setContentText("${TftPanel.kmText(km)} km. Tocca per vederla e mandarla al gruppo.").setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, NOTE_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
        LogBus.log("[GIRO] card ready: ${TftPanel.kmText(km)} km, ${line.size} points")
    }

    // ---------- the picture ----------

    private const val W = 1080
    private const val H = 1350
    private const val LIME = 0xFFC4F03B.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val MUTED = 0xFFAABAB0.toInt()
    private const val RULE = 0xFF303A30.toInt()
    private const val GROUND = 0xFF0E1612.toInt()

    fun draw(ctx: Context): Bitmap {
        val all = synchronized(this) { load(ctx); ArrayList(line) }
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun face(f: String) = try { Typeface.createFromAsset(ctx.assets, "fonts/$f") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        val big = face("barlow-condensed-800-italic.ttf"); val text = face("inter-700.ttf")
        fun put(t: String, x: Float, base: Float, size: Float, color: Int, f: Typeface, right: Boolean = false, room: Float = 0f) {
            p.style = Paint.Style.FILL; p.color = color; p.typeface = f; p.textSize = size; p.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
            if (room > 0) p.measureText(t).let { if (it > room) p.textSize = size * room / it }
            c.drawText(t, x, base, p)
        }
        c.drawColor(GROUND)
        put("IL GIRO DI OGGI".takeIf { RideMeter.today(ctx) } ?: "IL MIO GIRO", 64f, 138f, 118f, WHITE, big)
        val who = TftWelcome.name(ctx)
        put(SimpleDateFormat("EEEE d MMMM", Locale.ITALY).format(Date(RideMeter.savedAtMs(ctx))).replaceFirstChar { it.uppercase() } + if (who.isEmpty()) "" else " · $who", 68f, 192f, 34f, MUTED, text, room = 940f)
        shape(c, p, Track.plane(Track.trimmed(all)))
        val ms = RideMeter.savedMs(ctx)
        val cells = arrayListOf("KM" to TftPanel.kmText(RideMeter.savedKm(ctx)), "IN SELLA" to "${ms / 3_600_000L}:${String.format(Locale.ROOT, "%02d", ms / 60_000L % 60)}")
        cells.add("SALITA" to "${Track.climb(all)} m"); cells.add("CURVE" to Track.bends(all).toString())
        cells.forEachIndexed { i, (name, v) ->
            val x = 64f + (i % 2) * 500f; val y = 816f + (i / 2) * 220f
            p.style = Paint.Style.FILL; p.color = RULE; c.drawRect(x, y, x + 452f, y + 3f, p)
            put(name, x, y + 50f, 30f, MUTED, text); put(v, x, y + 176f, 148f, if (i == 0) LIME else WHITE, big, room = 440f)
        }
        put("PLANCIA", 64f, 1310f, 58f, LIME, big); put("Community SR450X Italia", 1016f, 1306f, 28f, MUTED, text, right = true)
        return b
    }

    private fun shape(c: Canvas, p: Paint, pts: List<Pair<Double, Double>>) {
        if (pts.size < 2) return
        val w = pts.maxOf { it.first } - pts.minOf { it.first }; val h = pts.maxOf { it.second } - pts.minOf { it.second }
        val k = minOf(860 / maxOf(w, 1.0), 480 / maxOf(h, 1.0)); val cx = 540f; val cy = 500f
        fun x(q: Pair<Double, Double>) = cx + (q.first * k).toFloat()
        fun y(q: Pair<Double, Double>) = cy + (q.second * k).toFloat()
        val path = Path().apply { moveTo(x(pts[0]), y(pts[0])); for (i in 1 until pts.size) lineTo(x(pts[i]), y(pts[i])) }
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        p.color = LIME; p.alpha = 110; p.strokeWidth = 26f; p.maskFilter = BlurMaskFilter(24f, BlurMaskFilter.Blur.NORMAL); c.drawPath(path, p)
        p.maskFilter = null; p.alpha = 255; p.strokeWidth = 12f; c.drawPath(path, p)
        p.style = Paint.Style.FILL
        for ((q, color) in listOf(pts.first() to WHITE, pts.last() to LIME)) { p.color = GROUND; c.drawCircle(x(q), y(q), 21f, p); p.color = color; c.drawCircle(x(q), y(q), 14f, p) }
    }

    /** For the page: a small copy, as text. */
    fun preview(ctx: Context): String = try {
        val full = draw(ctx); val small = Bitmap.createScaledBitmap(full, 540, 675, true); full.recycle()
        val o = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, 88, o); small.recycle()
        "data:image/jpeg;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    } catch (e: Exception) { LogBus.log("[GIRO] no preview: $e"); "" }

    fun share(ctx: Context) {
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, "Plancia_giro.png")
        val b = draw(ctx); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle()
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri("", uri)
        ctx.startActivity(Intent.createChooser(send, "Manda la cartolina"))
        LogBus.log("[GIRO] card shared")
    }
}
