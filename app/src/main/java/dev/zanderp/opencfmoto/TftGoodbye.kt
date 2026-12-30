// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The end: the kilometres of the ride, a goodbye by name while the scooter turns away, and the picture goes out like an old
 * television. It is shown when the rider presses «Scollega», in the app or in the notification: once the key is off the TFT
 * has no power any more and nothing can be shown there (logs of 29 and 30 Dec 2026: the last picture is asked for in that instant).
 */
object TftGoodbye {
    private const val PREFS = "tft_goodbye"
    /** With kilometres to tell, and without. */
    private const val MS = 7_300L
    private const val SKIP = 2_900L
    /** The end of the film is black: the link is closed there, so that the map doesn't come back for a moment. */
    private const val DARK = 450L
    private const val FRAMES = 30

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun on(ctx: Context) = prefs(ctx).getBoolean("on", true)
    fun setOn(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()

    /** Plays it and says after how long the link can be closed. */
    fun play(ctx: Context, vp: VideoPipeline): Long {
        val film = Film(ctx.applicationContext)
        vp.showMovingCard(film.ms, film::frame, film::close)
        return film.ms - DARK
    }

    /** «Guarda l'arrivederci», without leaving. False: the TFT isn't connected. */
    fun preview(ctx: Context): Boolean {
        val vp = AaVideoBridge.pipeline ?: return false
        if (ConnectionState.phase != Phase.STREAMING) return false
        play(ctx, vp)
        return true
    }

    private class Film(private val app: Context) {
        private val who = TftWelcome.name(app)
        private val km = RideMeter.savedKm(app)
        private val riding = RideMeter.savedMs(app)
        /** Only if these are the kilometres of now: with the position not allowed they would be those of another day. */
        private val far = km >= 0.1 && RideMeter.counting
        private val start = if (far) 0L else SKIP
        val ms = MS - start
        private val hour = SimpleDateFormat("HH:mm", Locale.ITALY).format(Date())
        private val inSaddle = "${riding / 3_600_000L}:${String.format(Locale.ROOT, "%02d", riding / 60_000L % 60)} in sella" +
            (if (riding > 120_000L) "  ·  ${(km / (riding / 3_600_000.0)).roundToInt()} km/h di media" else "")
        private val big = try { Typeface.createFromAsset(app.assets, "fonts/barlow-condensed-800-italic.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        private val text = try { Typeface.createFromAsset(app.assets, "fonts/inter-700.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var scene: Bitmap? = null
        private var screen: Bitmap? = null
        private var night: Bitmap? = null
        private var picture: Bitmap? = null
        private var shown = -1
        private var ended = false

        private fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        private fun out(x: Float) = 1 - (1 - x.coerceIn(0f, 1f)).let { it * it * it }
        private fun new(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        private fun scooter(n: Int): Bitmap? {
            if (n == shown) return picture
            fun open(o: BitmapFactory.Options): Bitmap? = try {
                app.assets.open(String.format(Locale.ROOT, "tft/intro/%02d.webp", n)).use { BitmapFactory.decodeStream(it, null, o) }
            } catch (_: Exception) { null }
            val o = BitmapFactory.Options().apply { inMutable = true; inBitmap = picture }
            val b = open(o) ?: open(BitmapFactory.Options().apply { inMutable = true })
            if (b != null) { picture = b; shown = n }
            return picture
        }

        /** The same night as at the start, with a green light on the road. */
        private fun ground(w: Int, h: Int): Bitmap = night ?: new(w, h).also { b ->
            val c = Canvas(b); p.reset(); p.isAntiAlias = true
            p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF0C161E.toInt(), 0xFF0C160E.toInt(), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            c.save(); c.translate(w / 2f, h * 0.62f); c.scale(2.4f, 1f)
            p.shader = RadialGradient(0f, 0f, h * 0.45f, intArrayOf(0x70346018, 0x30345018, 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(0f, 0f, h * 0.45f, p); c.restore(); p.shader = null
            night = b
        }

        fun frame(w: Int, h: Int, at: Long): Bitmap? {
            if (ended) return null
            val t = at + start
            if (t < OFF) return (scene ?: new(w, h).also { scene = it }).also { draw(Canvas(it), w, h, t, at) }
            val last = scene ?: new(w, h).also { scene = it; draw(Canvas(it), w, h, OFF - 1, OFF) }
            return (screen ?: new(w, h).also { screen = it }).also { off(Canvas(it), last, w.toFloat(), h.toFloat(), t - OFF) }
        }

        private fun draw(c: Canvas, w: Int, h: Int, t: Long, at: Long) {
            c.drawColor(0xFF000000.toInt())
            val light = ease(at / 420f)
            p.reset(); p.isAntiAlias = true; p.isFilterBitmap = true; p.alpha = (255 * light).toInt()
            c.drawBitmap(ground(w, h), 0f, 0f, p)
            val k = minOf(w / 1024f, h / 464f)
            c.save(); c.translate((w - 1024 * k) / 2, (h - 464 * k) / 2); c.scale(k, k)
            // the scooter waits while the ride is told, then turns away
            val gone = ease((t - 3500L) / 2100f)
            scooter(((FRAMES - 1) * (1 - gone)).roundToInt())?.let { p.alpha = (255 * light).toInt(); c.drawBitmap(it, null, RectF(-220f, 0f, 804f, 464f), p) }
            fun put(s: String, y: Float, size: Float, color: Int, face: Typeface, a: Float, dx: Float) {
                if (a <= 0f) return
                p.typeface = face; p.textSize = size; p.textAlign = Paint.Align.LEFT
                val m = p.measureText(s); if (m > 425f) p.textSize = size * 425f / m
                p.color = color; p.alpha = (255 * a * light).toInt(); c.drawText(s, 573f + dx, y, p)
            }
            if (far) {
                val say = out((t - 250L) / 450f) * (1 - ease((t - 3050L) / 300f)); val dx = (1 - out((t - 250L) / 450f)) * 40 - ease((t - 3050L) / 300f) * 30
                put("HAI PERCORSO", 150f, 26f, MUTED, text, say, dx)
                put(TftPanel.kmText(km * out((t - 400L) / 1500f)) + " km", 276f, 150f, LIME, big, say, dx)
                put(inSaddle, 330f, 26f, WHITE, text, out((t - 1500L) / 450f) * say, dx)
            }
            val bye = out((t - 3250L) / 450f); val dx = (1 - bye) * 40
            put(if (who.isEmpty()) "ARRIVEDERCI" else "ARRIVEDERCI,", 201f, 100f, WHITE, big, bye, dx)
            put(if (who.isEmpty()) "ALLA PROSSIMA" else who.uppercase(Locale.ITALY), 297f, 113f, LIME, big, bye, dx)
            put(if (far) "$hour  ·  ${TftPanel.kmText(km)} km" else hour, 344f, 28f, SOFT, text, out((t - 3600L) / 400f), dx)
            c.restore()
        }

        /** The old television: the picture shuts into a line, the line into a point, the point goes out. */
        private fun off(c: Canvas, last: Bitmap, w: Float, h: Float, t: Long) {
            c.drawColor(0xFF000000.toInt())
            val cx = w / 2; val cy = h / 2
            val shut = ease(t / SHUT.toFloat()); val close = ease((t - SHUT) / CLOSE.toFloat()); val fade = ((t - SHUT - CLOSE) / FADE.toFloat()).coerceIn(0f, 1f)
            if (fade >= 1f) return
            val hw = maxOf(w / 2 * (1 - close), 5f); val hh = maxOf(h / 2 * (1 - shut), 2.6f)
            p.reset(); p.isAntiAlias = true; p.isFilterBitmap = true
            if (close <= 0f) c.drawBitmap(last, null, RectF(0f, cy - hh, w, cy + hh), p)
            // the light gathers as the picture gets smaller
            p.color = 0xFFF4FFE0.toInt(); p.alpha = (255 * minOf(1f, shut * shut * 1.05f) * (1 - fade)).toInt()
            val round = if (close > 0f) hh else 0f
            c.drawRoundRect(cx - hw, cy - hh, cx + hw, cy + hh, round, round, p)
            val glow = shut * shut * shut * (1 - fade)
            if (glow > 0.02f) {
                val r = maxOf(hw * 1.05f, 46f)
                c.save(); c.translate(cx, cy); c.scale(r / 100f, if (close > 0f) 0.30f + 0.10f * close else 0.30f)
                p.shader = RadialGradient(0f, 0f, 100f, intArrayOf(0xB0C4F03B.toInt(), 0x40C4F03B, 0x00C4F03B), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                p.alpha = (255 * glow).toInt(); c.drawCircle(0f, 0f, 100f, p); p.shader = null; c.restore()
                if (hh < 14f) { p.color = 0xFFFFFFFF.toInt(); p.alpha = (255 * glow).toInt(); c.drawRoundRect(cx - hw, cy - hh * 0.7f, cx + hw, cy + hh * 0.7f, round, round, p) }
            }
        }

        /** The dash has taken its last picture. */
        fun close() { ended = true; for (x in listOf(scene, screen, night, picture)) x?.recycle(); scene = null; screen = null; night = null; picture = null }
    }

    private const val OFF = 5_900L
    private const val SHUT = 330L
    private const val CLOSE = 260L
    private const val FADE = 340L
    private const val LIME = 0xFFC4F03B.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val SOFT = 0xFFDBE5DF.toInt()
    private const val MUTED = 0xFFAABAB0.toInt()
}
