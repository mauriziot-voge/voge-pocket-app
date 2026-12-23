// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket TFT, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.net.Network
import android.os.SystemClock
import android.view.Surface
import kotlin.math.sqrt

/**
 * «Tutte e due»: front and rear side by side.
 *
 * Some dashcams of this family send the two cameras on two streams, playing at the same time (front on liveRTSP/av4, rear
 * on av5 on a Wolfbox G930); others have one stream and a command that says which camera goes in it. Nobody has written down
 * what the SR450X's one can do, so the first time it is tried out, once, by looking at the pictures: every way that could
 * give two different cameras is opened next to the front one, and it counts only if what arrives really is the rear camera.
 * The way that works is remembered. If none does, the cameras take turns.
 *
 * What is written to the dashcam: which camera goes into the live stream (as always), and, only if the second stream needs
 * it, the same choice for the second source and a lower quality of the live stream. All put back at the end. Recording has
 * its own settings and is not touched.
 */
internal class DvrBoth(
    private val ctx: Context,
    private val net: Network?,
    private val host: String,
    private val pipe: VideoPipeline,
    private val surfaceA: Surface,
    private val wanted: () -> Boolean,
) {
    companion object {
        private const val PREFS = "dvr_cam"
        private const val KEY = "both_plan3"
        /** The rider asked for the trial, from the dashcam's page. */
        private const val KEY_ASK = "both_ask"
        /** The path being tried: still written there after a crash of the dashcam, and never tried again. */
        private const val KEY_AT = "both_at"
        private const val KEY_BAD = "both_bad"
        /**
         * 23 Dec 2026, on the SR450X: opening av3 (JPEG and sound) next to v1 left the dashcam without an answer and its
         * Wi-Fi gone for some seconds. It also records the ride: so nothing with sound or JPEG next to the live stream, and
         * no trial at all unless the rider asks for it, standing still.
         */
        private val SAFE = listOf("v3", "v5", "v6", "av5", "av6")
        private const val MAIN = "v1"
        private const val SRC1 = "Camera.Preview.Source.1.Camid"
        private const val SRC2 = "Camera.Preview.Source.2.Camid"
        private const val BITRATE = "Camera.Preview.H264.bitrate"
        private const val LOW_BITRATE = "2000000"
        /** The last time two streams were too much for the Wi-Fi: ask for the lighter picture straight away. */
        private const val KEY_LIGHT = "both_light"
        /** Turns: how long each camera stays, with a new connection every time, and when one connection is enough. */
        private const val TURN_MS = 2_000L
        private const val LIVE_TURN_MS = 1_500L
        /** A picture this late is no longer "live": better taking turns than showing the past. */
        private const val MAX_LAG_MS = 1_500L
        /** Trying: how long two streams must run together before they are believed. */
        private const val HOLD_MS = 3_500L

        /** The dashcam is being tried out right now. */
        @Volatile var trying = false; private set

        /** "" not tried yet, "yes" both at once, "no" in turns. */
        fun known(ctx: Context): String {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return ""
            return if (p.startsWith("turns")) "no" else "yes"
        }
        /** Try it out the next time «Tutte e due» comes up. */
        fun ask(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).remove(KEY_LIGHT).putBoolean(KEY_ASK, true).apply()
    }

    /** How to get two cameras: the properties to set first, the two paths, and whether the rear must be chosen after the front has started. */
    private data class Plan(val front: String, val rear: String, val late: Boolean, val src2: Boolean) {
        override fun toString() = "$front|$rear|${if (late) "late" else "-"}|${if (src2) "src2" else "-"}"
        companion object {
            fun of(s: String): Plan? = s.split('|').takeIf { it.size == 4 }?.let { Plan(it[0], it[1], it[2] == "late", it[3] == "src2") }
        }
    }

    private fun prefs() = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun log(s: String) = LogBus.log("[CAM-2] $s")
    private var src2Was: String? = null
    private var bitrateWas: String? = null
    private var a: DvrFeed? = null
    private var b: DvrFeed? = null
    /** Seen while trying: a running stream changes camera without a new connection. */
    private var follows = false
    private var a1 = ""        // what Source.1 was last set to

    /** Until the rider wants something else. Throws when the dashcam can't be reached at all. */
    fun run() {
        try {
            pipe.setCameraLayout(DvrLive.View.BOTH.ordinal, DvrLive.insetTop(ctx))
            var saved = prefs().getString(KEY, null)
            prefs().getString(KEY_AT, null)?.let { log("the last trial of $it never ended: not touching it again"); prefs().edit().remove(KEY_AT).putString(KEY_BAD, prefs().getString(KEY_BAD, "") + "$it ").apply() }
            if (saved == null && !prefs().getBoolean(KEY_ASK, false)) saved = "turns"
            if (saved == null) {
                prefs().edit().putBoolean(KEY_ASK, false).apply()
                trying = true; DvrLive.changed()
                saved = try { probe() } finally { trying = false; DvrLive.changed(); closeB(); closeA() }
                if (saved != null) prefs().edit().putString(KEY, saved).apply()
                log("result: ${saved ?: "not clear this time (moving, dark, or the two pictures look alike): turns for now, another try next time"}")
                DvrLive.changed()
            }
            val plan = saved?.let { Plan.of(it) }
            if (plan != null) {
                var failures = 0
                while (wanted() && failures < 2) {
                    val t = SystemClock.elapsedRealtime()
                    if (!dual(plan)) { failures++; if (SystemClock.elapsedRealtime() - t > 60_000) failures = 1; nap(1500) }
                }
                if (wanted()) {
                    log("both at once does not hold: taking turns from now on")
                    if (prefs().getString(KEY, null) != null) prefs().edit().putString(KEY, "turns").apply()
                    saved = "turns"; DvrLive.changed()
                }
            }
            if (wanted()) turns(saved == "turns-live" || (saved == null && follows))
        } finally {
            closeB(); closeA()
            restore()
        }
    }

    // ---------- the two streams ----------

    private fun openA(path: String): DvrFeed { closeA(); return DvrFeed(path, net, host, surfaceA) { w, h -> pipe.setCameraSize(w, h) }.start().also { a = it } }
    private fun openB(path: String): DvrFeed? {
        closeB()
        val s = pipe.openSecondCamera(1280, 720) ?: return null
        return DvrFeed(path, net, host, s) { w, h -> pipe.setSecondCameraSize(w, h) }.start().also { b = it }
    }
    private fun closeA() { a?.close(); a = null }
    private fun closeB() { val f = b ?: return; b = null; f.close(); pipe.closeSecondCamera() }
    private fun nap(ms: Long) { val end = SystemClock.elapsedRealtime() + ms; while (wanted() && SystemClock.elapsedRealtime() < end) Thread.sleep(40) }

    private fun source1(cam: DvrLive.Cam, quiet: Boolean = false) { DvrLive.setCamera(net, host, cam, quiet); a1 = cam.value }
    private fun source2(cam: DvrLive.Cam): Boolean {
        if (src2Was == null) src2Was = DvrStreams.value(net, host, SRC2).orEmpty()
        return DvrStreams.set(net, host, SRC2, cam.value)
    }

    private fun lighter() {
        bitrateWas = DvrStreams.value(net, host, BITRATE).orEmpty()
        log("live quality $bitrateWas → $LOW_BITRATE: ${DvrStreams.set(net, host, BITRATE, LOW_BITRATE)}")
    }

    private fun restore() {
        try { if (a1 == "rear") source1(DvrLive.Cam.FRONT) } catch (_: Exception) {}
        src2Was?.let { DvrStreams.set(net, host, SRC2, it) }; src2Was = null
        bitrateWas?.let { if (it.isNotEmpty()) DvrStreams.set(net, host, BITRATE, it) }; bitrateWas = null
    }

    private fun sameNow(): Boolean {
        val x = pipe.cameraThumb(false) ?: return false; val y = pipe.cameraThumb(true) ?: return false
        return spread(x) > 3 && spread(y) > 3 && alike(x, y) > 0.8f
    }

    /** Both on, until the rider leaves (true) or one of the two stops, falls behind or turns out to be the wrong camera (false). */
    private fun dual(p: Plan): Boolean {
        closeB(); closeA()
        source1(DvrLive.Cam.FRONT)
        if (p.src2) source2(DvrLive.Cam.REAR)
        if (bitrateWas == null && prefs().getBoolean(KEY_LIGHT, false)) lighter()
        pipe.setCameraSide(0)
        val fa = openA(p.front)
        if (!fa.picture(7000, 2, wanted)) { if (wanted()) log("front stream (${p.front}) did not start ${fa.why}"); return !wanted() }
        if (p.late) source1(DvrLive.Cam.REAR)
        val fb = openB(p.rear) ?: return false
        if (!fb.picture(7000, 2, wanted)) { if (wanted()) log("rear stream (${p.rear}) did not start ${fb.why}"); return !wanted() }
        // Look before showing: the right-hand pane says «posteriore», so it must be.
        var same = 0
        for (k in 0 until 3) { if (sameNow()) same++; nap(250) }
        if (!wanted()) return true
        if (same == 3) { log("both streams carry the same camera: forgetting this way"); prefs().edit().remove(KEY).apply(); return false }
        pipe.showSecondCamera(true)
        log("both cameras live: front ${p.front}, rear ${p.rear}")
        var alike = 0; var late = 0; var n = 0
        var na = fa.frames; var nb = fb.frames; var stats = SystemClock.elapsedRealtime()
        while (wanted()) {
            Thread.sleep(250); n++
            if (!fa.alive(4000) || !fb.alive(4000)) { log("one stream stopped: front silent for ${fa.silentMs()} ms ${fa.why}, rear for ${fb.silentMs()} ms ${fb.why}"); return false }
            late = if (fa.lagMs > MAX_LAG_MS || fb.lagMs > MAX_LAG_MS) late + 1 else 0
            if (late >= 8) {
                log("too far behind: front ${fa.lagMs} ms, rear ${fb.lagMs} ms")
                // The Wi-Fi can't carry two streams at full quality: once, ask for a lighter one.
                if (bitrateWas == null) { lighter(); prefs().edit().putBoolean(KEY_LIGHT, true).apply() }
                return false
            }
            // All the time, not only at the start: the dashcam can lose the choice, and a pane must never show the other camera.
            if (n % 4 == 0) {
                alike = if (sameNow()) alike + 1 else 0
                if (alike >= 3) {
                    pipe.showSecondCamera(false)
                    log("the two panes have become the same camera: setting the dashcam again")
                    return false
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (now - stats >= 10_000) {
                log("10 s: front ${(fa.frames - na) / 10} fps, ${fa.lagMs} ms behind · rear ${(fb.frames - nb) / 10} fps, ${fb.lagMs} ms behind")
                na = fa.frames; nb = fb.frames; stats = now
            }
        }
        return true
    }

    // ---------- in turns ----------

    private fun turns(live: Boolean) {
        closeB()
        log(if (live) "in turns, on one connection" else "in turns")
        var n = 0; var from = SystemClock.elapsedRealtime()
        fun count() { n++; val now = SystemClock.elapsedRealtime(); if (now - from >= 30_000) { log("$n turns in ${(now - from) / 1000} s"); n = 0; from = now } }
        var cam = DvrLive.Cam.FRONT
        if (live) {
            while (wanted()) {
                source1(cam, quiet = true); pipe.setCameraSide(cam.ordinal)
                val f = openA(MAIN)
                if (!f.picture(7000, 2, wanted)) { nap(3000); continue }
                nap(LIVE_TURN_MS)
                while (wanted() && f.alive(3000)) {
                    val before = pipe.cameraThumb(false)
                    cam = if (cam == DvrLive.Cam.FRONT) DvrLive.Cam.REAR else DvrLive.Cam.FRONT
                    pipe.setCameraSide(-1)
                    source1(cam, quiet = true); count()
                    // Keep nothing until the picture has really changed: a pane must never show the other camera.
                    val end = SystemClock.elapsedRealtime() + 1200
                    while (wanted() && SystemClock.elapsedRealtime() < end) {
                        Thread.sleep(60)
                        val t = pipe.cameraThumb(false)
                        if (before != null && t != null && alike(before, t) < 0.8f) break
                    }
                    Thread.sleep(80)
                    pipe.setCameraSide(cam.ordinal)
                    nap(LIVE_TURN_MS)
                }
            }
            return
        }
        while (wanted()) {
            source1(cam, quiet = true); pipe.setCameraSide(cam.ordinal)
            val f = openA(MAIN)
            if (!f.picture(7000, 2, wanted)) { if (wanted()) log("no picture from ${cam.value} ${f.why} — again in 3 s"); closeA(); nap(3000); continue }
            nap(TURN_MS)
            closeA(); count()
            cam = if (cam == DvrLive.Cam.FRONT) DvrLive.Cam.REAR else DvrLive.Cam.FRONT
        }
    }

    // ---------- trying the dashcam out ----------

    private fun look(second: Boolean, settleMs: Long = 500): FloatArray? { nap(settleMs); return if (wanted()) pipe.cameraThumb(second) else null }

    /** A plan, "turns", "turns-live", or null when this moment is not good for telling the two cameras apart. */
    private fun probe(): String? {
        val t0 = SystemClock.elapsedRealtime()
        fun spent() = SystemClock.elapsedRealtime() - t0
        val bad = prefs().getString(KEY_BAD, "").orEmpty().split(' ')
        val paths = DvrStreams.explore(net, host, SAFE.filter { it !in bad })
        log("trying whether the dashcam sends both cameras at once · streams: ${paths.joinToString { "${it.first}(${it.second})" }}")
        // 1. What each camera sees now.
        source1(DvrLive.Cam.FRONT); pipe.setCameraSide(0)
        var fa = openA(MAIN)
        if (!fa.picture(8000, 3, wanted)) { if (!wanted()) return null; throw java.io.IOException("no live picture ${fa.why}") }
        val front = look(false) ?: return null
        // 2. Choose the rear while the front is playing: does the running stream change, or does it keep its camera?
        pipe.setCameraSide(-1)
        source1(DvrLive.Cam.REAR)
        var rear: FloatArray? = null
        var live = false
        val before = fa.frames
        val x = look(false, 1800)
        log("rear chosen while the front plays: ${fa.frames - before} more pictures in 1.8 s, like the front ${x?.let { "%.2f".format(alike(front, it)) }}")
        if (x != null && fa.alive() && alike(front, x) < 0.8f) { live = true; follows = true; rear = x; log("a running stream follows the choice") }
        else if (x != null && fa.alive()) {
            // The SR450X's dashcam: a stream keeps the camera it started with. So the second one, started now, is the rear.
            // Not on the same path, though: there the newcomer silences the first after a moment. Each must hold for a
            // while, with both really moving.
            log("a running stream keeps its camera: looking for a second one next to it")
            var tried = 0; var silenced = 0
            for ((path, kind) in paths) {
                if (!wanted()) return null
                if (spent() > 70_000) { log("time is up"); break }
                if (!fa.alive(1200)) {
                    source1(DvrLive.Cam.FRONT); fa = openA(MAIN)
                    if (!fa.picture(8000, 3, wanted)) return null
                    source1(DvrLive.Cam.REAR); nap(300)
                }
                prefs().edit().putString(KEY_AT, path).commit()
                val f = openB(path) ?: return null
                if (!f.picture(4000, 2, wanted)) {
                    val silent = fa.silentMs(); closeB()
                    if (!wanted()) { prefs().edit().remove(KEY_AT).apply(); return null }
                    log("next to the front, $path ($kind): no picture (${f.got} received) ${f.why} · front silent for $silent ms")
                    if (DvrStreams.value(net, host, SRC1) == null) { log("the dashcam does not answer any more: stopping here"); return null }   // KEY_AT stays: never again
                    prefs().edit().remove(KEY_AT).apply(); continue
                }
                val fromA = fa.frames; val fromB = f.frames
                val y = look(true, HOLD_MS) ?: run { prefs().edit().remove(KEY_AT).apply(); return null }
                val again = pipe.cameraThumb(false)
                val na = fa.frames - fromA; val nb = f.frames - fromB
                val other = alike(front, y); val same = if (again == null) 0f else alike(front, again)
                log("next to the front, $path ($kind): in ${HOLD_MS / 1000.0} s front $na pictures, second $nb · second like the front ${"%.2f".format(other)}, front like itself ${"%.2f".format(same)}, ${f.lagMs} ms behind")
                closeB(); prefs().edit().remove(KEY_AT).apply(); tried++; if (na < 12) silenced++
                if (other < 0.8f && rear == null) rear = y
                if (na >= 12 && nb >= 6 && other < 0.8f && same > 0.7f) return Plan(MAIN, path, late = true, src2 = false).toString()
            }
            log("no second stream holds next to the front ($silenced of $tried silenced it): in turns"); return "turns"
        }
        if (!wanted()) return null
        if (rear == null) {
            fa = openA(MAIN)
            if (!fa.picture(8000, 3, wanted)) return null
            rear = look(false) ?: return null
        }
        log("front/rear likeness ${"%.2f".format(alike(front, rear))}, contrast ${spread(front).toInt()}/${spread(rear).toInt()}")
        if (alike(front, rear) > 0.65f || spread(front) < 3 || spread(rear) < 3) return null
        fun isRear(t: FloatArray) = alike(t, rear) >= 0.6f && alike(t, rear) - alike(t, front) >= 0.3f

        // 3. Front again, and next to it every other stream there is.
        source1(DvrLive.Cam.FRONT)
        if (!live || !fa.alive()) fa = openA(MAIN)
        if (!fa.picture(8000, 3, wanted)) return null
        val check = look(false, if (live) 1500 else 500) ?: return null
        if (alike(front, check) < 0.6f) { log("the front picture has changed meanwhile: the scooter is moving?"); return null }
        pipe.setCameraSide(0)
        val others = paths.filter { it.first != MAIN }
        var unsure = false
        for (round in 0..1) {
            if (round == 1) { if (!source2(DvrLive.Cam.REAR)) { log("no second source to choose"); break } else log("second source set to the rear camera") }
            for ((path, kind) in others) {
                if (!wanted()) return null
                if (spent() > 100_000) { log("time is up"); unsure = true; break }
                if (!fa.alive(3000)) { fa = openA(MAIN); if (!fa.picture(8000, 2, wanted)) return null }
                val f = openB(path) ?: return null
                // A slow Wi-Fi is not a "no": while something arrives, wait longer, and never write it down as the last word.
                if (!f.picture(3000, 2, wanted) && !(f.got > 0 && f.picture(5000, 2, wanted))) {
                    if (!wanted()) return null
                    if (f.got > 0) unsure = true
                    log("$path ($kind): no picture next to the front (${f.got} received) ${f.why}"); closeB(); continue
                }
                val t = look(true) ?: return null
                val both = fa.alive()
                log("$path ($kind): like the front ${"%.2f".format(alike(t, front))}, like the rear ${"%.2f".format(alike(t, rear))}, front still running $both, ${f.lagMs} ms behind")
                closeB()
                if (isRear(t) && both) return Plan(MAIN, path, late = false, src2 = round == 1).toString()
            }
        }
        if (unsure) { log("some streams were too slow to judge"); return null }
        return if (live) "turns-live" else "turns"
    }

    /**
     * What is left of a picture without the brightness of each row. Two opposite views of a road both have a bright sky above
     * and dark asphalt below: that says nothing about which camera it is, what stands left and right does.
     */
    private fun detail(x: FloatArray): FloatArray {
        val d = FloatArray(x.size)
        for (r in 0 until 9) { var m = 0f; for (c in 0 until 16) m += x[r * 16 + c]; m /= 16f; for (c in 0 until 16) d[r * 16 + c] = x[r * 16 + c] - m }
        return d
    }

    /** −1…1: how much two pictures have their light and dark in the same places. */
    private fun alike(a: FloatArray, b: FloatArray): Float {
        val x = detail(a); val y = detail(b)
        var xy = 0f; var xx = 0f; var yy = 0f
        for (i in x.indices) { xy += x[i] * y[i]; xx += x[i] * x[i]; yy += y[i] * y[i] }
        return if (xx <= 0f || yy <= 0f) 1f else xy / sqrt(xx * yy)
    }

    /** How much there is to recognise. */
    private fun spread(x: FloatArray): Float { var s = 0f; for (v in detail(x)) s += v * v; return sqrt(s / x.size) }
}
