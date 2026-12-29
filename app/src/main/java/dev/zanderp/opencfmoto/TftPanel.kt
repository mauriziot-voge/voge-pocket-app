// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import it.vogepocket.app.Odometer
import org.json.JSONArray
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
        /** The next hours of road: degrees, rain, sunset. */
        SKY("cielo", true),
        /** Four boxes, each with the reading the rider wants. */
        CUSTOM("su-misura", true),
    }

    /** What a box of «Su misura» can hold. */
    enum class Cell(val id: String, val title: String) {
        CLOCK("ora", "ORA"), KM("km", "KM PARZIALI"), RIDING("sella", "IN SELLA"), AVERAGE("media", "MEDIA KM/H"), SPEED("velocita", "KM/H DAL GPS"),
        BATTERY("batteria", "TELEFONO"), OUTSIDE("fuori", "FUORI"), RAIN("pioggia", "PIOGGIA 3 ORE"), SUN("tramonto", "TRAMONTO TRA"),
        ALTITUDE("altitudine", "ALTITUDINE M"), HEADING("direzione", "DIREZIONE"),
    }
    private val FIRST_CELLS = listOf(Cell.CLOCK, Cell.KM, Cell.ALTITUDE, Cell.SUN)

    private const val PREFS = "tft_panel"
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "tft-panel").apply { isDaemon = true } }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun face(ctx: Context): Face = prefs(ctx).getString("face", null).let { id -> Face.entries.firstOrNull { it.id == id } } ?: Face.OFF

    /** The rider's choice: at once, also with the TFT connected. */
    fun choose(ctx: Context, id: String) {
        val f = Face.entries.firstOrNull { it.id == id } ?: return
        val before = face(ctx); if (f == before) return
        prefs(ctx).edit().putString("face", f.id).apply()
        LogBus.log("[PANEL] screen: ${f.id}")
        apply(ctx, openMap = before == Face.OFF)                    // the column was there already: Android Auto stays as it is
    }

    fun cells(ctx: Context): List<Cell> {
        val saved = prefs(ctx).getString("cells", null)?.split(',').orEmpty()
        return FIRST_CELLS.mapIndexed { i, d -> Cell.entries.firstOrNull { it.id == saved.getOrNull(i) } ?: d }
    }

    /** The rider's choice for box [i], from 0 to 3; the panel notices by itself. */
    fun setCell(ctx: Context, i: Int, id: String) {
        val c = Cell.entries.firstOrNull { it.id == id } ?: return
        val now = cells(ctx).toMutableList(); if (i !in now.indices) return
        now[i] = c
        prefs(ctx).edit().putString("cells", now.joinToString(",") { it.id }).apply()
        LogBus.log("[PANEL] boxes: ${now.joinToString(" ") { it.id }}")
    }

    /** Something that isn't the screen itself has changed: count, or stop counting. */
    fun refresh(ctx: Context) = apply(ctx, openMap = false)

    fun json(ctx: Context): JSONObject = face(ctx).let { f ->
        JSONObject().put("face", f.id).put("km", kmText(RideMeter.savedKm(ctx)))
            .put("always", BackgroundLocationAsk.granted(ctx)).put("gps", RideMeter.gps)
            .put("cells", JSONArray(cells(ctx).map { it.id })).put("turns", NavFeed.arrowOn)
    }

    /** Every change of [ConnectionState]. */
    fun onPhase(ctx: Context, p: Phase) {
        when (p) {
            Phase.STREAMING -> apply(ctx, openMap = false)          // [TftMap.onPhase] opens the map in a moment
            in OFF_PHASES -> {
                val app = ctx.applicationContext
                worker.execute { RideMeter.stop() }
                main.removeCallbacks(over); overIn = app; main.postDelayed(over, OVER_MS)
            }
            else -> {}                                              // a link that drops for a moment: go on counting
        }
    }

    // The ride is over when the TFT stays off, not while Android Auto starts again.
    private const val OVER_MS = 60_000L
    private val OFF_PHASES = setOf(Phase.STOPPED, Phase.ERROR, Phase.IDLE, Phase.WAITING_FOR_BIKE)
    private var overIn: Context? = null
    private val over = Runnable {
        val app = overIn ?: return@Runnable
        if (ConnectionState.phase in OFF_PHASES) worker.execute {
            try { RideCard.onRideOver(app) } catch (e: Exception) { LogBus.log("[GIRO] $e") }
            try { Odometer.rideOver(app) } catch (e: Exception) { LogBus.log("[METER] $e") }
        }
    }

    private fun apply(ctx: Context, openMap: Boolean) {
        val app = ctx.applicationContext
        worker.execute {
            try {
                val pipe = AaVideoBridge.pipeline
                val f = face(app)
                if (pipe == null || ConnectionState.phase != Phase.STREAMING) return@execute
                if (f != Face.OFF || RideCard.on(app) || Odometer.on(app)) RideMeter.start(app, lean = f == Face.LEAN) else RideMeter.stop()
                if (f == Face.OFF) pipe.setPanel(null, null, 0)
                else {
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
        val boxes: List<Box> = emptyList(), val sky: TftSky.Sky? = null, val next: List<TftSky.Hour> = emptyList(), val sun: Pair<String, Boolean>? = null,
        val turn: Turn? = null,
    )
    internal data class Box(val title: String, val value: String, val color: Int, val titleColor: Int)
    internal data class Turn(val kind: TurnHaptics.Kind, val exit: Int, val far: String, val road: String)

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
            outside = if (f == Face.TRIP) outside(app) else null,
            altitude = if (f == Face.TRIP) RideMeter.altitudeM?.let { Math.round(it / 5) * 5 }?.toString() else null,
            lean = if (f == Face.LEAN) RideMeter.leanDeg else null,
            gps = RideMeter.gps,
            boxes = if (f == Face.CUSTOM) cells(app).map { box(app, it, now) } else emptyList(),
            sky = if (f == Face.SKY) TftSky.now(app)?.copy(asked = 0) else null,
            next = if (f == Face.SKY) TftSky.now(app)?.let { TftSky.next(it) }.orEmpty() else emptyList(),
            sun = if (f == Face.SKY) sun(app, now.time)?.let { (at, sets) -> hm.format(Date(at)) to sets } else null,
            turn = turn(),
        )
    }

    private fun outside(app: Context): String? = (TftSky.now(app)?.temp ?: DashPhone.outsideC(app)?.let { Math.round(it).toInt() })?.let { "$it°" }

    private fun sun(app: Context, now: Long): Pair<Long, Boolean>? = (RideMeter.here ?: RideExtras.lastLocation(app, 12 * 3_600_000L))?.let { Sun.next(it.latitude, it.longitude, now) }

    private fun box(app: Context, c: Cell, now: Date): Box {
        var title = c.title; var color = WHITE; var titleColor = MUTED
        val v: String? = when (c) {
            Cell.CLOCK -> hm.format(now)
            Cell.KM -> { color = LIME; if (!RideMeter.gps) { title = "CERCO IL GPS"; titleColor = AMBER }; kmText(RideMeter.km) }
            Cell.RIDING -> RideMeter.movingMs.let { "${it / 3_600_000L}:${String.format(Locale.ROOT, "%02d", it / 60_000L % 60)}" }
            Cell.AVERAGE -> RideMeter.averageKmh?.let { Math.round(it).toString() }
            Cell.SPEED -> RideMeter.speedKmh?.toString()
            Cell.BATTERY -> DashPhone.battery(app)?.let { if (it <= 20) color = AMBER; "$it%" }
            Cell.OUTSIDE -> outside(app)
            Cell.RAIN -> TftSky.now(app)?.let { TftSky.rainSoon(it) }?.let { if (it >= 50) color = BLUE; "$it%" }
            Cell.SUN -> sun(app, now.time)?.let { (at, sets) ->
                val m = (at - now.time) / 60_000L
                if (!sets) title = "ALBA TRA" else if (m < 60) color = AMBER
                "${m / 60}:${String.format(Locale.ROOT, "%02d", m % 60)}"
            }
            Cell.ALTITUDE -> RideMeter.altitudeM?.let { (Math.round(it / 5) * 5).toString() }
            Cell.HEADING -> RideMeter.bearing?.let { windRose(it) }
        }
        return Box(title, v ?: "–", color, titleColor)
    }

    // «Svolta grande»: which turn is on the panel now, so that it goes away with it and not when the distance trembles.
    private var turnKey: String? = null

    private fun turn(): Turn? {
        val m = (if (NavFeed.arrowOn) NavFeed.current() else null) ?: run { turnKey = null; return null }
        val key = "${m.kind}|${m.exit}|${m.road}"
        // About fifteen seconds before, at any speed: a village street and a fast road need different distances.
        val reach = ((RideMeter.speedKmh ?: 0) * 4.2f).toInt().coerceIn(250, 600)
        if (m.meters > if (key == turnKey) reach + 200 else reach) { turnKey = null; return null }
        turnKey = key
        val far = when { m.meters < 20 -> "ORA"; m.meters < 1000 -> "${Math.round(m.meters / 10f) * 10} m"; else -> String.format(Locale.ITALY, "%.1f km", m.meters / 1000f) }
        return Turn(m.kind, m.exit, far, m.road.trim())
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
    private const val BLUE = 0xFF60B2FF.toInt()
    private const val CLOUD = 0xFFD6E0DA.toInt()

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
        if (s.turn != null) turn(c, s.turn) else when (f) {
            Face.ESSENTIAL -> essential(c, s); Face.TRIP -> trip(c, s); Face.LEAN -> lean(app, c, s); Face.SKY -> sky(c, s); Face.CUSTOM -> custom(c, s); Face.OFF -> {}
        }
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

    private fun custom(c: Canvas, s: Shown) {
        rule(c, 232f); c.drawRect(204f, 30f, 206f, 434f, p)
        s.boxes.forEachIndexed { i, b ->
            val x = 32f + (i % 2) * 190f; val y = 44f + (i / 2) * 230f
            put(c, b.title, x, y, 18f, b.titleColor, text, room = 158f); put(c, b.value, x, y + 88f, 96f, b.color, big, room = 158f)
        }
    }

    private fun sky(c: Canvas, s: Shown) {
        label(c, "ADESSO", 32f, 34f); if (s.sun != null) label(c, if (s.sun.second) "TRAMONTO" else "ALBA", 378f, 34f, Paint.Align.RIGHT)
        put(c, s.sky?.let { "${it.temp}°" } ?: "–", 32f, 96f, 88f, WHITE, big, room = 128f)
        if (s.sky != null) icon(c, s.sky.icon, 188f, 98f)
        if (s.sun != null) put(c, s.sun.first, 378f, 96f, 70f, AMBER, big, Paint.Align.RIGHT, 134f)
        rule(c, 154f)
        if (s.next.isEmpty()) { label(c, "CERCO IL METEO", 205f, 268f, Paint.Align.CENTER, color = AMBER) }
        else s.next.forEachIndexed { i, h ->
            val y = 192f + 76f * i
            put(c, hm.format(Date(h.at)), 32f, y, 44f, WHITE, big); icon(c, h.icon, 176f, y - 3f)
            put(c, "${h.temp}°", 278f, y, 44f, WHITE, big, Paint.Align.RIGHT); put(c, "${h.rain}%", 378f, y, 44f, if (h.rain >= 50) BLUE else WHITE, big, Paint.Align.RIGHT)
            if (i < s.next.size - 1) rule(c, y + 38f)
        }
        rule(c, 396f)
        put(c, s.time, 32f, 430f, 46f, WHITE, big); put(c, s.km + " km", 378f, 430f, 46f, if (s.gps) LIME else AMBER, big, Paint.Align.RIGHT, 190f)
    }

    /** About 60 wide, around [x], [y]. */
    private fun icon(c: Canvas, k: TftSky.Icon, x: Float, y: Float) {
        fun rays(sx: Float, sy: Float) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.strokeCap = Paint.Cap.ROUND; p.color = AMBER
            for (i in 0 until 8) { val a = i * Math.PI / 4; val u = Math.cos(a).toFloat(); val v = Math.sin(a).toFloat(); c.drawLine(sx + u * 20, sy + v * 20, sx + u * 26, sy + v * 26, p) }
            p.strokeCap = Paint.Cap.BUTT; fill(AMBER); c.drawCircle(sx, sy, 14f, p)
        }
        fun cloud() { fill(CLOUD); c.drawCircle(x - 12, y + 6, 11f, p); c.drawCircle(x + 2, y - 2, 15f, p); c.drawCircle(x + 16, y + 7, 10f, p); c.drawRect(x - 12, y + 3, x + 16, y + 17, p) }
        fun strokes(color: Int, slant: Float, len: Float) { p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.strokeCap = Paint.Cap.ROUND; p.color = color; for (d in floatArrayOf(-10f, 2f, 14f)) c.drawLine(x + d, y + 24, x + d - slant, y + 24 + len, p); p.strokeCap = Paint.Cap.BUTT }
        when (k) {
            TftSky.Icon.SUN -> rays(x, y)
            TftSky.Icon.MOON -> { fill(CLOUD); c.drawCircle(x, y, 18f, p); fill(GROUND); c.drawCircle(x + 9, y - 6, 15f, p) }
            TftSky.Icon.HALF -> { rays(x - 10, y - 10); cloud() }
            TftSky.Icon.CLOUD -> cloud()
            TftSky.Icon.FOG -> { p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.strokeCap = Paint.Cap.ROUND; p.color = CLOUD; for (i in 0..2) c.drawLine(x - 20 + 5 * (i % 2), y - 10 + 11 * i, x + 16 + 5 * (i % 2), y - 10 + 11 * i, p); p.strokeCap = Paint.Cap.BUTT }
            TftSky.Icon.RAIN -> { cloud(); strokes(BLUE, 5f, 9f) }
            TftSky.Icon.SNOW -> { cloud(); strokes(WHITE, 0f, 1f) }
            TftSky.Icon.STORM -> { cloud(); strokes(AMBER, 9f, 9f) }
        }
    }

    /** «Svolta grande». */
    private fun turn(c: Canvas, t: Turn) {
        val k = t.kind
        label(c, when (k) {
            TurnHaptics.Kind.DESTINATION -> "ARRIVO"
            TurnHaptics.Kind.UTURN -> "INVERSIONE"
            TurnHaptics.Kind.ROUNDABOUT -> if (t.exit > 0) "ROTONDA, USCITA ${t.exit}" else "ROTONDA"
            TurnHaptics.Kind.SLIGHT_LEFT -> "TIENI LA SINISTRA"
            TurnHaptics.Kind.SLIGHT_RIGHT -> "TIENI LA DESTRA"
            else -> "PROSSIMA SVOLTA"
        }, 205f, 34f, Paint.Align.CENTER)
        val right = k == TurnHaptics.Kind.RIGHT || k == TurnHaptics.Kind.SLIGHT_RIGHT
        c.save(); if (right) c.scale(-1f, 1f, 205f, 0f)             // drawn for the left
        p.style = Paint.Style.STROKE; p.strokeWidth = 34f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = LIME
        fun head(x: Float, y: Float, deg: Float) { c.save(); c.rotate(deg, x, y); fill(LIME); c.drawPath(Path().apply { moveTo(x - 76, y); lineTo(x, y - 66); lineTo(x, y + 66); close() }, p); c.restore() }
        when (k) {
            TurnHaptics.Kind.ROUNDABOUT -> { p.strokeWidth = 26f; c.drawCircle(205f, 160f, 84f, p); c.drawLine(205f, 244f, 205f, 268f, p); if (t.exit > 0) put(c, "${t.exit}", 203f, 160f, 118f, WHITE, big, Paint.Align.CENTER) }
            TurnHaptics.Kind.DESTINATION -> { fill(LIME); c.drawPath(Path().apply { addCircle(205f, 142f, 70f, Path.Direction.CW); moveTo(143f, 172f); lineTo(267f, 172f); lineTo(205f, 272f); close() }, p); fill(GROUND); c.drawCircle(205f, 142f, 27f, p) }
            TurnHaptics.Kind.UTURN -> { c.drawPath(Path().apply { moveTo(276f, 262f); lineTo(276f, 150f); arcTo(RectF(152f, 88f, 276f, 212f), 0f, -180f); lineTo(152f, 176f) }, p); head(152f, 176f, -90f) }
            TurnHaptics.Kind.SLIGHT_LEFT, TurnHaptics.Kind.SLIGHT_RIGHT -> { c.drawPath(Path().apply { moveTo(258f, 262f); lineTo(258f, 206f); lineTo(196f, 144f) }, p); head(188f, 136f, 45f) }
            else -> { c.drawPath(Path().apply { moveTo(256f, 262f); lineTo(256f, 150f); lineTo(158f, 150f) }, p); head(158f, 150f, 0f) }
        }
        p.strokeCap = Paint.Cap.BUTT; p.strokeJoin = Paint.Join.MITER
        c.restore()
        put(c, t.far, 205f, 338f, 120f, WHITE, big, Paint.Align.CENTER, 350f)
        if (t.road.isNotEmpty()) put(c, if (t.road.length > 34) t.road.take(33).trim() + "…" else t.road, 205f, 418f, 30f, MUTED, text, Paint.Align.CENTER, 346f)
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
