// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import dev.zanderp.opencfmoto.TftPanel.AMBER
import dev.zanderp.opencfmoto.TftPanel.BLUE
import dev.zanderp.opencfmoto.TftPanel.Box
import dev.zanderp.opencfmoto.TftPanel.Cell
import dev.zanderp.opencfmoto.TftPanel.Face
import dev.zanderp.opencfmoto.TftPanel.GROUND
import dev.zanderp.opencfmoto.TftPanel.LIME
import dev.zanderp.opencfmoto.TftPanel.MUTED
import dev.zanderp.opencfmoto.TftPanel.RULE
import dev.zanderp.opencfmoto.TftPanel.Turn
import dev.zanderp.opencfmoto.TftPanel.WHITE
import dev.zanderp.opencfmoto.TftPanel.fill
import dev.zanderp.opencfmoto.TftPanel.label
import dev.zanderp.opencfmoto.TftPanel.p
import dev.zanderp.opencfmoto.TftPanel.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The screens of «Il tuo quadro» that go around the map, or take its place. Each one is a [DashScene]: drawn on a sheet of
 * 1024 × 464 and cut into the few pieces that aren't map.
 */
internal object TftScenes {
    fun of(app: Context, f: Face): DashScene = when (f) {
        Face.BOTTOM -> Bottom(app)
        Face.SIDES -> Sides(app)
        Face.GAUGES -> Gauges(app)
        Face.HORIZON -> Horizon(app)
        Face.RIBBON -> Ribbon(app)
        else -> Edge(app)
    }

    private val CENTER = Paint.Align.CENTER
    private val RIGHT = Paint.Align.RIGHT
    private val hm = SimpleDateFormat("HH:mm", Locale.ITALY)

    // ---------- colours ----------

    private fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f); var out = 0xFF
        for (s in intArrayOf(16, 8, 0)) { val x = a shr s and 0xFF; val y = b shr s and 0xFF; out = out shl 8 or Math.round(x + (y - x) * k) }
        return out
    }
    private fun clear(color: Int, alpha: Float) = Math.round(alpha.coerceIn(0f, 1f) * 255) shl 24 or (color and 0xFFFFFF)

    // ---------- where the sun is ----------

    /** [color] of the sky's rim now; [along] from -1, where the sun (or the moon) has come up, to 1, where it goes down; [left] is how much of this day, or of this night, is still to come. */
    internal class Light(val color: Int, val along: Float, val day: Boolean, val left: Float)

    /** Without a position, the middle of Italy: a wrong quarter of an hour is better than no sky. */
    private fun place(app: Context): Pair<Double, Double> = (RideMeter.here ?: RideExtras.lastLocation(app, 24 * 3_600_000L))?.let { it.latitude to it.longitude } ?: (41.9 to 12.5)

    internal fun light(lat: Double, lon: Double, now: Long): Light {
        val noon = 0xFF8ED8FF.toInt(); val gold = 0xFFFFD27A.toInt(); val fire = 0xFFFF7A3C.toInt(); val night = 0xFF8493FF.toInt()
        val (rise, set) = Sun.day(lat, lon, now) ?: return Light(noon, 0f, true, 0.5f)
        if (now in rise..set) {
            val done = (now - rise).toFloat() / (set - rise); val m = minOf(now - rise, set - now) / 60_000f
            return Light(if (m > 60) mix(gold, noon, (m - 60) / 90) else mix(fire, gold, m / 60), done * 2 - 1, true, 1 - done)
        }
        val from: Long; val to: Long
        if (now > set) { from = set; to = Sun.day(lat, lon, now + 43_200_000L)?.first?.takeIf { it > now } ?: (now + 1) }
        else { to = rise; from = Sun.day(lat, lon, now - 43_200_000L)?.second?.takeIf { it < now } ?: (now - 1) }
        val done = (now - from).toFloat() / (to - from); val m = minOf(now - from, to - now) / 60_000f
        return Light(mix(fire, night, m / 50), done * 2 - 1, false, 1 - done)
    }

    /** The sky at the height of the sun, for the hours to come. */
    private fun sky(altitude: Double): Int {
        val at = doubleArrayOf(-14.0, -9.0, -4.0, 0.0, 4.0, 12.0)
        val c = intArrayOf(0xFF0D1330.toInt(), 0xFF1D2547.toInt(), 0xFF6B3A63.toInt(), 0xFFE0703F.toInt(), 0xFFF2B25A.toInt(), 0xFF4A90C6.toInt())
        if (altitude <= at[0]) return c[0]
        for (i in 1 until at.size) if (altitude <= at[i]) return mix(c[i - 1], c[i], ((altitude - at[i - 1]) / (at[i] - at[i - 1])).toFloat())
        return c.last()
    }

    // ---------- pieces that the screens share ----------

    /** A scene that paints its areas one by one, each on its own bitmap. */
    private abstract class Base(val app: Context) : DashScene {
        override val covers = false
        private val sheets = HashMap<Int, Bitmap>()
        protected var turn: Turn? = null
        protected var frame = TftLook.Frame.TECH
        private var wearing = TftLook.PLANCIA

        protected abstract fun read(now: Date): List<Any?>
        /** Draws on the whole sheet; only area [i] is kept. */
        protected abstract fun draw(c: Canvas, i: Int)

        override fun look(): List<Any?> {
            wearing = TftLook.now(app); TftPanel.wear(wearing)
            frame = TftLook.frame(app); turn = TftPanel.turn()
            return read(Date()).map { listOf(it, wearing.id, frame) }
        }

        override fun paint(i: Int, w: Int, h: Int): Bitmap {
            TftPanel.fonts(app); TftPanel.wear(wearing)
            val a = areas[i]
            val b = sheets[i]?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { sheets.put(i, it)?.recycle() }
            if (a.opaque) b.eraseColor(GROUND) else b.eraseColor(0)
            val c = Canvas(b)
            c.scale(w / a.w.toFloat(), h / a.h.toFloat()); c.translate(-a.x.toFloat(), -a.y.toFloat())
            draw(c, i)
            p.shader = null; p.alpha = 255; p.strokeCap = Paint.Cap.BUTT; p.strokeJoin = Paint.Join.MITER
            return b
        }

        protected fun boxes(f: Face, now: Date): List<Box> = TftPanel.cells(app, f).map { TftPanel.box(app, it, now) }
        protected val light: Boolean get() = wearing.light
        protected val tileColor: Int get() = wearing.tile
        protected val trackColor: Int get() = wearing.track

        protected fun tile(c: Canvas, x: Float, y: Float, w: Float, h: Float, alpha: Float = 1f) {
            when (frame) {
                TftLook.Frame.LINE -> { fill(clear(tileColor, alpha)); c.drawRect(x, y, x + w, y + h, p); fill(LIME); c.drawRect(x, y, x + w, y + 3, p) }
                TftLook.Frame.ROUND -> {
                    fill(clear(tileColor, alpha)); c.drawRoundRect(x + 1, y + 1, x + w - 1, y + h - 1, 18f, 18f, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = RULE; c.drawRoundRect(x + 1, y + 1, x + w - 1, y + h - 1, 18f, 18f, p)
                }
                TftLook.Frame.TECH -> {
                    val k = 16f
                    val shape = Path().apply { moveTo(x + k, y + 1); lineTo(x + w - 1, y + 1); lineTo(x + w - 1, y + h - k); lineTo(x + w - k, y + h - 1); lineTo(x + 1, y + h - 1); lineTo(x + 1, y + k); close() }
                    fill(clear(tileColor, alpha)); c.drawPath(shape, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = RULE; c.drawPath(shape, p)
                    p.strokeWidth = 4f; p.color = LIME
                    c.drawPath(Path().apply { moveTo(x + 2, y + h * 0.41f); lineTo(x + 2, y + k); lineTo(x + k, y + 2); lineTo(x + w * 0.24f, y + 2) }, p)
                    p.color = clear(LIME, 0.55f)
                    c.drawPath(Path().apply { moveTo(x + w - 2, y + h * 0.66f); lineTo(x + w - 2, y + h - k); lineTo(x + w - k, y + h - 2); lineTo(x + w * 0.82f, y + h - 2) }, p)
                }
            }
        }

        /** Number, unit and drawing of a box, as a group around [x]; [y] is the middle of the figures. */
        protected fun value(c: Canvas, b: Box, x: Float, y: Float, size: Float, room: Float, ground: Int = tileColor) {
            val icon = if (b.icon != null) 58f else 0f
            var s = size; var u = 0f; var n = 0f
            fun measure() {
                p.typeface = TftPanel.big; p.textSize = s; n = p.measureText(b.value)
                p.textSize = s * 0.46f; u = if (b.unit.isEmpty()) 0f else p.measureText(b.unit) + s * 0.10f
            }
            measure(); if (n + u + icon > room) { s *= (room - icon) / (n + u); measure() }
            var at = x - (n + u + icon) / 2
            if (b.icon != null) { TftPanel.icon(c, b.icon, at + 24, y + 4, ground); at += icon }
            put(c, b.value, at, y, s, b.color, TftPanel.big)
            // on the same line as the number, not in its middle
            if (b.unit.isNotEmpty()) put(c, b.unit, at + n + s * 0.10f, y + s * 0.35f - s * 0.46f * 0.35f, s * 0.46f, MUTED, TftPanel.big)
        }

        /** The sign of the next turn, [z] times as large as in the column, around [x], [y]. */
        protected fun sign(c: Canvas, t: Turn, x: Float, y: Float, z: Float, ground: Int = GROUND) { c.save(); c.translate(x - 200f * z, y - 166f * z); c.scale(z, z); TftPanel.arrow(c, t, ground); c.restore() }

        protected fun gauge(c: Canvas, x: Float, y: Float, r: Float, width: Float, v: Int?, notch: Int) {
            val box = RectF(x - r, y - r, x + r, y + r); val lit = 240f * ((v ?: 0) / TftPanel.GAUGE).coerceIn(0f, 1f)
            p.style = Paint.Style.STROKE; p.strokeWidth = width; p.strokeCap = Paint.Cap.BUTT
            p.color = trackColor; c.drawArc(box, 150f, 240f, false, p)
            if (lit > 0) { p.color = LIME; c.drawArc(box, 150f, lit, false, p) }
            p.strokeWidth = 3f; p.color = notch
            for (i in 0..8) { val a = Math.toRadians(150.0 + 30 * i); val u = cos(a).toFloat(); val w = sin(a).toFloat(); val k = width / 2 + 1; c.drawLine(x + u * (r - k), y + w * (r - k), x + u * (r + k), y + w * (r + k), p) }
        }

        protected fun line(c: Canvas, x: Float, y: Float, w: Float) { fill(RULE); c.drawRect(x, y - 1, x + w, y + 1, p) }
    }

    private fun area(x: Int, y: Int, w: Int, h: Int, opaque: Boolean = false) = DashScene.Area(x, y, w, h, opaque)
    private fun speedLabel() = if (RideMeter.gps) "KM/H" else "CERCO IL GPS"

    // ---------- «In basso» ----------

    private class Bottom(app: Context) : Base(app) {
        override val areas = listOf(area(0, 340, 1024, 124, true), area(796, 10, 220, 88))
        override val insets = intArrayOf(0, 0, 0, 124)
        private var b = emptyList<Box>()
        override fun read(now: Date): List<Any?> { b = boxes(Face.BOTTOM, now); return listOf(b.take(3) to turn, b[3]) }

        override fun draw(c: Canvas, i: Int) {
            if (i == 1) {
                if (b[3].title.isEmpty()) return
                tile(c, 800f, 14f, 210f, 78f, 0.95f)
                if (b[3].icon != null) value(c, b[3], 905f, 53f, 62f, 184f)
                else { put(c, b[3].title, 905f, 31f, 13f, b[3].titleColor, TftPanel.text, CENTER, 180f); value(c, b[3], 905f, 64f, 46f, 184f) }
                return
            }
            val t = turn
            if (t != null) {
                tile(c, 6f, 346f, 1012f, 112f)
                sign(c, t, 84f, 402f, 0.44f, tileColor)
                put(c, t.far, 168f, 402f, 96f, WHITE, TftPanel.big, room = 260f)
                label(c, TftPanel.turnTitle(t), 452f, if (t.road.isEmpty()) 402f else 378f, size = 18f)
                if (t.road.isNotEmpty()) put(c, TftPanel.short(t.road), 452f, 417f, 34f, WHITE, TftPanel.text, room = 540f)
                return
            }
            b.take(3).forEachIndexed { k, o ->
                val x = 6f + k * 339f
                tile(c, x, 346f, 334f, 112f)
                put(c, o.title, x + 22, 369f, 16f, o.titleColor, TftPanel.text, room = 290f)
                value(c, o, x + 167, 416f, 78f, 292f)
            }
        }
    }

    // ---------- «Ai lati» ----------

    private class Sides(app: Context) : Base(app) {
        override val areas = listOf(area(0, 0, 232, 464, true), area(792, 0, 232, 464, true))
        override val insets = intArrayOf(232, 0, 232, 0)
        private var b = emptyList<Box>(); private var speed: Int? = null; private var gps = false
        override fun read(now: Date): List<Any?> { b = boxes(Face.SIDES, now); speed = RideMeter.speedKmh; gps = RideMeter.gps; return listOf(listOf(b.take(2), speed, gps, turn), b.drop(2)) }

        private fun cell(c: Canvas, o: Box, x: Float, y: Float, size: Float) { put(c, o.title, x, y, 16f, o.titleColor, TftPanel.text, CENTER, 206f); value(c, o, x, y + 47f, size, 206f, GROUND) }

        override fun draw(c: Canvas, i: Int) {
            if (i == 1) {
                b.drop(2).forEachIndexed { k, o -> cell(c, o, 908f, 26f + k * 116f, 76f); if (k > 0) line(c, 812f, 116f * k, 192f) }
                return
            }
            val t = turn
            if (t != null) {
                label(c, TftPanel.turnTitle(t).let { if (it.length > 18) it.substringBefore(',') else it }, 116f, 28f, CENTER, 15f)
                sign(c, t, 116f, 148f, 0.86f)
                put(c, t.far, 116f, 302f, 88f, WHITE, TftPanel.big, CENTER, 212f)
                var y = 370f
                for (row in rows(t.road)) { put(c, row, 116f, y, 21f, MUTED, TftPanel.text, CENTER, 212f); y += 29f }
                return
            }
            gauge(c, 116f, 128f, 92f, 17f, speed, GROUND)
            put(c, speed?.toString() ?: "–", 113f, 122f, 96f, WHITE, TftPanel.big, CENTER, 138f)
            label(c, if (gps) "KM/H" else "GPS…", 116f, 176f, CENTER, 17f, if (gps) LIME else AMBER)
            line(c, 20f, 226f, 192f); cell(c, b[0], 116f, 253f, 76f); line(c, 20f, 346f, 192f); cell(c, b[1], 116f, 372f, 68f)
        }

        /** A road's name on three short lines at most. */
        private fun rows(road: String): List<String> {
            val out = ArrayList<String>()
            for (w in road.split(' ')) if (w.isNotEmpty()) { val last = out.lastOrNull(); if (last != null && last.length + w.length < 17) out[out.size - 1] = "$last $w" else out.add(w) }
            return if (out.size > 3) out.take(2) + (out[2] + "…") else out
        }
    }

    // ---------- «Solo strumenti» ----------

    private class Gauges(app: Context) : Base(app) {
        override val covers = true
        override val areas = listOf(area(0, 0, 1024, 464, true))
        override val insets = IntArray(4)
        private var b = emptyList<Box>(); private var speed: Int? = null; private var gps = false
        private var back = TftLook.Back.SUNSET; private var mark = 0L
        private var ground: Bitmap? = null; private var groundKey = ""
        override fun read(now: Date): List<Any?> {
            b = boxes(Face.GAUGES, now); speed = RideMeter.speedKmh; gps = RideMeter.gps; back = TftLook.back(app); mark = TftLook.photoMark(app)
            return listOf(listOf(b, speed, gps, turn, back, mark))
        }

        /** The same picture under every drawing: made once. */
        private fun background(): Bitmap {
            val key = "$back|$mark|$GROUND|$LIME"
            ground?.let { if (key == groundKey) return it }
            val out = Bitmap.createBitmap(DashScene.W, DashScene.H, Bitmap.Config.ARGB_8888); val c = Canvas(out)
            val photo = if (back == TftLook.Back.PHOTO) TftLook.photo(app) else null
            c.drawColor(GROUND)
            when {
                photo != null -> { p.color = 0xFF000000.toInt(); c.drawBitmap(photo, null, RectF(0f, 0f, 1024f, 464f), p); photo.recycle(); shade(c, 0.55f, 0.30f) }
                back == TftLook.Back.PLAIN -> {
                    fill(LIME); p.shader = RadialGradient(512f, 236f, 520f, intArrayOf(clear(LIME, 0.20f), clear(LIME, 0.06f), clear(LIME, 0f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                    c.drawRect(0f, 0f, 1024f, 464f, p); p.shader = null
                }
                else -> { evening(c); shade(c, 0.62f, 0.34f) }
            }
            ground?.recycle(); ground = out; groundKey = key
            return out
        }

        private fun shade(c: Canvas, middle: Float, edge: Float) {
            val dark = if (light) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            fill(dark); p.shader = RadialGradient(512f, 210f, 620f, clear(dark, middle), clear(dark, edge), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, 1024f, 464f, p); p.shader = null
        }

        private fun evening(c: Canvas) {
            fill(0xFF000000.toInt())
            p.shader = LinearGradient(0f, 0f, 0f, 464f, intArrayOf(0xFF1B2350.toInt(), 0xFF8B3F5E.toInt(), 0xFFF08A3C.toInt(), 0xFFFFD27A.toInt()), floatArrayOf(0f, 0.45f, 0.72f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, 1024f, 464f, p); p.shader = null
            fill(0xFF3B2140.toInt()); c.drawPath(Path().apply { moveTo(0f, 330f); cubicTo(140f, 270f, 260f, 300f, 380f, 326f); cubicTo(500f, 352f, 620f, 372f, 760f, 322f); cubicTo(900f, 272f, 950f, 290f, 1024f, 312f); lineTo(1024f, 464f); lineTo(0f, 464f); close() }, p)
            fill(0xFF1D1226.toInt()); c.drawPath(Path().apply { moveTo(0f, 392f); cubicTo(180f, 340f, 330f, 380f, 520f, 388f); cubicTo(710f, 396f, 850f, 350f, 1024f, 384f); lineTo(1024f, 464f); lineTo(0f, 464f); close() }, p)
            fill(0xFF6D5A63.toInt()); c.drawPath(Path().apply { moveTo(470f, 464f); cubicTo(500f, 420f, 560f, 404f, 540f, 388f); lineTo(556f, 387f); cubicTo(592f, 404f, 580f, 430f, 600f, 464f); close() }, p)
        }

        override fun draw(c: Canvas, i: Int) {
            val under = background()
            p.color = 0xFF000000.toInt(); c.drawBitmap(under, null, RectF(0f, 0f, 1024f, 464f), p)
            val t = turn
            if (t != null) {
                sign(c, t, 512f, 166f, 1.16f, tileColor)
                put(c, t.far, 512f, 352f, 118f, WHITE, TftPanel.big, CENTER, 400f)
                if (t.road.isNotEmpty()) put(c, TftPanel.short(t.road), 512f, 428f, 26f, WHITE, TftPanel.text, CENTER, 430f)
            } else {
                gauge(c, 512f, 236f, 186f, 22f, speed, if (light) tileColor else 0xFF0B0B0B.toInt())
                put(c, speed?.toString() ?: "–", 508f, 228f, 210f, WHITE, TftPanel.big, CENTER, 290f)
                label(c, speedLabel(), 512f, 338f, CENTER, 24f, if (gps) LIME else AMBER)
                if (gps) label(c, "DAL GPS", 512f, 366f, CENTER, 16f, WHITE)
            }
            b.forEachIndexed { k, o ->
                val x = if (k % 2 == 0) 18f else 744f; val y = if (k < 2) 60f else 252f
                tile(c, x, y, 262f, 150f, 0.80f)
                put(c, o.title, x + 24, y + 30, 18f, o.titleColor, TftPanel.text, room = 216f)
                value(c, o, x + 131, y + 92, 92f, 230f)
            }
        }
    }

    // ---------- «Orizzonte» ----------

    private class Horizon(app: Context) : Base(app) {
        override val areas = listOf(area(0, 276, 1024, 188))
        override val insets = intArrayOf(0, 0, 0, 128)
        private var b = emptyList<Box>(); private var speed: Int? = null; private var gps = false; private var lean = 0
        private var sun = Light(0, 0f, true, 0f); private var sunAt = 0L
        override fun read(now: Date): List<Any?> {
            b = boxes(Face.HORIZON, now); speed = RideMeter.speedKmh; gps = RideMeter.gps; lean = (RideMeter.leanDeg ?: 0).coerceIn(-30, 30)
            if (abs(now.time - sunAt) > 30_000L) { sunAt = now.time; val (la, lo) = place(app); sun = light(la, lo, now.time) }
            return listOf(listOf(b, speed, gps, turn, lean, sunAt))
        }

        override fun draw(c: Canvas, i: Int) {
            val r = 2600f; val cx = 512f; val cy = 322f + r; val col = sun.color
            val deep = if (light) mix(GROUND, 0xFFFFFFFF.toInt(), 0.35f) else mix(GROUND, 0xFF000000.toInt(), 0.35f)
            // Haze: below 336 there may be no map, and at the sides the rim is lower than that.
            val haze = mix(deep, col, 0.30f)
            fill(haze); p.shader = LinearGradient(0f, 290f, 0f, 336f, clear(haze, 0f), haze, Shader.TileMode.CLAMP); c.drawRect(0f, 290f, 1024f, 464f, p); p.shader = null
            c.save(); c.rotate(-lean * 0.12f, cx, 322f)
            // the glow of the rim, then the world
            val k = r / (r + 46)
            fill(col); p.shader = RadialGradient(cx, cy, r + 46, intArrayOf(col, clear(col, 0.80f), clear(col, 0.25f), clear(col, 0f)), floatArrayOf(k, k + (1 - k) * 0.12f, k + (1 - k) * 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(-60f, 230f, 1084f, 480f, p); p.shader = null
            fill(deep); c.drawCircle(cx, cy, r, p)
            fill(col); p.shader = RadialGradient(cx, cy, r, intArrayOf(clear(col, 0f), clear(col, 0.10f), clear(col, 0.34f)), floatArrayOf(1 - 160 / r, 1 - 40 / r, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r, p); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = col; c.drawCircle(cx, cy, r, p)
            // the sun, or the moon, on its way along the rim
            val x = sun.along * 474f; val y = cy - sqrt(r * r - x * x); val warm = if (sun.day) 0xFFFFF6DC.toInt() else 0xFFE6EAFF.toInt()
            fill(col); p.shader = RadialGradient(cx + x, y, 34f, clear(warm, 0.95f), clear(col, 0f), Shader.TileMode.CLAMP); c.drawCircle(cx + x, y, 34f, p); p.shader = null
            fill(warm); c.drawCircle(cx + x, y, if (sun.day) 16f else 13f, p)
            if (!sun.day) { fill(mix(warm, col, 0.45f)); c.drawCircle(cx + x + 4, y - 3, 3.6f, p); c.drawCircle(cx + x - 4, y + 4, 2.6f, p) }
            c.restore()

            put(c, speed?.toString() ?: "–", 506f, 385f, 122f, WHITE, TftPanel.big, CENTER, 190f)
            label(c, speedLabel(), 512f, 446f, CENTER, 17f, if (!gps) AMBER else if (light) LIME else col)
            val t = turn; val at = floatArrayOf(96f, 262f, 762f, 928f)
            b.forEachIndexed { n, o ->
                if (t != null && n < 2) return@forEachIndexed
                put(c, o.title, at[n], 406f, 15.5f, o.titleColor, TftPanel.text, CENTER, 152f)
                value(c, if (o.icon != null) o.copy(icon = null) else o, at[n], 437f, 46f, 150f)
            }
            if (t != null) {
                sign(c, t, 74f, 424f, 0.30f, deep)
                put(c, t.far, 124f, 418f, 58f, WHITE, TftPanel.big, room = 190f)
                if (t.road.isNotEmpty()) put(c, TftPanel.short(t.road), 126f, 451f, 15f, MUTED, TftPanel.text, room = 250f)
            }
        }
    }

    // ---------- «Nastro» ----------

    private const val TOP = 322f
    private const val PAST = 404f
    private const val NEXT = 620f

    private class Ribbon(app: Context) : Base(app) {
        override val areas = listOf(area(0, 306, 628, 158), area(628, 322, 396, 142, true))
        override val insets = intArrayOf(0, 0, 0, 142)
        private var speed: Int? = null; private var gps = false; private var km = ""; private var high: Int? = null
        private var road = emptyList<RideTrace.Height>()
        private var hours = emptyList<TftSky.Hour>(); private var wet = false; private var now = 0L; private var sets: Pair<Long, Boolean>? = null; private var colours = IntArray(0)
        override fun read(now: Date): List<Any?> {
            speed = RideMeter.speedKmh; gps = RideMeter.gps; km = TftPanel.kmText(RideMeter.km); high = RideMeter.altitudeM?.let { (Math.round(it / 5) * 5).toInt() }
            road = RideTrace.heights()
            val s = TftSky.now(app); val t = now.time / 60_000L
            hours = s?.hours?.filter { it.at > now.time }?.take(4).orEmpty(); wet = s?.icon == TftSky.Icon.RAIN || s?.icon == TftSky.Icon.STORM
            sets = TftPanel.sun(app, now.time)
            if (t != this.now) { this.now = t; val (la, lo) = place(app); colours = IntArray(9) { sky(TftMap.sunAltitude(la, lo, at(NEXT + it * 50.5f, now.time))) } }
            return listOf(listOf(speed, gps, km, high, road.size, road.lastOrNull()?.m, turn), listOf(t, hours, wet, sets, hours.isEmpty()))
        }

        // an hour is 92 wide; now is at the edge of the ribbon
        private fun at(x: Float, now: Long) = now + ((x - NEXT - 8) / 92f * 3_600_000f).toLong()
        private fun x(t: Long, now: Long) = NEXT + 8 + (t - now) / 3_600_000f * 92f

        override fun draw(c: Canvas, i: Int) { if (i == 1) next(c) else { past(c); present(c) } }

        private fun past(c: Canvas) {
            fill(GROUND); c.drawRect(0f, TOP, PAST + 30, 464f, p)
            val t = turn
            if (t != null) {
                sign(c, t, 70f, 393f, 0.48f)
                put(c, t.far, 138f, 376f, 70f, WHITE, TftPanel.big, room = 220f)
                if (t.road.isNotEmpty()) put(c, TftPanel.short(t.road), 140f, 430f, 18f, MUTED, TftPanel.text, room = 226f)
                return
            }
            if (road.size > 2) {
                val end = road.last().m; val span = (end - road.first().m).coerceIn(1_000f, 8_000f)
                val seen = road.filter { end - it.m <= span }
                var low = seen.minOf { it.alt }; var top = seen.maxOf { it.alt }
                if (top - low < 60) { val m = (top + low) / 2; low = m - 30; top = m + 30 }
                fun px(h: RideTrace.Height) = PAST + 4 - (end - h.m) / span * (PAST + 4)
                fun py(h: RideTrace.Height) = 452f - (h.alt - low) / (top - low) * 66f
                val line = Path(); seen.forEachIndexed { n, h -> if (n == 0) line.moveTo(px(h), py(h)) else line.lineTo(px(h), py(h)) }
                val under = Path(line).apply { lineTo(px(seen.last()), 464f); lineTo(px(seen.first()), 464f); close() }
                fill(LIME); p.shader = LinearGradient(0f, TOP + 40, 0f, 464f, clear(LIME, 0.50f), clear(LIME, 0.05f), Shader.TileMode.CLAMP); c.drawPath(under, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.strokeJoin = Paint.Join.ROUND; p.color = LIME; c.drawPath(line, p); p.strokeJoin = Paint.Join.MITER
                fill(GROUND); p.shader = LinearGradient(0f, 0f, 90f, 0f, GROUND, clear(GROUND, 0f), Shader.TileMode.CLAMP); c.drawRect(0f, TOP + 48, 90f, 464f, p); p.shader = null
            } else { p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = trackColor; c.drawLine(0f, 440f, PAST, 440f, p) }
            value2(c, km, "km", 22f, 348f, 42f, if (gps) WHITE else AMBER)
            if (high != null) { p.typeface = TftPanel.big; p.textSize = 34f; val w = p.measureText("$high"); p.textSize = 22f; value2(c, "$high", "m", 352f - w - p.measureText("m") - 5, 348f, 34f, WHITE) }
            else if (!gps) label(c, "CERCO IL GPS", 352f, 348f, RIGHT, 15f, AMBER)
        }

        private fun value2(c: Canvas, v: String, u: String, x: Float, y: Float, size: Float, color: Int) { put(c, v, x, y, size, color, TftPanel.big); val w = p.measureText(v); put(c, u, x + w + 5, y + size * 0.13f, size * 0.60f, MUTED, TftPanel.big) }

        private fun present(c: Canvas) {
            val l = PAST - 30; val r = NEXT + 6; val t = 309f; val k = 24f
            val shape = Path().apply { moveTo(l, 466f); lineTo(l, t + k); quadTo(l, t, l + k, t); lineTo(r - k, t); quadTo(r, t, r, t + k); lineTo(r, 466f) }
            fill(GROUND); c.drawPath(Path(shape).apply { close() }, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = LIME; c.drawPath(shape, p)
            put(c, speed?.toString() ?: "–", 496f, 378f, 132f, WHITE, TftPanel.big, CENTER, 220f)
            label(c, speedLabel(), 500f, 447f, CENTER, 18f, if (gps) LIME else AMBER)
        }

        private fun next(c: Canvas) {
            val w = 0xFFFFFFFF.toInt(); val t0 = now * 60_000L
            fill(colours.firstOrNull() ?: GROUND)
            if (colours.size > 1) p.shader = LinearGradient(NEXT, 0f, 1024f, 0f, colours, null, Shader.TileMode.CLAMP)
            c.drawRect(NEXT, TOP, 1024f, 464f, p); p.shader = null
            fill(0x47000000); c.drawRect(NEXT, TOP, 1024f, 464f, p)
            val blue = 0xFF60B2FF.toInt(); val amber = 0xFFFFC24B.toInt()
            for (h in hours) {
                val x = x(h.at, t0); if (x < NEXT + 30 || x > 1004f) continue
                val b = h.rain * 0.50f
                if (b >= 2) { fill(blue); c.drawRoundRect(x - 22, 436 - b, x + 22, 436f, 5f, 5f, p) }
                label(c, hm.format(Date(h.at)).substring(0, 2), x, 450f, CENTER, 18f, w)
                if (h.rain >= 30) put(c, "${h.rain}%", x, 436 - b - 14, 26f, w, TftPanel.big, CENTER)
            }
            sets?.let { (at, down) ->
                val x = x(at, t0)
                // where a bar of rain stands there is no room for it
                if (x in NEXT + 34..990f && hours.none { it.rain >= 30 && abs(it.at - at) < 2_400_000L }) {
                    val y = 382f
                    fill(amber); c.drawCircle(x, y, 12f, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.strokeCap = Paint.Cap.ROUND; p.color = amber
                    c.drawLine(x, y - 24, x, y - 18, p); c.drawLine(x - 17, y - 16, x - 13, y - 12, p); c.drawLine(x + 17, y - 16, x + 13, y - 12, p)
                    p.color = w; c.drawLine(x - 24, y + 9, x + 24, y + 9, p); p.strokeCap = Paint.Cap.BUTT
                    put(c, hm.format(Date(at)), x, y + 26, 21f, w, TftPanel.big, CENTER)
                }
            }
            val rain = hours.firstOrNull { it.rain >= 50 }
            val say = when {
                hours.isEmpty() -> "CERCO IL METEO"
                wet && rain != null -> "PIOVE"
                rain == null -> "ASCIUTTO NELLE PROSSIME ORE"
                rain.at - t0 < 3_600_000L -> "PIOGGIA IN ARRIVO"
                else -> "ASCIUTTO FINO ALLE ${hm.format(Date(rain.at)).substring(0, 2)}"
            }
            put(c, say, NEXT + 30, 343f, 17f, if (hours.isEmpty() || (rain != null && (wet || rain.at - t0 < 3_600_000L))) amber else w, TftPanel.text, room = 366f)
        }
    }

    // ---------- «Bordo vivo» ----------

    private const val RIM = 15f

    private class Edge(app: Context) : Base(app) {
        override val areas = listOf(area(0, 0, 824, 40), area(824, 0, 200, 464), area(0, 424, 824, 40), area(0, 40, 184, 384))
        override val insets = intArrayOf(15, 15, 15, 15)
        private var speed: Int? = null; private var gps = false; private var time = ""; private var km = ""
        private var sun = Light(0, 0f, true, 0f); private var sunAt = 0L
        /** The next turn: how near (0–1), on which side, and how open its side is. */
        private var near = 0f; private var left = false; private var open = 0f; private var shown: Turn? = null
        override fun read(now: Date): List<Any?> {
            speed = RideMeter.speedKmh; gps = RideMeter.gps; time = hm.format(now); km = TftPanel.kmText(RideMeter.km)
            if (abs(now.time - sunAt) > 30_000L) { sunAt = now.time; val (la, lo) = place(app); sun = light(la, lo, now.time) }
            val m = if (NavFeed.arrowOn) NavFeed.current() else null
            near = if (m == null) 0f else ((700 - m.meters) / 700f).coerceIn(0f, 1f)
            val t = turn?.takeIf { m != null && m.meters <= maxOf(120, ((speed ?: 0) * 2.8f).toInt()) }       // some ten seconds before
            if (t != null) shown = t
            val side = (if (t != null) t.kind else m?.kind).let { it == TurnHaptics.Kind.LEFT || it == TurnHaptics.Kind.SLIGHT_LEFT || it == TurnHaptics.Kind.UTURN }
            if (m != null) { if (side != left) open = 0f; left = side }
            open = (open + if (t != null) 0.34f else -0.34f).coerceIn(0f, 1f); if (open == 0f) shown = null
            val side1 = listOf(Math.round(near * 60), open, if (open > 0) shown else null)
            return listOf(Math.round(sun.left * 200) to sun.color, listOf(time, km, gps, speed, if (left) null else side1), speed, if (left) side1 else null)
        }

        override fun draw(c: Canvas, i: Int) {
            // the frame, with the corners of the map rounded
            val inner = Path().apply { fillType = Path.FillType.EVEN_ODD; addRect(0f, 0f, 1024f, 464f, Path.Direction.CW); addRoundRect(RectF(RIM, RIM, 1024 - RIM, 464 - RIM), 22f, 22f, Path.Direction.CW) }
            fill(GROUND); c.drawPath(inner, p)
            when (i) {
                0 -> {
                    // above: how much of the day, or of the night, is still to come
                    val from = 190f; val to = 730f; val x = from + (to - from) * sun.left; val col = if (sun.day) (if (sun.left > 0.25f) AMBER else sun.color) else 0xFF8493FF.toInt()
                    fill(trackColor); c.drawRoundRect(from, 4f, to, 12f, 4f, 4f, p)
                    fill(col); c.drawRoundRect(from, 3f, maxOf(x, from + 10), 13f, 5f, 5f, p)
                    fill(mix(col, 0xFFFFFFFF.toInt(), 0.75f)); c.drawCircle(maxOf(x, from + 10), 8f, 7.5f, p)
                }
                2 -> {
                    // below: the speed, from the middle outwards
                    val cx = 430f; val w = 340f * ((speed ?: 0) / 130f).coerceIn(0f, 1f)
                    fill(trackColor); c.drawRoundRect(cx - 340, 452f, cx + 340, 460f, 4f, 4f, p)
                    if (w > 6) { fill(LIME); c.drawRoundRect(cx - w, 450f, cx + w, 462f, 6f, 6f, p) }
                }
                1 -> {
                    fill(GROUND)
                    c.drawPath(Path().apply { moveTo(1024f, 0f); lineTo(1024f, 112f); lineTo(880f, 112f); quadTo(850f, 112f, 850f, 82f); lineTo(850f, 15f); quadTo(850f, 15f, 834f, 15f); lineTo(824f, 0f); close() }, p)
                    c.drawPath(Path().apply { moveTo(1024f, 464f); lineTo(1024f, 334f); lineTo(876f, 334f); quadTo(846f, 334f, 846f, 364f); lineTo(846f, 449f); lineTo(824f, 464f); close() }, p)
                    put(c, time, 938f, 42f, 60f, WHITE, TftPanel.big, CENTER, 150f)
                    put(c, km + " km", 938f, 88f, 32f, if (gps) LIME else AMBER, TftPanel.big, CENTER, 150f)
                    put(c, speed?.toString() ?: "–", 934f, 384f, 104f, WHITE, TftPanel.big, CENTER, 150f)
                    label(c, if (gps) "KM/H" else "GPS…", 936f, 440f, CENTER, 16f, if (gps) LIME else AMBER)
                    if (!left) side(c, false)
                }
                else -> if (left) side(c, true)
            }
        }

        /** Right or left: the turn gets nearer along the edge, then its side opens. */
        private fun side(c: Canvas, left: Boolean) {
            c.save(); if (left) c.scale(-1f, 1f, 512f, 0f)           // drawn for the right
            val y = 223f
            if (near > 0 && open < 1) {
                fill(trackColor); c.drawRoundRect(1012f, 126f, 1020f, 320f, 4f, 4f, p)
                fill(LIME); c.drawRoundRect(1010f, 320 - 194 * near, 1022f, 320f, 6f, 6f, p)
            }
            val e = open * open * (3 - 2 * open); val w = 166f * e
            if (w > 2) {
                fill(LIME)
                c.drawPath(Path().apply { moveTo(1024f, y - 104); cubicTo(1024f, y - 60, 1024 - w, y - 92, 1024 - w, y - 30); lineTo(1024 - w, y + 30); cubicTo(1024 - w, y + 92, 1024f, y + 60, 1024f, y + 104); close() }, p)
            }
            c.restore()
            val t = shown
            if (t != null && open >= 0.99f) {
                val x = if (left) 80f else 944f; val dark = if (light) 0xFFFFFFFF.toInt() else GROUND
                TftPanel.stamp(dark) { sign(c, t, x, y - 22, 0.36f, LIME) }
                put(c, t.far, x, y + 44, 40f, dark, TftPanel.big, CENTER, 132f)
            }
        }
    }
}
