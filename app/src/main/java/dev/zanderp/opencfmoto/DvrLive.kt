// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.view.Surface
import java.net.Inet4Address
import java.net.InetAddress
import javax.net.SocketFactory

/**
 * 3.0-voge-cam · the Voge DVR's live view on the dash, instead of Android Auto.
 *
 * The DVR is a separate AIT dash cam with its own Wi-Fi (192.72.1.1, no login; see
 * the notes of the original author). The phone joins that Wi-Fi ([DvrWifi]) while the app
 * projects to the dash over Wi-Fi Direct (verified on the Fold, 16 Dec 2026).
 *  - camera choice: GET /cgi-bin/Config.cgi?action=set&property=Camera.Preview.Source.1.Camid&value=front|rear
 *  - live view:     rtsp://<host>:554/liveRTSP/v1  (H.264 1280x720 ~22 fps), read by [RtspH264Client]
 * Decoded straight into the compositor's camera layer ([VideoPipeline.openCameraLayer]); Android Auto keeps
 * running behind it. If the DVR stops answering (it pauses ~10 s after some streams close) we retry.
 */
object DvrLive {
    enum class Cam(val value: String) { FRONT("front"), REAR("rear") }

    /** How the picture is laid out on the dash. */
    enum class View {
        /** One camera instead of Android Auto. */
        FULL,
        /** Android Auto and, beside it, the camera in its own column. */
        INSET,
        /** Both cameras side by side ([DvrBoth]): at once if the dashcam can, else in turns, the waiting one dimmed and dated. */
        BOTH,
    }

    const val DEFAULT_HOST = "192.72.1.1"
    private const val PREFS = "dvr_cam"
    private const val KEY_HOST = "host"
    private const val RETRY_MS = 3_000L
    /** How long the camera's column stays on the dash without a camera. */
    private const val COLUMN_MS = 30_000L

    /** Camera on the dash, or null when Android Auto (or the dashboard) is shown. */
    @Volatile var cam: Cam? = null
        private set
    @Volatile var view = View.FULL
        private set
    /** For the phone's screen: "", "wifi" (dashcam's Wi-Fi not joined), "moving" (the dash is making room) or "lost" (the dashcam has gone: it is being looked for). */
    @Volatile var problem = ""
        private set

    /** Called on any thread when [cam] changes (UI refresh). */
    @Volatile var onChange: (() -> Unit)? = null

    @Volatile private var worker: Thread? = null
    @Volatile private var client: RtspH264Client? = null

    private fun log(s: String) = LogBus.log(s)

    /** DVR address: 192.72.1.1, or (debug) a PC running scripts/fake_voge_dvr.py. */
    fun host(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HOST, null) ?: SimulatorTarget.ip(ctx) ?: DEFAULT_HOST

    fun setHost(ctx: Context, host: String?) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (host.isNullOrBlank() || host == DEFAULT_HOST) remove(KEY_HOST) else putString(KEY_HOST, host)
        }.apply()
    }

    /** Android Auto is on the dash: the only mode with the camera layer. */
    fun available(): Boolean = AaVideoBridge.pipeline != null && ConnectionState.phase == Phase.STREAMING

    /** Show [which] camera on the dash. False if Android Auto isn't on the dash. */
    @Synchronized
    fun show(ctx: Context, which: Cam, how: View = View.FULL): Boolean {
        if (!available()) {
            log("[CAM] camera needs Android Auto on the dash (phase ${ConnectionState.phase})")
            return false
        }
        val app = ctx.applicationContext
        enabled = true
        if (cam == null && host(app) == DEFAULT_HOST && !patient && findNetwork(app, DEFAULT_HOST, quiet = true) == null) {
            if (!DvrWifi.configured(app)) { problem = "wifi"; onChange?.invoke(); return false }
            if (DirectLink.occupied() || !DvrWifi.fresh(app)) {
                val name = nameOf(which, how)
                waiting = name; waitingSince = SystemClock.elapsedRealtime()
                problem = "moving"; onChange?.invoke()
                Thread({ fetch(app, name) }, "dvr-fetch").start()
                return true
            }
        }
        if (DvrPlayback.active) DvrPlayback.stopAndWait()   // one user of the camera layer at a time
        val was = cam; val wasView = view
        cam = which; view = how; problem = ""
        onChange?.invoke()
        if (worker?.isAlive == true) {
            if (was != which || wasView != how) { log("[CAM] switch to ${which.name.lowercase()} (${how.name})"); client?.close() }
        } else {
            log("[CAM] ${which.name.lowercase()} camera on the dash, ${how.name} (DVR ${host(app)})")
            worker = Thread({ loop(app) }, "dvr-live").also { it.start() }
        }
        return true
    }

    /**
     * The first time in a ride. The phone's list of networks is usually old, because it isn't renewed while the dash is
     * connected: first it is asked for with the map still on the dash, for a few seconds; only if that brings nothing the dash
     * is left alone for a moment.
     */
    private fun fetch(app: Context, name: String) {
        fun wanted() = enabled && waiting == name
        if (!DirectLink.occupied()) {
            AndroidAutoService.easeWifi(true)
            try {
                val t0 = SystemClock.elapsedRealtime(); val asked = DvrWifi.look(app)
                while (wanted() && !DvrWifi.fresh(app) && SystemClock.elapsedRealtime() - t0 < 5_000L) Thread.sleep(250)
                log("[CAM] looked for the dashcam with the map on ($asked): ${DvrWifi.sight(app)}")
            } catch (_: InterruptedException) { return } finally { AndroidAutoService.easeWifi(false) }
            if (!wanted()) return
            if (DvrWifi.fresh(app) && available()) {
                waiting = null; problem = ""
                main.post { if (enabled && cam == null) showNamed(app, name) }
                return
            }
        }
        main.post {
            if (!wanted()) return@post
            DirectLink.fetchDashcam(app) { ok ->
                if (ok || !wanted()) return@fetchDashcam
                if (DvrWifi.why == "pwd" || DvrWifi.why == "refused") { waiting = null; problem = "wifi"; onChange?.invoke(); waitForHand(app, name) }
                else patient = true          // back to the map, and there it goes on being looked for
            }
        }
    }

    /** Start by waiting for the dashcam to be in sight, instead of asking for a network that isn't there. */
    @Volatile private var patient = false

    /** Back to Android Auto. */
    @Synchronized
    fun stop() {
        pendingSwitch?.let { main.removeCallbacks(it) }; pendingSwitch = null
        waiting = null; patient = false
        if (cam == null) { if (problem == "moving") { problem = ""; onChange?.invoke() }; return }
        cam = null; problem = ""
        log("[CAM] off — back to Android Auto")
        client?.close()
        onChange?.invoke()
    }

    /** Off, and wait (≤3 s) until the camera layer is free (before a recorded clip takes it). */
    fun stopAndWait() {
        stop()
        try { worker?.join(3_000) } catch (_: InterruptedException) {}
    }

    internal fun changed() { onChange?.invoke() }

    /**
     * The rider has switched the dashcam on, for this connection only. Each new connection starts with Android Auto and
     * nothing else (his rule, 23 Dec 2026); once on, the first view is always the map with the front camera in the corner.
     */
    @Volatile var enabled = false; private set
    const val FIRST_VIEW = "inset-front"

    fun switchOn(ctx: Context): Boolean = showNamed(ctx, FIRST_VIEW)
    fun switchOff() { enabled = false; problem = ""; stop(); onChange?.invoke() }
    /** «Usala solo a scooter fermo», asked every time the live view is switched on until the rider says not to ask again. */
    fun noticeOff(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("noticeOff", false)
    fun setNoticeOff(ctx: Context, off: Boolean) { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("noticeOff", off).apply() }

    /** Where the camera goes in its column: at the bottom (default) or at the top. */
    fun insetTop(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("insetTop", false)
    fun setInsetTop(ctx: Context, top: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("insetTop", top).apply()
        if (cam != null) AaVideoBridge.pipeline?.setCameraLayout(view.ordinal, top)
    }

    /** The rear camera on the TFT like a rear-view mirror (default), or as the dashcam records it. */
    fun rearMirror(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("rearMirror", true)
    fun setRearMirror(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("rearMirror", on).apply()
        log("[CAM] rear camera as a mirror: $on")
        AaVideoBridge.pipeline?.setRearMirror(on)
    }

    fun showNamed(ctx: Context, name: String): Boolean = when (name) {
        "front" -> show(ctx, Cam.FRONT)
        "rear" -> show(ctx, Cam.REAR)
        "both" -> show(ctx, Cam.FRONT, View.BOTH)
        "inset-front" -> show(ctx, Cam.FRONT, View.INSET)
        "inset-rear" -> show(ctx, Cam.REAR, View.INSET)
        else -> { stop(); true }
    }

    fun shownName(): String = cam?.let { nameOf(it, view) } ?: "aa"

    private fun nameOf(c: Cam, how: View) = when (how) { View.BOTH -> "both"; View.INSET -> "inset-" + c.value; View.FULL -> c.value }

    /** The app could not join the dashcam's Wi-Fi: if the rider does it by hand, the camera he asked for comes up by itself. */
    private fun waitForHand(ctx: Context, name: String) {
        val app = ctx.applicationContext
        val t0 = SystemClock.elapsedRealtime()
        val r = object : Runnable {
            override fun run() {
                if (cam != null || problem != "wifi" || SystemClock.elapsedRealtime() - t0 > 180_000L) return
                if (available() && findNetwork(app, DEFAULT_HOST, quiet = true) != null) { log("[CAM] dashcam Wi-Fi there, joined by hand: showing the camera"); showNamed(app, name); return }
                main.postDelayed(this, 1_000L)
            }
        }
        main.postDelayed(r, 1_000L)
    }

    /** The view asked for while the dash was moving to Wi-Fi Direct: shown as soon as the dash is back. */
    @Volatile private var waiting: String? = null
    @Volatile private var waitingSince = 0L

    /** Android Auto has just reached the dash: show what the rider chose, without the phone. */
    fun onStreaming(ctx: Context) {
        DvrWifi.watch(ctx)      // says so if the phone's Internet is the dashcam's Wi-Fi, which has none
        val asked = waiting; waiting = null
        if (problem == "moving") problem = ""
        if (asked != null && SystemClock.elapsedRealtime() - waitingSince < 150_000L) {
            main.postDelayed({ if (enabled && available() && cam == null) showNamed(ctx.applicationContext, asked) }, 1_200L)
        } else if (cam == null && problem.isEmpty()) enabled = false
        onChange?.invoke()
    }

    fun toggle(ctx: Context): Boolean = if (cam != null) { stop(); true } else show(ctx, Cam.FRONT)


    /** The label in the corner of the dash: which camera, and whether it is still connecting. */
    private fun setLabel(ctx: Context, pipe: VideoPipeline, which: Cam) {
        pipe.setCameraLayout(view.ordinal, insetTop(ctx))
        pipe.setRearMirror(rearMirror(ctx))
        pipe.setCameraSide(which.ordinal)
        val name = ctx.getString(if (which == Cam.FRONT) R.string.dvr_cam_label_front else R.string.dvr_cam_label_rear)
        pipe.setCameraLabel(name, ctx.getString(R.string.dvr_cam_label_connecting, name))
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var pendingSwitch: Runnable? = null
    /** A switch waits this long: the first tap of a ×2 gesture (e.g. Backward ×2 = camera off) must not reconnect. */
    private const val SWITCH_DELAY_MS = 350L

    /** Front ↔ rear while on, after [SWITCH_DELAY_MS] (cancelled by [stop]; a second tap in between cancels it). */
    fun switchCamera(ctx: Context) {
        if (cam == null) return
        val app = ctx.applicationContext
        val prev = pendingSwitch
        if (prev != null) { main.removeCallbacks(prev); pendingSwitch = null; return }
        val r = Runnable {
            pendingSwitch = null
            val c = cam ?: return@Runnable
            show(app, if (c == Cam.FRONT) Cam.REAR else Cam.FRONT, if (view == View.BOTH) View.FULL else view)
        }
        pendingSwitch = r
        main.postDelayed(r, SWITCH_DELAY_MS)
    }

    private fun loop(ctx: Context) {
        var layerPipe: VideoPipeline? = null
        var surface: Surface? = null
        var camSet: Cam? = null
        var lastNet: Network? = null
        val host = host(ctx)
        var seenOnce = false
        try {
            while (true) {
                val chosen = cam ?: break
                val both = view == View.BOTH
                val want = chosen
                val pipe = AaVideoBridge.pipeline
                if (pipe == null || ConnectionState.phase != Phase.STREAMING) {
                    log("[CAM] Android Auto left the dash — camera off")
                    cam = null; if (problem == "lost") problem = ""; onChange?.invoke()
                    break
                }
                if (pipe !== layerPipe) {
                    layerPipe?.closeCameraLayer()
                    surface = pipe.openCameraLayer(1280, 720)
                    layerPipe = pipe
                    pipe.setCameraFonts(font(ctx, "fonts/barlow-condensed-800-italic.ttf"), font(ctx, "fonts/inter-700.ttf"))
                    if (surface == null) { log("[CAM] no camera layer (compositor not ready)"); cam = null; onChange?.invoke(); break }
                }
                setLabel(ctx, pipe, want)
                // It was there a moment ago (25 Dec 2026: the dashcam's Wi-Fi went away twice in a ride and came back by itself,
                // the second time on another channel), or the first search has failed: wait for it to be in sight.
                if ((patient || seenOnce) && (host == DEFAULT_HOST || DvrWifi.testAway != 0) && DvrWifi.configured(ctx) && findNetwork(ctx, host, quiet = true) == null) {
                    patient = false; camSet = null
                    if (!waitForDashcam(ctx, pipe)) continue
                }
                // After a loss the map stays until there is a picture again: no black screen in between.
                if (problem != "lost") { pipe.setCameraState(AaCompositor.CAM_LIVE); fitMap(pipe) }
                var shown = false
                var dec: AvcDecoder? = null
                val t0 = SystemClock.elapsedRealtime()
                try {
                    val net = try { DvrWifi.ensure(ctx, host) { cam != null } } catch (e: IllegalStateException) {
                        if (cam != null && host == DEFAULT_HOST && DvrWifi.configured(ctx) && (seenOnce || DvrWifi.why == "notfound")) { patient = true; continue }
                        // Asking again would only show Android's network window over and over: back to the map, and say why.
                        log("[CAM] ${e.message} — back to Android Auto")
                        if (cam != null) { problem = "wifi"; waitForHand(ctx, nameOf(chosen, view)) }
                        cam = null; onChange?.invoke()
                        break
                    }
                    lastNet = net
                    if (cam == null) break
                    if (both) {
                        camSet = null; seenOnce = true; problem = ""; onChange?.invoke()
                        pipe.setCameraState(AaCompositor.CAM_LIVE); fitMap(pipe)
                        DvrBoth(ctx, net, host, pipe, surface!!) {
                            cam != null && view == View.BOTH && AaVideoBridge.pipeline === pipe && ConnectionState.phase == Phase.STREAMING
                        }.run()
                        continue
                    }
                    if (camSet != want) {
                        try {
                            setCamera(net, host, want)
                            camSet = want
                        } catch (e: Exception) {
                            // Front is the DVR's default: the live view can still start without the command.
                            log("[CAM] camera command failed: ${e.javaClass.simpleName} ${e.message ?: ""}")
                            if (want == Cam.REAR) throw e
                        }
                    }
                    val c = RtspH264Client("rtsp://$host:554/liveRTSP/v1", net?.socketFactory ?: SocketFactory.getDefault()) { log(it) }
                    client = c
                    if (cam != chosen || (view == View.BOTH) != both) continue   // switched while we were setting up
                    c.onSdp = { sdp ->
                        dec?.release()
                        dec = AvcDecoder(surface!!, sdp.sps, sdp.pps, note = { " · torn ${c.torn} · Wi-Fi ${DvrWifi.radio(ctx)}" }, onFrame = {
                            if (!shown) { shown = true; seenOnce = true; if (problem == "lost") { problem = ""; onChange?.invoke() }; pipe.setCameraState(AaCompositor.CAM_LIVE); fitMap(pipe) }
                        }) { w, h ->
                            layerPipe?.setCameraSize(w, h)
                        }
                    }
                    c.onAccessUnit = { au, us -> dec?.feed(au, us) }
                    c.run()
                } catch (e: Exception) {
                    camSet = null          // a dashcam that has restarted is back on its front camera
                    if (cam == chosen) log("[CAM] stream lost after ${(SystemClock.elapsedRealtime() - t0) / 1000}s: ${e.javaClass.simpleName} ${e.message ?: ""}")
                    // Android still shows its Wi-Fi, strong too, and nobody answers there: taking it again is quicker than insisting.
                    if (cam == chosen && !shown && seenOnce && (e is java.net.SocketTimeoutException || e is java.net.SocketException) && DvrWifi.network != null) {
                        log("[CAM] the dashcam doesn't answer (${DvrWifi.radio(ctx)}): leaving its Wi-Fi and taking it again")
                        DvrWifi.release(ctx)
                        for (k in 0 until 10) { if (findNetwork(ctx, host, quiet = true) == null) break; Thread.sleep(200) }
                    }
                } finally {
                    client = null
                    dec?.release()
                }
                if (cam == null) break
                if (cam == chosen && (view == View.BOTH) == both) {
                    if (shown || both) { problem = "lost"; onChange?.invoke(); pipe.setCameraState(AaCompositor.CAM_SEARCH); fitMap(pipe) }
                    Thread.sleep(if (shown) 500L else RETRY_MS)
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            val beside = column; column = false
            val panel = TftPanel.face(ctx) != TftPanel.Face.OFF           // «Il tuo quadro» takes the column back: the map stays as it is
            if (!panel) try { AaVideoBridge.marginSink?.invoke(0, 0, 0, 0) } catch (_: Exception) {}
            layerPipe?.closeCameraLayer()
            if (panel) TftPanel.afterCamera(ctx, beside)
            // Leave the DVR as we found it: its live view on the front camera.
            if (camSet == Cam.REAR) try { setCamera(lastNet, host, Cam.FRONT) } catch (_: Exception) {}
            worker = null
        }
    }

    private val fonts = HashMap<String, android.graphics.Typeface?>()
    private fun font(ctx: Context, path: String) = synchronized(fonts) { fonts.getOrPut(path) { try { android.graphics.Typeface.createFromAsset(ctx.assets, path) } catch (_: Exception) { null } } }

    @Volatile private var column = false
    /** Android Auto lays itself out in the part of the dash that the camera leaves free. */
    private fun fitMap(pipe: VideoPipeline) {
        try {
            val px = pipe.splitRightPx()
            AaVideoBridge.marginSink?.invoke(0, 0, px, 0)
            if (px > 0 && !column) BikeLink.context?.let { TftMap.onColumn(it) }
            column = px > 0
        } catch (e: Exception) { log("[SPLIT] $e") }
    }

    /**
     * The dashcam's Wi-Fi isn't there. Waits for it with the map on the dash and joins it as soon as the phone sees it:
     * within 20 s of a sighting that takes one second and the dash isn't touched. The camera's column says what is going on;
     * after [COLUMN_MS] the map has the whole dash again, and the camera comes back by itself.
     * @return false when nobody wants the camera any more, or Android Auto has left the dash.
     */
    private fun waitForDashcam(ctx: Context, pipe: VideoPipeline): Boolean {
        fun wanted() = cam != null && AaVideoBridge.pipeline === pipe && ConnectionState.phase == Phase.STREAMING
        val t0 = SystemClock.elapsedRealtime()
        var looked = 0L; var tried = 0L; var hidden = false; var looks = 0; var said = 0L
        problem = "lost"; onChange?.invoke()
        pipe.setCameraState(AaCompositor.CAM_SEARCH); fitMap(pipe)
        log("[CAM] the dashcam isn't there: looking for it, with the map on")
        AndroidAutoService.easeWifi(true)
        try {
            while (wanted()) {
                val now = SystemClock.elapsedRealtime()
                if (findNetwork(ctx, DEFAULT_HOST, quiet = true) != null) break
                if (DvrWifi.fresh(ctx) && (tried == 0L || now - tried > 4_000L)) {
                    val ok = DvrWifi.join(ctx) { wanted() }
                    tried = SystemClock.elapsedRealtime()
                    if (ok) break
                    if (DvrWifi.why == "pwd" || DvrWifi.why == "refused") { problem = "wifi"; cam = null; onChange?.invoke(); return false }
                    AndroidAutoService.easeWifi(true)      // the attempt had put it back
                } else if (looked == 0L || now - looked > (if (now - t0 < 180_000L) 31_000L else 60_000L)) {
                    looked = now; looks++; DvrWifi.look(ctx)
                } else if (!DvrWifi.front && !DvrWifi.screenOn(ctx) && now - looked > 8_000L && now - tried > 45_000L && DvrWifi.listAgeMs(ctx) > 25_000L) {
                    // Asking hasn't renewed the list: a request for that very network makes Android look by itself. Only with the
                    // screen off: otherwise it opens a window, over our page or over whatever app is open.
                    DvrWifi.join(ctx) { wanted() }.also { tried = SystemClock.elapsedRealtime(); AndroidAutoService.easeWifi(true) }
                }
                if (!hidden && now - t0 > COLUMN_MS) {
                    hidden = true
                    pipe.setCameraState(AaCompositor.CAM_HIDDEN); fitMap(pipe)
                }
                if (now - said > 60_000L) { if (said > 0L) log("[CAM] still looking for the dashcam ($looks looks): ${DvrWifi.sight(ctx)}"); said = now }
                Thread.sleep(500)
            }
        } finally { AndroidAutoService.easeWifi(false) }
        if (!wanted()) return false
        log("[CAM] the dashcam is back after ${(SystemClock.elapsedRealtime() - t0) / 1000} s")
        onChange?.invoke()
        return true
    }

    /** The Wi-Fi network the DVR is on (same subnet as [host]); null → the default network. */
    internal fun findNetwork(ctx: Context, host: String, quiet: Boolean = false): Network? {
        if (DvrWifi.testAway != 0) return if (DvrWifi.testAway == 1) null else ctx.getSystemService(ConnectivityManager::class.java)?.activeNetwork
        if (host == DEFAULT_HOST) DvrWifi.network?.let { return it }
        val target = try { InetAddress.getByName(host) as? Inet4Address } catch (_: Exception) { null } ?: return null
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val lp = cm.getLinkProperties(n) ?: continue
            for (la in lp.linkAddresses) {
                val a = la.address as? Inet4Address ?: continue
                if (sameSubnet(a, target, la.prefixLength)) return n
            }
        }
        if (!quiet) log("[CAM] no Wi-Fi network on the DVR's subnet ($host) — is the phone on the DVR Wi-Fi? Trying the default network")
        return null
    }

    internal fun sameSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
        val ia = a.address; val ib = b.address
        var bits = prefix.coerceIn(0, 32)
        for (i in 0 until 4) {
            val m = if (bits >= 8) 0xff else ((0xff shl (8 - bits)) and 0xff)
            if ((ia[i].toInt() and m) != (ib[i].toInt() and m)) return false
            bits = (bits - 8).coerceAtLeast(0)
        }
        return true
    }

    /**
     * Which camera the DVR's live view shows (the only "set" we send; tested 16 Dec, recording unaffected).
     * A plain HTTP/1.0 GET over a socket of the DVR's network: no cleartext policy in the way, any host.
     */
    internal fun setCamera(net: Network?, host: String, which: Cam, quiet: Boolean = false) {
        val path = "/cgi-bin/Config.cgi?action=set&property=Camera.Preview.Source.1.Camid&value=${which.value}"
        val sock = (net?.socketFactory ?: SocketFactory.getDefault()).createSocket()
        try {
            sock.connect(java.net.InetSocketAddress(host, 80), 2500)
            sock.soTimeout = 4000
            sock.getOutputStream().apply {
                write("GET $path HTTP/1.0\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                flush()
            }
            val reply = sock.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            val status = reply.substringBefore("\r\n")
            val body = reply.substringAfter("\r\n\r\n", "").trim().replace('\n', ' ')
            if (!quiet) log("[CAM] DVR live view → ${which.value}: $status | $body")
            if (!status.contains(" 200")) throw java.io.IOException("DVR answered $status")
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }
}

/** H.264 → Surface. Waits for a keyframe; reports the real picture size once the decoder knows it. */
internal class AvcDecoder(surface: Surface, sps: ByteArray?, pps: ByteArray?, private val onFrame: (() -> Unit)? = null, private val note: (() -> String)? = null, private val onSize: (Int, Int) -> Unit) {
    private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val info = MediaCodec.BufferInfo()
    private var gotKey = false
    private var fed = 0
    private var rendered = 0
    private var dropped = 0
    private var lastStats = SystemClock.elapsedRealtime()
    private var released = false
    /** When the last picture came out, or the first data came in. */
    private var movedAt = 0L
    private var any = false

    init {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
        fun annexB(n: ByteArray) = java.nio.ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + n)
        if (sps != null && pps != null) { f.setByteBuffer("csd-0", annexB(sps)); f.setByteBuffer("csd-1", annexB(pps)) }
        if (android.os.Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        codec.configure(f, surface, null, 0)
        codec.start()
    }

    private fun isKey(au: ByteArray): Boolean {
        var i = 0
        while (i + 4 < au.size) {
            if (au[i].toInt() == 0 && au[i + 1].toInt() == 0 && au[i + 2].toInt() == 0 && au[i + 3].toInt() == 1) {
                val t = au[i + 4].toInt() and 0x1f
                if (t == 5 || t == 7) return true
                i += 4
            } else i++
        }
        return false
    }

    fun feed(au: ByteArray, us: Long) {
        if (released) return
        // The dashcam is sending and nothing comes out: the decoder is stuck, and by itself it doesn't recover (29 Dec 2026: the
        // same rear picture on the TFT for two minutes, until he changed camera). Whoever called starts again from scratch.
        val seen = SystemClock.elapsedRealtime()
        if (movedAt == 0L) movedAt = seen
        else if (seen - movedAt > (if (any) STUCK_MS else START_MS)) throw IllegalStateException("data arrive but the picture has stood still for ${(seen - movedAt) / 1000} s")
        if (!gotKey) { if (!isKey(au)) return; gotKey = true; LogBus.log("[CAM] first keyframe from the DVR") }
        val idx = codec.dequeueInputBuffer(30_000)
        if (idx < 0) { dropped++ } else {
            val buf = codec.getInputBuffer(idx) ?: return
            buf.clear()
            if (au.size > buf.capacity()) { codec.queueInputBuffer(idx, 0, 0, us, 0); dropped++; return }
            buf.put(au)
            codec.queueInputBuffer(idx, 0, au.size, us, 0)
            fed++
        }
        drain()
        val now = SystemClock.elapsedRealtime()
        if (now - lastStats >= 10_000) {
            LogBus.log("[CAM] 10 s: fed $fed, shown $rendered, dropped $dropped (${rendered / 10} fps)${try { note?.invoke().orEmpty() } catch (_: Exception) { "" }}")
            fed = 0; rendered = 0; dropped = 0; lastStats = now
        }
    }

    private fun drain() {
        while (true) {
            val o = codec.dequeueOutputBuffer(info, 0)
            when {
                o >= 0 -> { codec.releaseOutputBuffer(o, true); rendered++; any = true; movedAt = SystemClock.elapsedRealtime(); onFrame?.invoke() }
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    var w = f.getInteger(MediaFormat.KEY_WIDTH)
                    var h = f.getInteger(MediaFormat.KEY_HEIGHT)
                    if (f.containsKey("crop-right") && f.containsKey("crop-left")) w = f.getInteger("crop-right") - f.getInteger("crop-left") + 1
                    if (f.containsKey("crop-bottom") && f.containsKey("crop-top")) h = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1
                    LogBus.log("[CAM] picture ${w}x$h")
                    onSize(w, h)
                }
                else -> return
            }
        }
    }

    private companion object { const val STUCK_MS = 3_000L; const val START_MS = 6_000L }

    fun release() {
        if (released) return
        released = true
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }
}
