// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import it.vogepocket.app.Odometer
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.sqrt

/** The sums behind [RideMeter], without Android: easy to check. */
internal class RideMath {
    var metres = 0.0
    var movingMs = 0L

    /**
     * One position after another: [dist] metres and [dtMs] since the one before, [speedMs] as the GPS measures it.
     * A jump isn't a ride, and with the scooter still the position wanders by itself: neither is counted. A gap (a tunnel)
     * counts as the straight line, if the scooter must have gone on moving.
     */
    fun fix(dist: Float, dtMs: Long, speedMs: Float?) {
        if (dtMs <= 0) return
        val v = dist / (dtMs / 1000f)
        if (v > MAX_MS) return
        if (dtMs <= 5_000L) { if ((speedMs ?: v) < MOVING_MS) return } else if (dtMs > GAP_MS || v < MOVING_MS) return
        metres += dist; movingMs += dtMs
    }

    /** Average while moving, km/h; not in the first metres, when it would mean nothing. */
    fun average(): Double? = if (metres < 300 || movingMs < 30_000L) null else metres / (movingMs / 1000.0) * 3.6

    companion object {
        const val MOVING_MS = 0.8f
        const val MAX_MS = 75f
        const val GAP_MS = 10 * 60_000L

        /** Degrees, right positive: how much a two-wheeler leans to turn at [yawRad] radians a second (left positive) at [speedMs]. */
        fun lean(speedMs: Float, yawRad: Float): Float = -Math.toDegrees(atan(speedMs * yawRad / 9.81).toDouble()).toFloat().coerceIn(-50f, 50f)
    }
}

/**
 * Kilometres, riding time and lean for «Il tuo quadro». It counts and doesn't record: no track is kept, only two sums, and
 * nothing leaves the phone. On only while the TFT is connected, and only if a screen, the card, the scooter's own count or the goodbye needs it. The route is kept by [RideCard], and only if
 * the rider has switched the card on.
 *
 * The lean is an estimate, and works with the phone in a pocket: how fast the phone turns around the vertical, whatever its
 * position, and the speed from the GPS.
 */
object RideMeter : LocationListener, SensorEventListener {
    private const val PREFS = "ride_meter"
    /** After a stop this long the next ride starts from zero by itself. */
    private const val NEW_RIDE_MS = 4 * 3_600_000L
    private const val MAX_ACCURACY_M = 35f
    private const val SAVE_MS = 20_000L

    private var app: Context? = null
    private val sums = RideMath()
    private var last: Location? = null
    private var lastAt = 0L
    /** Wall clock of the last movement counted. */
    private var movedAt = 0L
    private var savedAt = 0L
    /** Metres not yet given to the scooter's own count. */
    private var fresh = 0.0
    @Volatile private var speedMs = 0f
    @Volatile private var fixAt = 0L
    @Volatile private var on = false
    @Volatile private var leaning = false

    val km: Double get() = synchronized(sums) { sums.metres / 1000.0 }
    val movingMs: Long get() = synchronized(sums) { sums.movingMs }
    val averageKmh: Double? get() = synchronized(sums) { sums.average() }
    val altitudeM: Double? get() = last?.takeIf { gps }?.let { height(it) }

    /**
     * Metres above the sea. What a GPS calls altitude is above an ideal ellipsoid, and around Italy the sea is some 46 metres
     * higher than that (41 to 52): without this, Bari is a hill. From Android 14 the phone often does the sum itself, exactly.
     */
    fun height(l: Location): Double? = when {
        android.os.Build.VERSION.SDK_INT >= 34 && l.hasMslAltitude() -> l.mslAltitudeMeters
        !l.hasAltitude() -> null
        l.latitude in 35.0..48.5 && l.longitude in 5.5..19.5 -> l.altitude - 46
        else -> l.altitude
    }
    /** Where we are, as long as the GPS is answering. */
    val here: Location? get() = last?.takeIf { gps }
    /** km/h from the GPS; null when it isn't answering. */
    val speedKmh: Int? get() = if (gps) Math.round(speedMs * 3.6f) else null
    /** Direction of travel: only while moving, and the last one at a red light. */
    @Volatile var bearing: Float? = null; private set
    /** How hard the speed is changing, in g: positive when it grows. From the GPS, so half a second late; null without it. */
    val accelG: Float? get() = if (gps) accel else null
    @Volatile private var accel = 0f
    val counting: Boolean get() = on
    /** The GPS is answering. */
    val gps: Boolean get() = fixAt > 0 && SystemClock.elapsedRealtime() - fixAt < 10_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun start(ctx: Context, lean: Boolean) {
        val c = ctx.applicationContext; app = c
        if (!on) {
            val p = prefs(c)
            synchronized(sums) { sums.metres = Double.fromBits(p.getLong("m", 0L)); sums.movingMs = p.getLong("ms", 0L) }
            movedAt = p.getLong("at", 0L)
            if (movedAt > 0 && System.currentTimeMillis() - movedAt > NEW_RIDE_MS) { RideCard.keep(c); zero("a new ride") }
            last = null; fixAt = 0; speedMs = 0f; accel = 0f; bearing = null
            on = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                LocationHub.subscribe(c, this, listOf(LocationFanout.Spec(LocationManager.GPS_PROVIDER, 1000L, 0f)), this)
            LogBus.log(String.format(java.util.Locale.ROOT, "[METER] counting from %.1f km (position %s, always allowed %s)", km, on, BackgroundLocationAsk.granted(c)))
        }
        if (lean != leaning) if (lean) startLean(c) else stopLean()
    }

    @Synchronized
    fun stop() {
        stopLean()
        if (!on) return
        on = false
        LocationHub.unsubscribe(this)
        save()
        LogBus.log(String.format(java.util.Locale.ROOT, "[METER] stopped at %.1f km", km))
    }

    /** «Azzera». */
    fun zero(ctx: Context) { app = ctx.applicationContext; zero("the rider asked") }

    private fun zero(why: String) {
        synchronized(sums) { sums.metres = 0.0; sums.movingMs = 0L }
        movedAt = 0L; save(); app?.let { RideCard.clear(it); RideTrace.clear(it) }
        LogBus.log("[METER] back to zero: $why")
    }

    private fun save() {
        val c = app ?: return
        savedAt = SystemClock.elapsedRealtime()
        prefs(c).edit().putLong("m", synchronized(sums) { sums.metres }.toRawBits()).putLong("ms", movingMs).putLong("at", movedAt).apply()
        if (RideCard.on(c)) RideCard.save(c)
        if (RideTrace.on(c)) RideTrace.save(c)
        val more = synchronized(sums) { fresh.also { fresh = 0.0 } }
        if (Odometer.on(c)) Odometer.add(c, more)
    }

    /** What the page says without the TFT: the sums as they were left. */
    fun savedKm(ctx: Context): Double = if (on) km else Double.fromBits(prefs(ctx).getLong("m", 0L)) / 1000.0
    fun savedMs(ctx: Context): Long = if (on) movingMs else prefs(ctx).getLong("ms", 0L)
    /** When the scooter last moved. */
    fun savedAtMs(ctx: Context): Long = (if (on) movedAt else prefs(ctx).getLong("at", 0L)).let { if (it > 0) it else System.currentTimeMillis() }
    fun today(ctx: Context): Boolean = android.text.format.DateUtils.isToday(savedAtMs(ctx))

    // ---------- position ----------

    override fun onLocationChanged(l: Location) {
        if (!on || (l.hasAccuracy() && l.accuracy > MAX_ACCURACY_M)) return
        val now = SystemClock.elapsedRealtime()
        val before = last
        val was = speedMs
        speedMs = if (l.hasSpeed()) l.speed else 0f
        val dt = if (before == null) 0f else (l.elapsedRealtimeNanos - before.elapsedRealtimeNanos) / 1e9f
        accel = if (dt in 0.3f..2.5f) (accel * 0.35f + (speedMs - was) / dt / 9.81f * 0.65f).coerceIn(-1.5f, 1.5f) else 0f
        var counted = false
        if (before != null) synchronized(sums) {
            val m = sums.metres
            sums.fix(before.distanceTo(l), now - lastAt, if (l.hasSpeed()) l.speed else null)
            if (sums.metres > m) movedAt = System.currentTimeMillis()
            counted = sums.metres > m; fresh += sums.metres - m
        }
        if (counted) {
            if (l.hasBearing()) bearing = l.bearing
            app?.let { if (RideCard.on(it)) RideCard.add(it, l); RideTrace.add(it, l, synchronized(sums) { sums.metres }, if (leaning) smooth else 0f) }
        }
        last = l; lastAt = now; fixAt = now
        if (now - savedAt > SAVE_MS) save()
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    // ---------- lean ----------

    private var sensors: SensorManager? = null
    private var thread: HandlerThread? = null
    private val up = FloatArray(3)
    private var upSeen = false
    private var turnedAt = 0L
    @Volatile private var smooth = 0f
    @Volatile private var leanAt = 0L
    /** Degrees, right positive. Null: this phone can't tell. Two degrees are a straight road. */
    val leanDeg: Int? get() {
        if (!leaning || leanAt == 0L) return null
        val v = Math.round(smooth)
        return if (abs(v) < 3) 0 else v
    }

    @SuppressLint("MissingPermission")
    private fun startLean(c: Context) {
        val sm = c.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE); val grav = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        if (gyro == null || grav == null) { LogBus.log("[METER] this phone has no gyroscope: no lean"); return }
        val t = HandlerThread("ride-lean").also { it.start() }; val h = Handler(t.looper)
        smooth = 0f; turnedAt = 0L; upSeen = false; leanAt = 0L
        sm.registerListener(this, grav, SensorManager.SENSOR_DELAY_GAME, h)
        sm.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME, h)
        sensors = sm; thread = t; leaning = true
    }

    private fun stopLean() {
        if (!leaning) return
        leaning = false
        sensors?.unregisterListener(this); sensors = null
        thread?.quitSafely(); thread = null
    }

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        if (e.sensor.type == Sensor.TYPE_GRAVITY) {
            val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (n > 1f) { for (i in 0..2) up[i] = v[i] / n; upSeen = true }
            return
        }
        if (!upSeen) return
        val yaw = v[0] * up[0] + v[1] * up[1] + v[2] * up[2]
        val fast = if (gps) speedMs else 0f
        val want = if (fast < 3f) 0f else RideMath.lean(fast, yaw)      // below 10 km/h it is the rider who moves, not the scooter
        val dt = if (turnedAt == 0L) 0.02f else ((e.timestamp - turnedAt) / 1e9f).coerceIn(0f, 0.5f)
        turnedAt = e.timestamp
        smooth += (want - smooth) * (1 - exp(-dt / 0.40f))
        leanAt = SystemClock.elapsedRealtime()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
