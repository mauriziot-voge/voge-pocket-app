// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * «Il tuo quadro»: beside the map, in the column that the dashcam leaves free, the readings that the rider has chosen. The
 * dashcam always comes first: as long as it is on the TFT this isn't there, and it comes back when the dashcam goes.
 *
 * Everything comes from the phone (clock, battery, GPS, sensors, weather): the scooter says nothing about itself over this
 * link, so what can't be known isn't shown.
 */
object TftPanel {
    enum class Face(val id: String, val needsPosition: Boolean) {
        OFF("off", false),
        /** Big clock, kilometres, phone battery. */
        ESSENTIAL("essenziale", true),
        /** Clock and battery, kilometres and riding time, average and temperature. */
        TRIP("viaggio", true),
        /** The scooter that leans with the rider. */
        LEAN("piega", true),
    }

    private const val PREFS = "tft_panel"
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "tft-panel").apply { isDaemon = true } }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun face(ctx: Context): Face = prefs(ctx).getString("face", null).let { id -> Face.entries.firstOrNull { it.id == id } } ?: Face.OFF

    /** The rider's choice: at once, also with the TFT connected. */
    fun choose(ctx: Context, id: String) {
        val f = Face.entries.firstOrNull { it.id == id } ?: return
        if (f == face(ctx)) return
        prefs(ctx).edit().putString("face", f.id).apply()
        LogBus.log("[PANEL] screen: ${f.id}")
        apply(ctx, openMap = true)
    }

    fun json(ctx: Context): JSONObject = face(ctx).let { f ->
        JSONObject().put("face", f.id).put("km", String.format(Locale.ITALY, "%.1f", RideMeter.savedKm(ctx)))
            .put("always", BackgroundLocationAsk.granted(ctx)).put("gps", RideMeter.gps)
    }

    /** Every change of [ConnectionState]. */
    fun onPhase(ctx: Context, p: Phase) {
        when (p) {
            Phase.STREAMING -> apply(ctx, openMap = false)          // [TftMap.onPhase] opens the map in a moment
            Phase.STOPPED, Phase.ERROR, Phase.IDLE, Phase.WAITING_FOR_BIKE -> worker.execute { RideMeter.stop() }
            else -> {}                                              // a link that drops for a moment: go on counting
        }
    }

    private fun apply(ctx: Context, openMap: Boolean) {
        val app = ctx.applicationContext
        worker.execute {
            try {
                val pipe = AaVideoBridge.pipeline
                val f = face(app)
                if (pipe == null || ConnectionState.phase != Phase.STREAMING) return@execute
                if (f == Face.OFF) { pipe.setPanel(null, null, 0); RideMeter.stop() }
                else {
                    RideMeter.start(app, lean = f == Face.LEAN)
                    if (f == Face.TRIP) DashCards.refreshWeather(app)
                    pipe.setPanel({ w, h -> draw(app, f, w, h) }, { signature(app, f) }, if (f == Face.LEAN) 125L else 500L)
                }
                fit(app, openMap)
            } catch (e: Exception) { LogBus.log("[PANEL] $e") }
        }
    }

    /** The dashcam has just left the TFT ([beside]: it had its column already): its column is ours again. */
    fun afterCamera(ctx: Context, beside: Boolean) {
        val app = ctx.applicationContext
        worker.execute { try { fit(app, openMap = !beside) } catch (e: Exception) { LogBus.log("[PANEL] $e") } }
    }

    /** Android Auto lays itself out in what the column leaves free; the whole dash when there is no column. */
    private fun fit(app: Context, openMap: Boolean) {
        if (DvrLive.cam != null) return                             // the dashcam has its own
        val pipe = AaVideoBridge.pipeline ?: return
        val px = pipe.splitRightPx()
        AaVideoBridge.rightMarginSink?.invoke(px)
        if (openMap && px > 0) TftMap.onColumn(app)
    }

    // ---------- readings ----------

    /** One set of readings, already as they are written: when none changes, nothing is drawn. */
    internal data class Shown(
        val time: String, val day: String, val km: String, val moving: String, val battery: Int?,
        val average: String, val outside: String?, val altitude: String?, val lean: Int?, val gps: Boolean,
    )

    private val hm = SimpleDateFormat("HH:mm", Locale.ITALY)
    private val dayFmt = SimpleDateFormat("EEEE d MMMM", Locale.ITALY)

    private fun read(app: Context, f: Face): Shown {
        val now = Date()
        val ms = RideMeter.movingMs
        return Shown(
            time = hm.format(now), day = dayFmt.format(now).uppercase(Locale.ITALY),
            km = kmText(RideMeter.km), moving = "${ms / 3_600_000L}:${String.format(Locale.ROOT, "%02d", ms / 60_000L % 60)}",
            battery = DashPhone.battery(app),
            average = RideMeter.averageKmh?.let { Math.round(it).toString() } ?: "–",
            outside = if (f == Face.TRIP) DashPhone.outsideC(app)?.let { "${Math.round(it)}°" } else null,
            altitude = if (f == Face.TRIP) RideMeter.altitudeM?.let { Math.round(it / 5) * 5 }?.toString() else null,
            lean = if (f == Face.LEAN) RideMeter.leanDeg else null,
            gps = RideMeter.gps,
        )
    }

    internal fun kmText(km: Double): String = if (km < 999.95) String.format(Locale.ITALY, "%.1f", km) else String.format(Locale.ITALY, "%.0f", km)

    private fun signature(app: Context, f: Face): Any = read(app, f)

    // ---------- drawing (GL thread) ----------

    private const val LIME = 0xFFC4F03B.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val MUTED = 0xFFAABAB0.toInt()
    private const val GROUND = 0xFF0C120E.toInt()
    private const val RULE = 0xFF2C3A30.toInt()
    private const val AMBER = 0xFFFFC24B.toInt()

    private var bmp: Bitmap? = null
    private var scooter: Bitmap? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var big: Typeface? = null
    private var text: Typeface? = null

    private fun draw(app: Context, f: Face, w: Int, h: Int): Bitmap {
        if (big == null) big = try { Typeface.createFromAsset(app.assets, "fonts/barlow-condensed-800-italic.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        if (text == null) text = try { Typeface.createFromAsset(app.assets, "fonts/inter-700.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        val b = bmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp?.recycle(); bmp = it }
        // Drawn on a sheet of 410 × 464, the column of the SR450X, and scaled for any other.
        val c = Canvas(b); val k = minOf(w / 410f, h / 464f)
        c.drawColor(GROUND)
        fill(LIME); c.drawRect(0f, 0f, maxOf(2f, 2 * k), h.toFloat(), p)
        c.save(); c.translate((w - 410 * k) / 2, (h - 464 * k) / 2); c.scale(k, k)
        val s = read(app, f)
        when (f) { Face.ESSENTIAL -> essential(c, s); Face.TRIP -> trip(c, s); Face.LEAN -> lean(app, c, s); Face.OFF -> {} }
        c.restore()
        return b
    }

    private fun fill(color: Int) { p.style = Paint.Style.FILL; p.color = color }

    /** [y] is the middle of the figures, not their base: a number stays centred in its row whatever its size. */
    private fun put(c: Canvas, t: String, x: Float, y: Float, size: Float, color: Int, face: Typeface?, align: Paint.Align = Paint.Align.LEFT, room: Float = 0f) {
        fill(color); p.typeface = face; p.textSize = size; p.textAlign = align
        if (room > 0) { val m = p.measureText(t); if (m > room) p.textSize = size * room / m }
        val cap = p.textSize * (if (face === big) 0.70f else 0.727f)
        c.drawText(t, x, y + cap / 2, p)
    }
    private fun label(c: Canvas, t: String, x: Float, y: Float, align: Paint.Align = Paint.Align.LEFT, size: Float = 19f, color: Int = MUTED) = put(c, t, x, y, size, color, text, align)
    private fun rule(c: Canvas, y: Float) { fill(RULE); c.drawRect(30f, y - 1, 380f, y + 1, p) }

    private fun battery(c: Canvas, x: Float, y: Float, w: Float, h: Float, pct: Int) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f; p.color = 0xFF96A49C.toInt(); c.drawRoundRect(x, y - h / 2, x + w, y + h / 2, 4f, 4f, p)
        fill(0xFF96A49C.toInt()); c.drawRect(x + w + 3, y - h / 6, x + w + 8, y + h / 6, p)
        fill(if (pct <= 20) AMBER else LIME); c.drawRect(x + 5, y - h / 2 + 5, x + 5 + (w - 10) * pct / 100f, y + h / 2 - 5, p)
    }

    /** Kilometres are only counted with the GPS: say so when it isn't answering, instead of showing a number that stands still. */
    private fun kmLabel(s: Shown) = if (s.gps) "KM PARZIALI" else "CERCO IL GPS"
    private fun kmColor(s: Shown) = if (s.gps) MUTED else AMBER

    private fun essential(c: Canvas, s: Shown) {
        put(c, s.day, 205f, 38f, 20f, MUTED, text, Paint.Align.CENTER, 340f)
        put(c, s.time, 205f, 137f, 180f, WHITE, big, Paint.Align.CENTER, 356f)
        rule(c, 230f)
        label(c, kmLabel(s), 32f, 281f, color = kmColor(s)); put(c, s.km, 378f, 281f, 88f, LIME, big, Paint.Align.RIGHT, 190f)
        rule(c, 333f)
        label(c, "BATTERIA", 32f, 384f); label(c, "TELEFONO", 32f, 411f)
        s.battery?.let { battery(c, 174f, 398f, 62f, 34f, it); put(c, "$it%", 378f, 398f, 80f, if (it <= 20) AMBER else WHITE, big, Paint.Align.RIGHT, 128f) }
    }

    private fun trip(c: Canvas, s: Shown) {
        put(c, s.time, 32f, 63f, 100f, WHITE, big)
        s.battery?.let { battery(c, 248f, 57f, 40f, 24f, it); put(c, "$it%", 380f, 57f, 27f, if (it <= 20) AMBER else WHITE, text, Paint.Align.RIGHT) }
        rule(c, 121f)
        label(c, kmLabel(s), 32f, 155f, color = kmColor(s)); put(c, s.km, 32f, 215f, 82f, LIME, big, room = 172f)
        label(c, "IN SELLA", 222f, 155f); put(c, s.moving, 222f, 215f, 82f, WHITE, big, room = 156f)
        rule(c, 275f)
        label(c, "MEDIA KM/H", 32f, 309f); put(c, s.average, 32f, 380f, 100f, WHITE, big, room = 172f)
        if (s.outside != null) { label(c, "FUORI", 222f, 309f); put(c, s.outside, 222f, 380f, 100f, WHITE, big, room = 156f) }
        else if (s.altitude != null) { label(c, "ALTITUDINE M", 222f, 309f); put(c, s.altitude, 222f, 380f, 100f, WHITE, big, room = 156f) }
    }

    private fun lean(app: Context, c: Canvas, s: Shown) {
        label(c, "INCLINAZIONE", 205f, 26f, Paint.Align.CENTER)
        val a = (s.lean ?: 0).coerceIn(-45, 45)
        val cx = 205f; val cy = 251f; val r = 167f; val box = RectF(cx - r, cy - r, cx + r, cy + r)
        p.style = Paint.Style.STROKE; p.strokeWidth = 12f; p.strokeCap = Paint.Cap.ROUND
        p.color = 0xFF303C34.toInt(); c.drawArc(box, -150f, 120f, false, p)
        val turn = a * 60f / 45f
        if (a != 0) { p.color = LIME; c.drawArc(box, -90f + minOf(0f, turn), kotlin.math.abs(turn), false, p) }
        p.strokeCap = Paint.Cap.BUTT
        val rad = Math.toRadians((-90f + turn).toDouble())
        fill(WHITE); c.drawCircle(cx + r * Math.cos(rad).toFloat(), cy + r * Math.sin(rad).toFloat(), 11f, p)
        val img = scooter ?: try { app.assets.open("tft/art/quadro-scooter.webp").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }.also { scooter = it }
        if (img != null) {
            c.save(); c.rotate(a.toFloat(), cx, 236f)
            val w = 232f; val h = w * img.height / img.width; p.color = WHITE
            c.drawBitmap(img, null, RectF(cx - w / 2, 236f - h / 2, cx + w / 2, 236f + h / 2), p); c.restore()
        }
        put(c, if (s.lean == null) "–" else "${kotlin.math.abs(a)}°", cx + 4, 372f, 76f, WHITE, big, Paint.Align.CENTER)
        rule(c, 408f)
        put(c, s.time, 32f, 437f, 40f, WHITE, big)
        put(c, s.km + " km", 208f, 437f, 40f, if (s.gps) LIME else AMBER, big, Paint.Align.CENTER, 130f)
        s.battery?.let { put(c, "$it%", 378f, 437f, 40f, if (it <= 20) AMBER else WHITE, big, Paint.Align.RIGHT) }
    }
}
