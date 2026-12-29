// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The start: when the TFT connects the scooter lights up and says hello by name, then the map takes over. It lasts as long
 * as Android Auto needs to put itself in order anyway, and it isn't shown again if the link drops for a moment.
 */
object TftWelcome {
    private const val PREFS = "tft_welcome"
    private const val MS = 4_600L
    /** A link that comes back within this time isn't a new start. */
    private const val AGAIN_MS = 120_000L
    private const val FRAMES = 30
    private const val MOVE_FROM = 300L
    private const val MOVE_MS = 1_900L
    private const val MAX_NAME = 24

    @Volatile private var lastAt = 0L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun on(ctx: Context) = prefs(ctx).getBoolean("on", true)
    fun setOn(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()

    private fun clean(name: String) = name.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim().take(MAX_NAME).trim()
    fun name(ctx: Context): String = prefs(ctx).getString("name", null) ?: prefs(ctx).getString("profile", "").orEmpty()
    /** Written in the TFT section: it counts more than the profile's. */
    fun setName(ctx: Context, name: String) = prefs(ctx).edit().putString("name", clean(name)).apply()
    /** The nickname of Plancia's profile, used until the rider writes another one here. */
    fun setProfileName(ctx: Context, name: String) = prefs(ctx).edit().putString("profile", clean(name)).apply()

    fun json(ctx: Context): JSONObject = JSONObject().put("on", on(ctx)).put("name", name(ctx))

    /** The dash is ready for pictures. */
    fun onDashReady(ctx: Context, vp: VideoPipeline) {
        if (!on(ctx)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastAt > 0 && now - lastAt < AGAIN_MS) return
        lastAt = now
        play(ctx, vp)
    }

    /** «Guardala adesso». False: the TFT isn't connected. */
    fun preview(ctx: Context): Boolean {
        val vp = AaVideoBridge.pipeline ?: return false
        if (ConnectionState.phase != Phase.STREAMING || DvrLive.cam != null) return false
        play(ctx, vp)
        return true
    }

    private fun play(ctx: Context, vp: VideoPipeline) {
        val film = Film(ctx.applicationContext)
        vp.showMovingCard(MS, film::frame, film::close)
    }

    /** Everything needed for one showing; used and thrown away on the GL thread. */
    private class Film(private val app: Context) {
        private val who: String = TftWelcome.name(app)
        private val line = listOfNotNull(
            DashPhone.outsideC(app)?.let { "${Math.round(it)}°" },
            SimpleDateFormat("HH:mm", Locale.ITALY).format(Date()),
            "Buona strada".takeIf { who.isNotEmpty() } ?: SimpleDateFormat("EEEE d MMMM", Locale.ITALY).format(Date()),
        ).joinToString("  ·  ")
        private val big = try { Typeface.createFromAsset(app.assets, "fonts/barlow-condensed-800-italic.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        private val text = try { Typeface.createFromAsset(app.assets, "fonts/inter-700.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var sheet: Bitmap? = null
        private var ground: Bitmap? = null
        private var picture: Bitmap? = null
        private var shown = -1
        private var ended = false

        private fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        private fun out(x: Float) = 1 - (1 - x.coerceIn(0f, 1f)).let { it * it * it }

        private fun scooter(n: Int): Bitmap? {
            if (n == shown) return picture
            val o = BitmapFactory.Options().apply { inMutable = true; inBitmap = picture }
            val b = try { app.assets.open(String.format(Locale.ROOT, "tft/intro/%02d.webp", n)).use { BitmapFactory.decodeStream(it, null, o) } }
                catch (_: Exception) { o.inBitmap = null; try { app.assets.open(String.format(Locale.ROOT, "tft/intro/%02d.webp", n)).use { BitmapFactory.decodeStream(it, null, o) } } catch (_: Exception) { null } }
            if (b != null) { picture = b; shown = n }
            return picture
        }

        /** Night, with a green light on the road. */
        private fun back(w: Int, h: Int): Bitmap = ground ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); p.reset(); p.isAntiAlias = true
            p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF0C161E.toInt(), 0xFF0C160E.toInt(), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            c.save(); c.translate(w / 2f, h * 0.62f); c.scale(2.4f, 1f)
            p.shader = RadialGradient(0f, 0f, h * 0.45f, intArrayOf(0x70346018, 0x30345018, 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(0f, 0f, h * 0.45f, p); c.restore(); p.shader = null
            ground = b
        }

        fun frame(w: Int, h: Int, t: Long): Bitmap? {
            if (ended) return null
            val b = sheet ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { sheet = it }
            val c = Canvas(b); c.drawColor(0xFF000000.toInt())
            val light = ease((t - MOVE_FROM) / 1300f)
            if (light <= 0f) return b
            val leave = 1 - ease((t - (MS - 280L)) / 260f)
            val night = back(w, h)
            p.reset(); p.isAntiAlias = true; p.isFilterBitmap = true
            p.alpha = (255 * light * leave).toInt(); c.drawBitmap(night, 0f, 0f, p)
            val k = minOf(w / 1024f, h / 464f)
            c.save(); c.translate((w - 1024 * k) / 2, (h - 464 * k) / 2); c.scale(k, k)
            // the scooter turns towards the rider, then makes room for the name
            val go = (t - MOVE_FROM) / MOVE_MS.toFloat()
            val pic = scooter(Math.round((FRAMES - 1) * go.coerceIn(0f, 1f)))
            val aside = -220f * ease((t - 1750L) / 650f)
            if (pic != null) {
                val l = 0.10f + 0.90f * light
                p.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(l, 0f, 0f, 0f, 0f, 0f, l, 0f, 0f, 0f, 0f, 0f, l, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
                p.alpha = (255 * leave).toInt()
                c.drawBitmap(pic, null, RectF(aside, 0f, 1024f + aside, 464f), p); p.colorFilter = null
            }
            val say = out((t - 2050L) / 450f)
            if (say > 0f) {
                val x = 573f + (1 - say) * 40
                fun put(s: String, y: Float, size: Float, color: Int, face: Typeface, a: Float) {
                    p.typeface = face; p.textSize = size; p.textAlign = Paint.Align.LEFT
                    val m = p.measureText(s); if (m > 425f) p.textSize = size * 425f / m
                    p.color = color; p.alpha = (255 * a * leave).toInt(); c.drawText(s, x, y, p)
                }
                put(if (who.isEmpty()) "BUONA" else "CIAO,", 201f, 100f, 0xFFFFFFFF.toInt(), big, say)
                put(if (who.isEmpty()) "STRADA" else who.uppercase(Locale.ITALY), 297f, 113f, 0xFFC4F03B.toInt(), big, say)
                put(line, 344f, 28f, 0xFFDBE5DF.toInt(), text, out((t - 2400L) / 400f))
            }
            c.restore()
            return b
        }

        /** The dash has taken its last picture. */
        fun close() { ended = true; for (x in listOf(sheet, ground, picture)) x?.recycle(); sheet = null; ground = null; picture = null }
    }
}
