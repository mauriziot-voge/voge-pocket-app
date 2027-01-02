package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLUtils
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * GPU fit/scale compositor for the Android Auto → bike video path.
 *
 * The AA video decoder renders into [inputSurface] (backed by a [SurfaceTexture]). Each decoded
 * frame is drawn — centered, on a black background — into the encoder's input surface (set later via
 * [setOutput], once the bike tells us its canvas size). This decouples the AA source resolution
 * (a fixed 16:9-ish landscape/portrait) from the differently-shaped bike canvas. The user's
 * [ScreenFit] preference chooses how: FILL (cover/crop), FIT (letterbox), or STRETCH (distort).
 *
 * [inputSurface] exists immediately (before the bike connects) so AA can reach steady video, which
 * is what triggers the bike hand-off in the first place. Until [setOutput] is called the render
 * thread just drains decoded frames (keeps AA flowing) without drawing anywhere.
 *
 * All GL work happens on a dedicated thread with the EGL context current. Based on the standard
 * SurfaceTexture→encoder pattern (Grafika).
 */
class AaCompositor(private val log: (String) -> Unit) {

    companion object {
        /** The camera's picture is on the dash. */
        const val CAM_LIVE = 0
        /** The dashcam has gone and is being looked for: its column says so, with no picture. */
        const val CAM_SEARCH = 1
        /** Still being looked for, but it takes long: Android Auto has the whole dash meanwhile. */
        const val CAM_HIDDEN = 2
        /** A picture older than this is not live. */
        private const val CAM_STALE_MS = 1_200L
    }

    private val thread = HandlerThread("aa-compositor").apply { start() }
    private val handler = Handler(thread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE   // keeps a current surface before output exists
    private var windowSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    // Optional second render target: an in-app phone preview (HudViewActivity). The same decoded AA
    // frame is drawn — aspect-fit — into this surface so the rider can watch/drive the dash from the
    // phone. It's independent of the bike encoder output and works even before the bike links.
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    @Volatile private var previewW = 0
    @Volatile private var previewH = 0
    private var ppX = 0
    private var ppY = 0
    private var ppW = 0
    private var ppH = 0
    // AA source (decoder buffer) dims — the preview aspect-fits these; known from start(), independent
    // of whether the bike canvas (setOutput) is configured yet.
    @Volatile private var bufW = 0
    @Volatile private var bufH = 0

    private var program = 0
    private var aPosition = 0
    private var aTexCoord = 0
    private var uTexMatrix = 0
    private var uCrop = 0
    private var textureId = 0

    // Fraction of the coded AA frame that holds content (1.0 = whole frame). <1 when match-panel-aspect
    // margins are advertised: AA draws its UI into a sub-rect, so we sample only that region.
    @Volatile private var cropU = 1f
    @Volatile private var cropV = 1f
    private lateinit var surfaceTexture: SurfaceTexture

    /** Where the AA decoder renders. Valid after [start]. */
    @Volatile var inputSurface: Surface? = null
        private set

    // Output canvas (bike) + source (AA) dims; viewport is derived from these.
    @Volatile private var canvasW = 0
    @Volatile private var canvasH = 0
    @Volatile private var srcW = 0
    @Volatile private var srcH = 0
    @Volatile private var vpX = 0
    @Volatile private var vpY = 0
    @Volatile private var vpW = 0
    @Volatile private var vpH = 0
    @Volatile private var fitMode: ScreenFit = ScreenFit.FILL
    // Usable area after ScreenMargins, top-left origin (same convention as vpX/vpY and touch).
    @Volatile private var areaX = 0
    @Volatile private var areaY = 0
    @Volatile private var areaWpx = 0
    @Volatile private var areaHpx = 0
    /** "Fit to dash" screen open: draw a yellow frame around the usable area on the bike. */
    @Volatile private var calibrating = false

    private val texMatrix = FloatArray(16)

    // v2.4 · welcome / goodbye card: a bitmap shown on the dash INSTEAD of the AA frame for a few seconds
    // (it covers the usable area; the rest stays black). Built on the GL thread once the area is known.
    @Volatile private var cardUntil = 0L
    private var cardPending: Bitmap? = null
    private var cardTex = 0
    private var cardProg = 0
    private var cardPos = 0
    private var cardTc = 0
    private var cardSampler = 0
    private val cardQuad: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            // Same positions as [quad]; v flipped because a Bitmap's first row is the TOP.
            put(floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f,
            ))
            position(0)
        }

    // v2.4 · live layer (custom dashboard): like a card that never ends and is rebuilt every
    // [LIVE_TICK_MS]. While it is set the Android Auto frames are still decoded (so audio / guidance keep
    // flowing and going back is instant) but they are not drawn: the encoder only sees the dashboard.
    @Volatile private var liveBuild: ((Int, Int) -> Bitmap?)? = null
    private var cardKeep = false
    /** The pending/shown bitmap covers the whole canvas (live dashboard), not the margin area (cards). */
    private var cardFullCanvas = false          // true: [cardPending] belongs to the caller (reused), don't recycle it
    private val LIVE_TICK_MS = 125L       // 8 fps: gauges don't need more, and a static scene is cheap to encode

    // A4 · [liveSig] returns what the dashboard would paint (already rounded). Same as last tick → no
    // redraw, no upload, no encode; still redrawn at least every [LIVE_FORCE_MS].
    @Volatile private var liveSig: (() -> Any?)? = null
    private var lastLiveSig: Any? = null
    private var lastLiveDrawMs = 0L
    private var liveForce = true
    private val LIVE_FORCE_MS = 2_000L

    // 2.5 · Android Auto window inside the custom dashboard: the live layer is drawn first, then the
    // latest Android Auto frame, aspect-fit (nothing cropped) into [AaWindowLayout.window]. Asked each
    // frame, so switching the dashboard design takes effect at once.
    @Volatile private var aaWindow: () -> Boolean = { false }
    /** [aaWindow] as of the last live tick (8 Hz): read every frame without touching the prefs. */
    @Volatile private var windowCached = false

    // 3.0-voge-cam · camera layer: a second video input (the DVR's live view, decoded by [DvrLive] into
    // [camSurface]) drawn on the dash INSTEAD of Android Auto, aspect-fit on black. Like the live layer,
    // Android Auto keeps decoding behind it, so switching back is instant.
    private var camTexId = 0
    private var camTexture: SurfaceTexture? = null
    private var camSurface: Surface? = null
    @Volatile private var camOn = false
    @Volatile private var camHas = false
    private val camMatrix = FloatArray(16)
    @Volatile private var camW = 0
    @Volatile private var camH = 0
    private var camLastDrawMs = 0L
    private var camPending = false
    // Corner label ("FRONT" / "REAR", or "… connecting" until the first frame), drawn over the camera.
    @Volatile private var camLabelReady: String? = null
    @Volatile private var camLabelConnecting: String? = null
    private var camLabelTex = 0
    private var camLabelShown: String? = null
    private var camLabelBmpW = 0
    private var camLabelBmpH = 0
    private var camLabelForH = 0

    // Layouts of the camera layer (DvrLive.View): 0 = instead of Android Auto, 1 = inset over Android Auto, 2 = both cameras.
    @Volatile private var camLayout = 0
    @Volatile private var camInsetTop = false
    private var camSide = 0
    /** Layout 2: the last picture of each camera, kept while the other one has its turn. */
    private val sideTex = IntArray(2)
    private var sideFbo = 0
    private val sideAt = LongArray(2)
    private var sideW = 0
    private var sideH = 0
    // Layout 1, map and camera side by side: Android Auto keeps the left part, the camera has its own column.
    @Volatile private var camState = CAM_LIVE
    private var camFrameAt = 0L
    /** The camera is alone on the dash: Android Auto isn't drawn. */
    private fun camCovers() = camOn && camLayout != 1 && camState == CAM_LIVE
    private fun splitOn() = camOn && camState != CAM_HIDDEN && (camLayout == 1 || camState == CAM_SEARCH)
    private fun camFresh() = camHas && android.os.SystemClock.uptimeMillis() - camFrameAt < CAM_STALE_MS

    // «Il tuo quadro» ([TftPanel]): the same column, with the rider's readings, when no camera is on the dash.
    @Volatile private var panelBuild: ((Int, Int) -> Bitmap?)? = null
    private var panelSig: (() -> Any?)? = null
    private var panelEvery = 500L
    private var panelShown: Any? = null
    private var panelTex = 0
    private var panelTexW = 0
    private var panelTexH = 0
    private fun panelOn() = panelBuild != null && !camOn && liveBuild == null
    /** Android Auto shares the dash with a column on its right, the camera's or the readings'. */
    private fun columnOn() = splitOn() || panelOn()

    // The other screens of «Il tuo quadro» ([DashScene]): pieces laid over Android Auto, wherever they are.
    private var scene: DashScene? = null
    private var sceneEvery = 250L
    private class Layer { var tex = 0; var w = 0; var h = 0; var shown: Any? = null }
    private val layers = ArrayList<Layer>()
    private fun sceneOn() = scene != null && !camOn && liveBuild == null

    /** Null: none. Every [every] ms the scene is asked what it would show, and only the pieces that have changed are drawn. */
    fun setScene(s: DashScene?, every: Long) {
        handler.post {
            val was = scene != null
            handler.removeCallbacks(sceneTick)
            scene = s; sceneEvery = every.coerceAtLeast(80L)
            for (l in layers) if (l.tex != 0) try { GLES20.glDeleteTextures(1, intArrayOf(l.tex), 0) } catch (_: Exception) {}
            layers.clear()
            if (s != null) { repeat(s.areas.size) { layers.add(Layer()) }; log("[PANEL] scene on, ${s.areas.size} pieces"); sceneTick.run() }
            else if (was) { log("[PANEL] scene off"); if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame() }
        }
    }

    private val sceneTick = object : Runnable {
        override fun run() {
            val s = scene ?: return
            if (sceneOn() && !linkIdle && canvasW > 0 && windowSurface != EGL14.EGL_NO_SURFACE) {
                val now = android.os.SystemClock.uptimeMillis()
                if (paintScene(s) && cardUntil <= now && (s.covers || now - lastDrawMs > 2 * frameInterval())) drawFrame()
            }
            handler.postDelayed(this, sceneEvery)
        }
    }

    /** True when something has changed. */
    private fun paintScene(s: DashScene): Boolean {
        val want = try { s.look() } catch (e: Exception) { log("[PANEL] scene not read: $e"); return false }
        var changed = false
        s.areas.forEachIndexed { i, a ->
            val l = layers.getOrNull(i) ?: return@forEachIndexed
            val r = sceneBox(a); val w = r[2]; val h = r[3]
            if (w < 2 || h < 2 || (l.tex != 0 && l.w == w && l.h == h && l.shown != null && l.shown == want.getOrNull(i))) return@forEachIndexed
            val b = try { s.paint(i, w, h) } catch (e: Exception) { log("[PANEL] scene not drawn: $e"); null } ?: return@forEachIndexed
            if (l.tex == 0) l.tex = upload(b) else {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, l.tex)
                if (w == l.w && h == l.h) GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, b) else GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
            }
            l.w = w; l.h = h; l.shown = want.getOrNull(i); changed = true
        }
        return changed
    }

    /** From the sheet the scenes are drawn on to the pixels of this dash: x, y from the top left, width, height. */
    private fun sceneBox(a: DashScene.Area): IntArray {
        val v = visible()
        fun x(u: Int) = v[0] + Math.round(u * v[2] / DashScene.W.toFloat())
        fun y(u: Int) = v[1] + Math.round(u * v[3] / DashScene.H.toFloat())
        return intArrayOf(x(a.x), y(a.y), x(a.x + a.w) - x(a.x), y(a.y + a.h) - y(a.y))
    }

    private fun drawScene() {
        val s = scene ?: return
        if (layers.any { it.tex == 0 }) paintScene(s)
        s.areas.forEachIndexed { i, a ->
            val l = layers.getOrNull(i) ?: return@forEachIndexed
            if (l.tex != 0) { val r = sceneBox(a); drawTex(l.tex, r[0], r[1], r[2], r[3], blend = !a.opaque, fromGl = false) }
        }
    }

    /**
     * What Android Auto has to leave empty around its picture (left, top, right, bottom, in its own pixels) so that its whole
     * layout fits in what the camera's column, or «Il tuo quadro», leaves free.
     */
    fun marginsPx(): IntArray {
        val right = splitRightPx()
        if (right > 0) return intArrayOf(0, 0, right, 0)
        val out = IntArray(4)
        onGl {
            val s = scene
            if (s != null && sceneOn() && !s.covers && vpW > 0 && vpH > 0 && srcW > 0 && srcH > 0 && canvasW > 0) {
                val v = visible(); val n = s.insets
                fun px(edge: Float, src: Int, vp: Int) = (edge * src / vp).toInt().coerceIn(0, src / 2) and 1.inv()
                if (n[0] > 0) out[0] = px(v[0] + n[0] * v[2] / DashScene.W.toFloat() - vpX, srcW, vpW)
                if (n[1] > 0) out[1] = px(v[1] + n[1] * v[3] / DashScene.H.toFloat() - vpY, srcH, vpH)
                if (n[2] > 0) out[2] = px(vpX + vpW - (v[0] + v[2] - n[2] * v[2] / DashScene.W.toFloat()), srcW, vpW)
                if (n[3] > 0) out[3] = px(vpY + vpH - (v[1] + v[3] - n[3] * v[3] / DashScene.H.toFloat()), srcH, vpH)
            }
        }
        return out
    }

    /** [build] draws the column ([every] ms it is asked whether [sig] has changed), on the GL thread. Null: no column. */
    fun setPanel(build: ((Int, Int) -> Bitmap?)?, sig: (() -> Any?)?, every: Long) {
        handler.post {
            val was = panelBuild != null
            handler.removeCallbacks(panelTick)
            panelBuild = build; panelSig = sig; panelEvery = every.coerceAtLeast(100L); panelShown = null
            if (build != null) { log("[PANEL] column on (${1000 / panelEvery} looks a second)"); panelTick.run() }
            else if (was) { log("[PANEL] column off"); if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame() }
        }
    }

    private val panelTick = object : Runnable {
        override fun run() {
            if (panelBuild == null) return
            if (panelOn() && !linkIdle && canvasW > 0 && windowSurface != EGL14.EGL_NO_SURFACE) {
                val sig = try { panelSig?.invoke() } catch (_: Exception) { null }
                if (sig == null || sig != panelShown) {
                    if (paintPanel()) panelShown = sig
                    // The map moves by itself and takes the column along; when it stands still the column needs its own frame.
                    if (cardUntil <= android.os.SystemClock.uptimeMillis() && android.os.SystemClock.uptimeMillis() - lastDrawMs > 2 * frameInterval()) drawFrame()
                }
            }
            handler.postDelayed(this, panelEvery)
        }
    }

    // The same readings, a few of them, above the dashcam's picture.
    private var infoBuild: ((Int, Int) -> Bitmap?)? = null
    private var infoSig: (() -> Any?)? = null
    private var infoEvery = 500L
    private var infoShown: Any? = null
    private var infoTex = 0
    private var infoW = 0
    private var infoH = 0
    private var infoTexW = 0
    private var infoTexH = 0

    fun setInfo(build: ((Int, Int) -> Bitmap?)?, sig: (() -> Any?)?, every: Long) {
        handler.post {
            handler.removeCallbacks(infoTick)
            infoBuild = build; infoSig = sig; infoEvery = every.coerceAtLeast(100L); infoShown = null
            if (build != null) infoTick.run()
        }
    }

    private val infoTick = object : Runnable {
        override fun run() {
            if (infoBuild == null) return
            if (splitOn() && infoW > 0 && !linkIdle && windowSurface != EGL14.EGL_NO_SURFACE) {
                val sig = try { infoSig?.invoke() } catch (_: Exception) { null }
                if (sig == null || sig != infoShown) {
                    if (paintInfo()) infoShown = sig
                    if (android.os.SystemClock.uptimeMillis() - lastDrawMs > 2 * frameInterval()) drawFrame()
                }
            }
            handler.postDelayed(this, infoEvery)
        }
    }

    private fun paintInfo(): Boolean {
        val w = infoW; val h = infoH
        val b = try { infoBuild?.invoke(w, h) } catch (e: Exception) { log("[PANEL] info failed: $e"); null } ?: return false
        if (infoTex == 0) { infoTex = upload(b); infoTexW = w; infoTexH = h; return true }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, infoTex)
        if (w == infoTexW && h == infoTexH) GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, b)
        else { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); infoTexW = w; infoTexH = h }
        return true
    }

    private fun paintPanel(): Boolean {
        val v = visible(); val w = v[0] + v[2] - splitX(); val h = v[3]
        if (w < 40 || h < 40) return false
        val b = try { panelBuild?.invoke(w, h) } catch (e: Exception) { log("[PANEL] draw failed: $e"); null } ?: return false
        if (panelTex == 0) { panelTex = upload(b); panelTexW = w; panelTexH = h; return true }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, panelTex)
        if (w == panelTexW && h == panelTexH) GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, b)
        else { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); panelTexW = w; panelTexH = h }
        return true
    }

    private fun drawPanelColumn() {
        val v = visible(); val x0 = splitX(); val w = v[0] + v[2] - x0
        if (panelShown == null || w != panelTexW || v[3] != panelTexH) { if (paintPanel()) panelShown = try { panelSig?.invoke() } catch (_: Exception) { null } }
        if (panelTex == 0) { box(x0, v[1], w, v[3], 0.047f, 0.071f, 0.055f); return }
        drawTex(panelTex, x0, v[1], w, v[3], blend = false, fromGl = false)
    }

    /** [CAM_LIVE], [CAM_SEARCH] (the dashcam has gone: its column says so) or [CAM_HIDDEN] (Android Auto alone meanwhile). */
    fun setCameraState(state: Int) {
        handler.post {
            if (state == camState) return@post
            camState = state
            if (state != CAM_LIVE) camHas = false          // never an old picture on the dash
            if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame()
        }
    }

    private class Tag(val tex: Int, val w: Int, val h: Int)
    private val tags = LinkedHashMap<String, Tag>()

    fun setCameraLayout(layout: Int, insetTop: Boolean) {
        handler.post {
            if (layout != camLayout) { sideAt.fill(0L); camLayout = layout }
            camInsetTop = insetTop
            if (camOn && windowSurface != EGL14.EGL_NO_SURFACE) drawFrame()
        }
    }

    /** Layout 2: whose picture arrives from now on (0 = front, 1 = rear, -1 = not sure yet: keep nothing). */
    fun setCameraSide(side: Int) { handler.post { camSide = side.coerceIn(-1, 1); camHas = false } }

    /** Corner label: [ready] once frames flow, [connecting] before. A new camera ([newPicture]) starts on black. */
    fun setCameraLabel(ready: String?, connecting: String?, newPicture: Boolean = true) {
        handler.post {
            if (newPicture && ready != camLabelReady) camHas = false
            camLabelReady = ready; camLabelConnecting = connecting
            if (camOn && (windowSurface != EGL14.EGL_NO_SURFACE || previewSurface != EGL14.EGL_NO_SURFACE)) drawFrame()
        }
    }

    /**
     * Show the camera layer and return the Surface its decoder renders into ([w]x[h] = the stream's
     * size, for the aspect fit). Blocks until the GL thread made it. Null if GL isn't up.
     */
    fun openCameraLayer(w: Int, h: Int): Surface? {
        var out: Surface? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                if (camTexId == 0) {
                    val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); camTexId = ids[0]
                    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTexId)
                    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                }
                releaseCameraSurface()
                camW = w; camH = h
                val st = SurfaceTexture(camTexId)
                st.setDefaultBufferSize(w, h)
                st.setOnFrameAvailableListener({ handler.post { onCamFrame() } }, handler)
                camTexture = st
                camSurface = Surface(st)
                Matrix.setIdentityM(camMatrix, 0)
                camHas = false; camState = CAM_LIVE
                sideAt.fill(0L)
                camOn = true
                log("[CAM] camera layer on (${w}x$h) — Android Auto keeps running behind it")
                if (windowSurface != EGL14.EGL_NO_SURFACE || previewSurface != EGL14.EGL_NO_SURFACE) drawFrame()
                out = camSurface
            } catch (e: Exception) {
                log("[CAM] camera layer failed: $e")
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return out
    }

    /** Back to Android Auto (or the dashboard). Blocks until the Surface is released. */
    fun closeCameraLayer() {
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                val was = camOn
                camOn = false; camHas = false
                releaseCameraSurface(); cam2Shown = false; releaseCam2()
                if (was) {
                    log("[CAM] camera layer off — back to Android Auto")
                    liveForce = true
                    if (windowSurface != EGL14.EGL_NO_SURFACE || previewSurface != EGL14.EGL_NO_SURFACE) drawFrame()
                }
            } finally {
                latch.countDown()
            }
        }
        try { latch.await(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
    }

    /** The stream changed size (e.g. front ↔ rear): refit. */
    fun setCameraSize(w: Int, h: Int) {
        handler.post {
            camW = w; camH = h
            try { camTexture?.setDefaultBufferSize(w, h) } catch (_: Exception) {}
        }
    }

    private fun releaseCameraSurface() {
        try { camSurface?.release() } catch (_: Exception) {}
        try { camTexture?.release() } catch (_: Exception) {}
        camSurface = null; camTexture = null
    }

    private fun onCamFrame() {
        val st = camTexture ?: return
        try { st.updateTexImage(); st.getTransformMatrix(camMatrix) } catch (_: Exception) { return }
        if (!camOn) return
        camHas = true; camFrameAt = android.os.SystemClock.uptimeMillis()
        if (camLayout == 2) keepSide()
        val idle = android.os.SystemClock.uptimeMillis() - camLastDrawMs
        if (idle >= frameInterval()) drawFrame() else camPending = true
    }

    /** The part of the dash that nothing covers, in canvas pixels from the top left. */
    private fun visible(): IntArray {
        val t = ScreenMargins.top.coerceIn(0, canvasH / 2); val b = ScreenMargins.bottom.coerceIn(0, canvasH / 2)
        val l = ScreenMargins.left.coerceIn(0, canvasW / 2); val r = ScreenMargins.right.coerceIn(0, canvasW / 2)
        return intArrayOf(l, t, canvasW - l - r, canvasH - t - b)
    }

    // ---------- a second camera, for the dashcams that send both at once (layout 2) ----------

    private var cam2TexId = 0
    private var cam2Texture: SurfaceTexture? = null
    private var cam2Surface: Surface? = null
    private val cam2Matrix = FloatArray(16)
    @Volatile private var cam2Has = false
    private var cam2W = 0
    private var cam2H = 0
    /** False while a stream is only being tried out: its pictures are measured, not shown. */
    private var cam2Shown = false

    private fun onGl(block: () -> Unit) {
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post { try { block() } catch (e: Exception) { log("[CAM] $e") } finally { latch.countDown() } }
        try { latch.await(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    private fun releaseCam2() {
        try { cam2Surface?.release() } catch (_: Exception) {}
        try { cam2Texture?.release() } catch (_: Exception) {}
        cam2Surface = null; cam2Texture = null; cam2Has = false
    }

    /** A fresh Surface for the second stream (always the right-hand pane). */
    fun openSecondCamera(w: Int, h: Int): Surface? {
        var out: Surface? = null
        onGl {
            if (cam2TexId == 0) {
                val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); cam2TexId = ids[0]
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cam2TexId)
                for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, GLES20.GL_LINEAR)
                for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, GLES20.GL_CLAMP_TO_EDGE)
            }
            releaseCam2()
            cam2W = w; cam2H = h; cam2Shown = false
            val st = SurfaceTexture(cam2TexId)
            st.setDefaultBufferSize(w, h)
            st.setOnFrameAvailableListener({ handler.post { if (cam2Texture === st) onCam2Frame(st) } }, handler)
            Matrix.setIdentityM(cam2Matrix, 0)
            cam2Texture = st; cam2Surface = Surface(st)
            out = cam2Surface
        }
        return out
    }

    fun setSecondCameraSize(w: Int, h: Int) { handler.post { cam2W = w; cam2H = h; try { cam2Texture?.setDefaultBufferSize(w, h) } catch (_: Exception) {} } }
    /** Off also empties its pane: what is there may be the wrong camera. */
    fun showSecondCamera(on: Boolean) { handler.post { cam2Shown = on; if (!on) sideAt[1] = 0L } }
    fun closeSecondCamera() = onGl { cam2Shown = false; releaseCam2() }

    private fun onCam2Frame(st: SurfaceTexture) {
        try { st.updateTexImage(); st.getTransformMatrix(cam2Matrix) } catch (_: Exception) { return }
        cam2Has = true
        if (!camOn || camLayout != 2 || !cam2Shown) return
        keepSide(1, cam2TexId, cam2Matrix, cam2W, cam2H)
        val idle = android.os.SystemClock.uptimeMillis() - camLastDrawMs
        if (idle >= frameInterval()) drawFrame() else camPending = true
    }

    private var thumbTex = 0
    private var thumbFbo = 0

    /** The picture arriving now, as 16×9 brightness values: enough to tell which camera it is. Null before the first one. */
    fun cameraThumb(second: Boolean): FloatArray? {
        var out: FloatArray? = null
        onGl {
            if (!(if (second) cam2Has else camHas)) return@onGl
            val w = 64; val h = 36
            if (thumbFbo == 0) {
                val id = IntArray(1)
                GLES20.glGenFramebuffers(1, id, 0); thumbFbo = id[0]
                GLES20.glGenTextures(1, id, 0); thumbTex = id[0]
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, thumbTex)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
                for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_LINEAR)
                for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_CLAMP_TO_EDGE)
            }
            try {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, thumbFbo)
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, thumbTex, 0)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
                GLES20.glViewport(0, 0, w, h)
                if (second) bindVideoQuad(cam2TexId, cam2Matrix) else bindVideoQuad()
                GLES20.glUniform2f(uCrop, 1f, 1f)
                drawVideoQuad()
                val px = java.nio.ByteBuffer.allocateDirect(w * h * 4)
                GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
                val t = FloatArray(16 * 9)
                for (y in 0 until h) for (x in 0 until w) {
                    val i = (y * w + x) * 4
                    t[(y / 4) * 16 + x / 4] += (0.3f * (px.get(i).toInt() and 0xff) + 0.59f * (px.get(i + 1).toInt() and 0xff) + 0.11f * (px.get(i + 2).toInt() and 0xff)) / 16f
                }
                out = t
            } finally { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0) }
        }
        return out
    }

    /**
     * The rear camera like a rear-view mirror: who overtakes on the left is seen on the left. Idea and method (a flip
     * of the texture's matrix) are credited in NOTICE. Recordings aren't touched.
     */
    @Volatile private var rearMirror = true
    private val flipped = FloatArray(16)
    private val flipX = FloatArray(16).also { Matrix.setIdentityM(it, 0); Matrix.translateM(it, 0, 1f, 0f, 0f); Matrix.scaleM(it, 0, -1f, 1f, 1f) }
    fun setRearMirror(on: Boolean) { rearMirror = on }
    /** [matrix] as it is for the front camera, flipped left to right for the rear one. */
    private fun seen(side: Int, matrix: FloatArray): FloatArray {
        if (side != 1 || !rearMirror) return matrix
        Matrix.multiplyMM(flipped, 0, matrix, 0, flipX, 0)
        return flipped
    }

    private val clockFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ITALY)
    /** The time, top right: with the camera on the whole dash there is no other clock to look at. */
    private fun drawClock() {
        val v = visible(); val m = maxOf(8, canvasH / 40)
        val t = tag(clockFmt.format(java.util.Date()), canvasH) ?: return
        drawTex(t.tex, v[0] + v[2] - m - t.w, v[1] + m, t.w, t.h, blend = true, fromGl = false)
    }

    private fun bindVideoQuad(tex: Int = camTexId, matrix: FloatArray = camMatrix) {
        GLES20.glUseProgram(program)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPosition)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, matrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
    }

    private fun drawVideoQuad() {
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
    }

    /** Copy the camera's current picture into the texture of its side, slightly cropped to the shape of the pane. */
    private fun keepSide(side: Int = camSide, tex: Int = camTexId, matrix: FloatArray = camMatrix, fromW: Int = camW, fromH: Int = camH) {
        if (side < 0 || canvasW <= 0 || fromW <= 0 || fromH <= 0) return
        val v = visible()
        val w = (v[2] - PANE_GAP) / 2; val h = minOf(v[3], w * 16 / 25)
        try {
            if (sideFbo == 0) { val f = IntArray(1); GLES20.glGenFramebuffers(1, f, 0); sideFbo = f[0]; GLES20.glGenTextures(2, sideTex, 0); sideW = 0 }
            if (w != sideW || h != sideH) {
                for (t in sideTex) {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
                    GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
                    for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_LINEAR)
                    for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_CLAMP_TO_EDGE)
                }
                sideW = w; sideH = h; sideAt.fill(0L)
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sideFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, sideTex[side], 0)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glViewport(0, 0, w, h)
            bindVideoQuad(tex, seen(side, matrix))
            val src = fromW.toFloat() / fromH; val pane = w.toFloat() / h
            if (src > pane) GLES20.glUniform2f(uCrop, pane / src, 1f) else GLES20.glUniform2f(uCrop, 1f, src / pane)
            drawVideoQuad()
            sideAt[side] = android.os.SystemClock.uptimeMillis()
        } catch (e: Exception) { log("[CAM] pane copy failed: $e") } finally { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0) }
    }

    /** Draw a 2D texture into the box ([x],[y] from the top left of the dash). [flip] for textures filled by GL. */
    private fun drawTex(tex: Int, x: Int, y: Int, w: Int, h: Int, blend: Boolean, fromGl: Boolean) {
        ensureCardProg()
        GLES20.glViewport(x, canvasH - y - h, maxOf(1, w), maxOf(1, h))
        if (blend) { GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA) }
        GLES20.glUseProgram(cardProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        val q = if (fromGl) quad else cardQuad
        q.position(0)
        GLES20.glVertexAttribPointer(cardPos, 2, GLES20.GL_FLOAT, false, 16, q)
        GLES20.glEnableVertexAttribArray(cardPos)
        q.position(2)
        GLES20.glVertexAttribPointer(cardTc, 2, GLES20.GL_FLOAT, false, 16, q)
        GLES20.glEnableVertexAttribArray(cardTc)
        GLES20.glUniform1i(cardSampler, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(cardPos)
        GLES20.glDisableVertexAttribArray(cardTc)
        if (blend) GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun upload(bmp: Bitmap): Int {
        val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_LINEAR)
        for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        return ids[0]
    }

    /** A label over the picture; the last few texts stay in memory. */
    private fun drawTag(text: String, x: Int, y: Int, size: Int) {
        val t = tag(text, size) ?: return
        drawTex(t.tex, x, y, t.w, t.h, blend = true, fromGl = false)
    }

    private fun tag(text: String, size: Int): Tag? {
        val key = "$size|$text"
        val t = tags.remove(key) ?: (buildCameraLabel(text, size) ?: return null).let { b -> Tag(upload(b), b.width, b.height).also { b.recycle() } }
        tags[key] = t
        while (tags.size > 12) { val old = tags.keys.first(); tags.remove(old)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.tex), 0) } }
        return t
    }

    private var shadeTex = 0
    private fun shade(x: Int, y: Int, w: Int, h: Int) {
        if (shadeTex == 0) { val b = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888); b.eraseColor(0x73000000); shadeTex = upload(b); b.recycle() }
        drawTex(shadeTex, x, y, w, h, blend = true, fromGl = false)
    }

    private fun box(x: Int, y: Int, w: Int, h: Int, red: Float, green: Float, blue: Float) {
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(x, canvasH - y - h, w, h)
        GLES20.glClearColor(red, green, blue, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    /** Where Android Auto ends and the camera's column begins. */
    private fun splitX(): Int { val v = visible(); return v[0] + v[2] * SPLIT_PCT / 100 }

    /**
     * How much of its own picture, on the right, Android Auto has to leave empty so that its whole layout fits beside the
     * camera. Nothing is scaled: its picture stays where it is, at the same size, and is cut at the column. So if a version
     * of Android Auto ignored the request, the map would simply be covered there, as it was with the old corner box.
     */
    fun splitRightPx(): Int {
        var out = 0
        onGl {
            if (columnOn() && vpW > 0 && srcW > 0 && canvasW > 0) {
                val left = ((splitX() - vpX).toLong() * srcW / vpW).toInt().coerceIn(1, srcW)
                out = (srcW - left) and 1.inv()
            }
        }
        return out
    }

    /** Heights of the card's first line and of its reminder, for a column of 392. */
    private val PANEL_HEAD = 42f
    private val PANEL_FOOT = 25f

    /** Layout 1: the camera's column, to the right of the map. */
    private fun drawSplit() {
        camLastDrawMs = android.os.SystemClock.uptimeMillis(); camPending = false
        val v = visible(); val x0 = splitX(); val right = v[0] + v[2]
        box(x0, v[1], right - x0, v[3], 0.027f, 0.039f, 0.035f)
        val x = x0 + COL_GAP; val w = right - COL_GAP / 2 - x; val h = w * 9 / 16
        val headH = v[3] - h - 3 * COL_GAP
        val top = v[1] + COL_GAP
        val y = if (camInsetTop) top else top + headH + COL_GAP
        val live = camState == CAM_LIVE && camFresh()
        if (live) box(x - 3, y - 3, w + 6, h + 6, 0.77f, 0.94f, 0.23f) else box(x - 3, y - 3, w + 6, h + 6, 0.17f, 0.21f, 0.20f)
        box(x, y, w, h, 0.05f, 0.07f, 0.065f)
        if (camState == CAM_LIVE && camHas && camTexId != 0) {
            GLES20.glViewport(x, canvasH - y - h, w, h)
            bindVideoQuad(matrix = seen(camSide, camMatrix))
            GLES20.glUniform2f(uCrop, 1f, 1f)
            drawVideoQuad()
            if (!live) shade(x, y, w, h)
        }
        if (headH > 40) drawPanel(x, if (camInsetTop) y + h + COL_GAP else top, w, headH, camLabelReady ?: "",
            if (camState == CAM_SEARCH) 2 else if (live) 0 else 1)
    }

    private var fontBig: android.graphics.Typeface? = null
    private var fontText: android.graphics.Typeface? = null
    /** Fonts of the rest of the app, for the column's card (called once, any thread). */
    fun setFonts(big: android.graphics.Typeface?, text: android.graphics.Typeface?) { handler.post { fontBig = big; fontText = text } }

    /**
     * The card above the camera: a thin line that says which one it is and how it is doing ([state] 0 live, 1 connecting, 2
     * looking for it), the readings of «Il tuo quadro» and, small, the reminder.
     */
    private fun drawPanel(x: Int, y: Int, w: Int, h: Int, name: String, state: Int) {
        val key = "P|$w|$h|$name|$state"
        val t = tags.remove(key) ?: (try { buildPanel(w, h, name, state) } catch (e: Exception) { log("[CAM] panel failed: $e"); null } ?: return)
            .let { b -> Tag(upload(b), b.width, b.height).also { b.recycle() } }
        tags[key] = t
        while (tags.size > 12) { val old = tags.keys.first(); tags.remove(old)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.tex), 0) } }
        drawTex(t.tex, x, y, t.w, t.h, blend = true, fromGl = false)
        val k = w / 392f; val iw = w - 4; val ih = h - Math.round((PANEL_HEAD + PANEL_FOOT) * k)
        if (infoBuild == null || ih < 60 * k) { infoW = 0; return }
        if (iw != infoW || ih != infoH) { infoW = iw; infoH = ih; infoShown = null }
        if (infoShown == null || infoW != infoTexW || infoH != infoTexH) { if (paintInfo()) infoShown = try { infoSig?.invoke() } catch (_: Exception) { null } }
        if (infoTex != 0) drawTex(infoTex, x + 2, y + Math.round(PANEL_HEAD * k), iw, ih, blend = false, fromGl = false)
    }

    private fun buildPanel(w: Int, h: Int, name: String, state: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val k = w / 392f
        p.color = 0xFF121917.toInt(); c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), 18f, 18f, p)
        // the arrow: up is ahead, down is behind
        val r = 13f * k; val cx = 14f * k + r; val cy = 20f * k
        val rear = name.startsWith("P")
        p.color = if (state == 0) 0xFFC4F03B.toInt() else 0xFF2B3532.toInt(); c.drawCircle(cx, cy, r, p)
        p.color = if (state == 0) 0xFF0A0E0D.toInt() else 0xFF9AA8A3.toInt()
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = r * 0.24f; p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND
        val s = if (rear) -1f else 1f
        c.drawPath(android.graphics.Path().apply {
            moveTo(cx, cy + s * r * 0.5f); lineTo(cx, cy - s * r * 0.5f)
            moveTo(cx - r * 0.42f, cy - s * r * 0.08f); lineTo(cx, cy - s * r * 0.5f); lineTo(cx + r * 0.42f, cy - s * r * 0.08f)
        }, p)
        p.style = android.graphics.Paint.Style.FILL
        p.typeface = fontBig ?: android.graphics.Typeface.DEFAULT_BOLD; p.textSize = 27f * k; p.color = 0xFFF3F7F5.toInt()
        c.drawText(name, cx + r + 9f * k, cy + 9.4f * k, p)
        val nameEnd = cx + r + 9f * k + p.measureText(name)
        val dot = when (state) { 0 -> 0xFF4ADE80.toInt(); 1 -> 0xFFFFC24B.toInt(); else -> 0xFFFF6B5E.toInt() }
        val line = when (state) { 0 -> "In diretta"; 1 -> "Collego la dashcam"; else -> "Non risponde, la cerco" }
        p.typeface = fontText ?: android.graphics.Typeface.DEFAULT_BOLD; p.textSize = 14.5f * k; p.textAlign = android.graphics.Paint.Align.RIGHT
        val edge = w - 14f * k; val room = edge - nameEnd - 30f * k
        p.measureText(line).let { if (it > room) p.textSize = p.textSize * room / it }
        p.color = 0xFFB9C6C1.toInt(); c.drawText(line, edge, cy + 5.4f * k, p)
        p.color = dot; c.drawCircle(edge - p.measureText(line) - 10f * k, cy, 4.2f * k, p)
        p.color = 0xFF26302D.toInt(); c.drawRect(14f * k, (PANEL_HEAD - 2) * k, edge, (PANEL_HEAD - 2) * k + 1.5f, p)
        p.textAlign = android.graphics.Paint.Align.CENTER; p.textSize = 13.5f * k; p.color = 0xFFFFC24B.toInt()
        c.drawText("Guardala solo a scooter fermo", w / 2f, h - 8.5f * k, p)
        return b
    }

    /** Layout 2: front on the left, rear on the right. The one waiting for its turn is dimmed and says how old it is. */
    private fun drawBoth() {
        val now = android.os.SystemClock.uptimeMillis()
        camLastDrawMs = now; camPending = false
        val v = visible()
        val w = (v[2] - PANE_GAP) / 2; val h = minOf(v[3], w * 16 / 25)
        val y = v[1] + (v[3] - h) / 2
        for (k in 0..1) {
            val x = v[0] + k * (w + PANE_GAP)
            box(x, y, w, h, 0.05f, 0.07f, 0.06f)
            val name = if (k == 0) "ANTERIORE" else "POSTERIORE"
            if (sideAt[k] == 0L || sideW == 0) { drawTag(if (DvrBoth.trying) "$name · prova in corso" else "$name · collego…", x + 10, y + 10, canvasH * 4 / 5); continue }
            drawTex(sideTex[k], x, y, w, h, blend = false, fromGl = true)
            val age = now - sideAt[k]
            if ((k == camSide || (k == 1 && cam2Shown)) && age < 1200) { box(x, y + h - 4, w, 4, 0.77f, 0.94f, 0.23f); drawTag(name, x + 10, y + 10, canvasH * 4 / 5) }
            else { shade(x, y, w, h); drawTag("$name · ${maxOf(1L, age / 1000)} s fa", x + 10, y + 10, canvasH * 4 / 5) }
        }
        drawClock()
    }

    /** The camera frame (or black while it connects), aspect-fit into ([rx],[ry],[rw],[rh]) of the current target. */
    private fun drawCamera(rx: Int, ry: Int, rw: Int, rh: Int) {
        camLastDrawMs = android.os.SystemClock.uptimeMillis()
        camPending = false
        drawCameraVideo(rx, ry, rw, rh)
        if (camHas && !camFresh() && rw == visible()[2]) shade(rx, canvasH - ry - rh, rw, rh)
        drawCameraLabel(rx, ry, rw, rh)
        if (rw == visible()[2]) drawClock()
    }

    private fun drawCameraVideo(rx: Int, ry: Int, rw: Int, rh: Int) {
        if (!camHas || camTexId == 0 || camW <= 0 || camH <= 0 || rw <= 0 || rh <= 0) return
        val srcAspect = camW.toFloat() / camH
        val boxAspect = rw.toFloat() / rh
        val dw: Int; val dh: Int
        if (srcAspect < boxAspect) { dh = rh; dw = Math.round(rh * srcAspect) } else { dw = rw; dh = Math.round(rw / srcAspect) }
        GLES20.glViewport(rx + (rw - dw) / 2, ry + (rh - dh) / 2, dw, dh)
        GLES20.glUseProgram(program)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPosition)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, seen(camSide, camMatrix), 0)
        GLES20.glUniform2f(uCrop, 1f, 1f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTexId)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
    }

    /** The corner label, top-left of the usable area, scaled from bike-canvas pixels into ([rx],[ry],[rw],[rh]). */
    private fun drawCameraLabel(rx: Int, ry: Int, rw: Int, rh: Int) {
        val text = (if (camFresh()) camLabelReady else camLabelConnecting) ?: return
        if (canvasW <= 0 || canvasH <= 0 || rw <= 0 || rh <= 0) return
        ensureCardProg()
        if (camLabelTex == 0) { val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); camLabelTex = ids[0] }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, camLabelTex)
        if (text != camLabelShown || camLabelForH != canvasH) {
            val bmp = buildCameraLabel(text, canvasH) ?: return
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            camLabelBmpW = bmp.width; camLabelBmpH = bmp.height
            bmp.recycle()
            camLabelShown = text; camLabelForH = canvasH
        }
        val margin = maxOf(8, canvasH / 40)
        val left = (if (areaWpx > 0) areaX else 0) + margin
        val top = (if (areaHpx > 0) areaY else 0) + margin
        val glY = canvasH - top - camLabelBmpH
        val sx = rw.toFloat() / canvasW
        val sy = rh.toFloat() / canvasH
        GLES20.glViewport(rx + (left * sx).toInt(), ry + (glY * sy).toInt(), maxOf(1, (camLabelBmpW * sx).toInt()), maxOf(1, (camLabelBmpH * sy).toInt()))
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)   // Bitmap pixels are premultiplied
        GLES20.glUseProgram(cardProg)
        cardQuad.position(0)
        GLES20.glVertexAttribPointer(cardPos, 2, GLES20.GL_FLOAT, false, 16, cardQuad)
        GLES20.glEnableVertexAttribArray(cardPos)
        cardQuad.position(2)
        GLES20.glVertexAttribPointer(cardTc, 2, GLES20.GL_FLOAT, false, 16, cardQuad)
        GLES20.glEnableVertexAttribArray(cardTc)
        GLES20.glUniform1i(cardSampler, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(cardPos)
        GLES20.glDisableVertexAttribArray(cardTc)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    /** White bold text on a translucent dark pill, sized for a bike canvas [canvasH] pixels tall. */
    private fun buildCameraLabel(text: String, canvasH: Int): Bitmap? {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = maxOf(14f, canvasH * 0.055f)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val padX = paint.textSize * 0.6f
        val padY = paint.textSize * 0.35f
        val fm = paint.fontMetrics
        val w = (paint.measureText(text) + 2 * padX).toInt().coerceIn(1, 4096)
        val h = (fm.descent - fm.ascent + 2 * padY).toInt().coerceIn(1, 1024)
        return try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xA0000000.toInt() }
            c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), h / 2f, h / 2f, bg)
            c.drawText(text, padX, padY - fm.ascent, paint)
            bmp
        } catch (e: Exception) { log("[CAM] label failed: $e"); null }
    }

    /** Turn the live layer on ([build] runs on the GL thread each tick) or off (null: back to Android Auto). */
    fun setLiveLayer(build: ((Int, Int) -> Bitmap?)?, sig: (() -> Any?)? = null, window: (() -> Boolean)? = null) {
        handler.post {
            aaWindow = window ?: { false }
            windowCached = try { window?.invoke() ?: false } catch (_: Exception) { false }
            handler.removeCallbacks(liveTick)
            liveSig = sig
            liveForce = true
            liveBuild = build
            if (build != null) {
                log("[DASHBOARD] live layer on (${1000 / LIVE_TICK_MS} fps)")
                liveTick.run()
            } else {
                log("[DASHBOARD] live layer off — back to Android Auto")
                cardKeep = false
                if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame()
            }
        }
    }

    private val liveTick = object : Runnable {
        override fun run() {
            val build = liveBuild ?: return
            windowCached = try { aaWindow() } catch (_: Exception) { false }
            if (!linkIdle && canvasW > 0 && canvasH > 0 && windowSurface != EGL14.EGL_NO_SURFACE &&
                cardUntil <= android.os.SystemClock.uptimeMillis()) {
                // The dashboard fills the whole bike canvas: rider margins are for Android Auto, and
                // the area outside them would otherwise stay black (a bar on top on the 125X).
                val now = android.os.SystemClock.uptimeMillis()
                val sig = try { liveSig?.invoke()?.let { listOf(it, canvasW, canvasH) } } catch (_: Exception) { null }
                if (LiveRedraw.shouldDraw(sig, lastLiveSig, now - lastLiveDrawMs, liveForce, LIVE_FORCE_MS)) {
                    val bmp = try { build(canvasW, canvasH) } catch (e: Exception) { log("[DASHBOARD] draw failed: $e"); null }
                    if (bmp != null) {
                        cardPending = bmp; cardKeep = true; cardFullCanvas = true; drawFrame()
                        lastLiveSig = sig; lastLiveDrawMs = now; liveForce = false
                    }
                }
            }
            handler.postDelayed(this, LIVE_TICK_MS)
        }
    }

    /** Show a card on the dash for [ms]. [build] gets the usable area size and runs on the GL thread. */
    fun showCard(ms: Long, build: (Int, Int) -> Bitmap?) {
        handler.post {
            if (canvasW == 0 || canvasH == 0 || windowSurface == EGL14.EGL_NO_SURFACE) {
                log("[CARD] dash output not ready — card skipped"); return@post
            }
            val w = if (areaWpx > 0) areaWpx else canvasW
            val h = if (areaHpx > 0) areaHpx else canvasH
            val bmp = try { build(w, h) } catch (e: Exception) { log("[CARD] build failed: $e"); null } ?: return@post
            cardPending = bmp
            cardKeep = false
            cardFullCanvas = false
            val until = android.os.SystemClock.uptimeMillis() + ms
            cardUntil = until
            log("[CARD] showing ${w}x$h card for ${ms} ms")
            drawFrame()
            handler.postDelayed({
                if (cardUntil == until) { cardUntil = 0L; liveForce = true; log("[CARD] done — back to Android Auto"); drawFrame() }
            }, ms + 30)
        }
    }

    /**
     * A card that moves: [frame] gets the usable area and the milliseconds since the start, on the GL thread, and gives back a
     * bitmap of its own that is used again (null: this moment as the one before). About 20 pictures a second, what the dash takes.
     */
    fun showMovingCard(ms: Long, frame: (Int, Int, Long) -> Bitmap?, done: () -> Unit = {}) {
        handler.post {
            if (canvasW == 0 || canvasH == 0 || windowSurface == EGL14.EGL_NO_SURFACE) { log("[CARD] dash output not ready — animation skipped"); done(); return@post }
            val w = if (areaWpx > 0) areaWpx else canvasW
            val h = if (areaHpx > 0) areaHpx else canvasH
            val t0 = android.os.SystemClock.uptimeMillis(); val until = t0 + ms
            var n = 0
            cardUntil = until
            log("[CARD] moving ${w}x$h card for $ms ms")
            object : Runnable {
                override fun run() {
                    if (cardUntil != until) { done(); return }          // another card has taken its place
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now >= until || windowSurface == EGL14.EGL_NO_SURFACE) {
                        cardUntil = 0L; cardKeep = false; cardPending = null; liveForce = true
                        log("[CARD] done, $n pictures — back to Android Auto"); done()
                        if (windowSurface != EGL14.EGL_NO_SURFACE) drawFrame()
                        return
                    }
                    val bmp = try { frame(w, h, now - t0) } catch (e: Exception) { log("[CARD] animation failed: $e"); cardUntil = 0L; done(); return }
                    if (bmp != null) { cardPending = bmp; cardKeep = true; cardFullCanvas = false; n++; drawFrame() }
                    handler.postDelayed(this, maxOf(5L, 50L - (android.os.SystemClock.uptimeMillis() - now)))
                }
            }.run()
        }
    }

    /** The bitmap shader + the card texture (cards, live dashboard, camera label). GL thread. */
    private fun ensureCardProg() {
        if (cardProg == 0) {
            cardProg = linkProgram(
                "attribute vec4 aPos; attribute vec2 aTc; varying vec2 vTc; void main(){ gl_Position=aPos; vTc=aTc; }",
                "precision mediump float; varying vec2 vTc; uniform sampler2D sTex; void main(){ gl_FragColor=texture2D(sTex,vTc); }",
            )
            cardPos = GLES20.glGetAttribLocation(cardProg, "aPos")
            cardTc = GLES20.glGetAttribLocation(cardProg, "aTc")
            cardSampler = GLES20.glGetUniformLocation(cardProg, "sTex")
            val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); cardTex = ids[0]
        }
    }

    /** Draws the card / live dashboard bitmap into the rect ([rx],[ry],[rw],[rh]) of the current target
     *  (GL pixels, bottom-left origin). The bike canvas is (0,0,canvasW,canvasH); the phone preview
     *  mirrors the same picture scaled into its own rect. */
    private fun drawCard(rx: Int, ry: Int, rw: Int, rh: Int) {
        ensureCardProg()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cardTex)
        cardPending?.let { b ->
            cardPending = null
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
            if (!cardKeep) b.recycle()
        }
        val inArea = areaWpx > 0 && !cardFullCanvas
        val w = if (inArea) areaWpx else canvasW
        val h = if (inArea) areaHpx else canvasH
        val x = if (inArea) areaX else 0
        val y = if (inArea) canvasH - areaY - areaHpx else 0
        val sx = rw.toFloat() / canvasW
        val sy = rh.toFloat() / canvasH
        GLES20.glViewport(rx + (x * sx).toInt(), ry + (y * sy).toInt(), maxOf(1, (w * sx).toInt()), maxOf(1, (h * sy).toInt()))
        GLES20.glUseProgram(cardProg)
        cardQuad.position(0)
        GLES20.glVertexAttribPointer(cardPos, 2, GLES20.GL_FLOAT, false, 16, cardQuad)
        GLES20.glEnableVertexAttribArray(cardPos)
        cardQuad.position(2)
        GLES20.glVertexAttribPointer(cardTc, 2, GLES20.GL_FLOAT, false, 16, cardQuad)
        GLES20.glEnableVertexAttribArray(cardTc)
        GLES20.glUniform1i(cardSampler, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(cardPos)
        GLES20.glDisableVertexAttribArray(cardTc)
    }

    // Frame pacing (battery): the compositor throttles live AA frames to [minFrameIntervalMs] (set
    // from the user's PowerMode) so we don't GPU-composite + hardware-encode + Wi-Fi-transmit more
    // often than needed. A frame that arrives too soon is coalesced (its texture is still latched)
    // and flushed by the keep-alive tick, so no motion is lost — we just cap the rate.
    @Volatile private var hasContent = false
    @Volatile private var pendingFrame = false
    private var lastDrawMs = 0L
    @Volatile private var minFrameIntervalMs = 42L  // default 24 fps; overridden by setFrameCap()
    // A2 · the dash isn't pulling (link dropped): hold the encoder input at ~1 fps until it is back.
    @Volatile private var linkIdle = false
    private fun frameInterval(): Long = if (linkIdle) 1_000L else minFrameIntervalMs

    fun setLinkIdle(idle: Boolean) {
        if (linkIdle == idle) return
        linkIdle = idle
        log("[COMPOSITOR] ${if (idle) "link idle — encoder input held at 1 fps" else "link back — frame cap ${1000 / minFrameIntervalMs}fps"}")
    }

    // Keep-alive cadence. The tick is fast enough to promptly flush a coalesced trailing frame after
    // motion stops; the idle re-draw is deliberately slow — the bike only needs a frame every ~9s
    // (CLIENT_INFO socketTimeoutPeriodWifi) to stay connected, so re-encoding a *static* screen more
    // than ~twice a second is wasted heat. This is the big idle-power win over the old 15fps floor.
    private val KEEPALIVE_TICK_MS = 150L
    /** Space between the two cameras, in dash pixels. */
    private val PANE_GAP = 10
    private val COL_GAP = 10
    /** Share of the dash that stays with Android Auto when the camera is beside it (percent). */
    private val SPLIT_PCT = 60
    private val IDLE_REDRAW_MS = 2000L

    // Full-screen quad (triangle strip): pos.xy + tex.uv interleaved.
    private val quad: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f,
            ))
            position(0)
        }

    /**
     * @param bufferW/bufferH when >0, size the SurfaceTexture for that capture buffer (mirror /
     *   single-app MediaProjection). When both are 0, use the active AA video spec + match-aspect
     *   crop (Android Auto path).
     */
    fun start(bufferW: Int = 0, bufferH: Int = 0) {
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                initEgl()
                initGl()
                val mirrorBuf = bufferW > 0 && bufferH > 0
                if (mirrorBuf) {
                    bufW = bufferW; bufH = bufferH
                    cropU = 1f; cropV = 1f
                } else {
                    val spec = BikeProfileHolder.aaVideo
                    bufW = spec.width; bufH = spec.height
                    // Match-aspect margins are known before AA starts, so the in-app Dash view preview is
                    // aspect-correct immediately (even before the bike connects / sets the bike canvas).
                    val m = BikeProfileHolder.aaContentMargins
                    cropU = ((spec.width - m.marginW).toFloat() / spec.width).coerceIn(0.05f, 1f)
                    cropV = ((spec.height - m.marginH).toFloat() / spec.height).coerceIn(0.05f, 1f)
                }
                surfaceTexture = SurfaceTexture(textureId)
                surfaceTexture.setDefaultBufferSize(bufW, bufH)
                surfaceTexture.setOnFrameAvailableListener({ handler.post { onFrame() } }, handler)
                inputSurface = Surface(surfaceTexture)
                handler.postDelayed(keepAlive, KEEPALIVE_TICK_MS)
                val kind = if (mirrorBuf) "mirror capture" else "AA decoder"
                log("[COMPOSITOR] ready (buffer size ${bufW}x${bufH}) — $kind input surface up (no output canvas yet)")
            } catch (e: Exception) {
                log("[COMPOSITOR] init failed: $e")
            } finally {
                latch.countDown()
            }
        }
        latch.await()
    }

    /** Mirror / single-app capture: captured content resized — update the SurfaceTexture + fit math. */
    fun updateCaptureSize(w: Int, h: Int) {
        val cw = w.coerceAtLeast(2)
        val ch = h.coerceAtLeast(2)
        handler.post {
            try {
                bufW = cw; bufH = ch
                if (::surfaceTexture.isInitialized) surfaceTexture.setDefaultBufferSize(cw, ch)
                if (canvasW > 0 && canvasH > 0) {
                    srcW = cw; srcH = ch
                    computeViewport()
                    log("[COMPOSITOR] capture size → ${cw}x$ch → draw rect=${vpW}x$vpH @($vpX,$vpY)")
                    if (hasContent) drawFrame()
                }
            } catch (e: Exception) {
                log("[COMPOSITOR] updateCaptureSize failed: $e")
            }
        }
    }

    /** Point the compositor at the encoder's input surface, sized to the bike canvas. */
    fun setOutput(encoderSurface: Surface, cw: Int, ch: Int, sw: Int, sh: Int, fit: ScreenFit) {
        handler.post {
            try {
                if (windowSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, windowSurface)
                    windowSurface = EGL14.EGL_NO_SURFACE
                }
                val attrs = intArrayOf(EGL14.EGL_NONE)
                windowSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, encoderSurface, attrs, 0)
                canvasW = cw; canvasH = ch; srcW = sw; srcH = sh; fitMode = fit
                computeViewport()
                log("[COMPOSITOR] output set canvas=${cw}x$ch src=${sw}x$sh fit=$fit → draw rect=${vpW}x$vpH @($vpX,$vpY)")
            } catch (e: Exception) {
                log("[COMPOSITOR] setOutput failed: $e")
            }
        }
    }

    /**
     * Attach an in-app phone preview surface (from [dev.zanderp.opencfmoto.HudViewActivity]'s
     * SurfaceView). The decoded AA frame is drawn aspect-fit into it. Forces one immediate redraw so
     * the preview shows the current (possibly static) frame right away instead of waiting for motion.
     */
    fun setPreview(surface: Surface, w: Int, h: Int) {
        handler.post {
            try {
                if (previewSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                    EGL14.eglDestroySurface(eglDisplay, previewSurface)
                    previewSurface = EGL14.EGL_NO_SURFACE
                }
                previewSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0,
                )
                previewW = w; previewH = h
                computePreviewRect()
                log("[COMPOSITOR] preview attached ${w}x$h → draw rect=${ppW}x$ppH @($ppX,$ppY)")
                if (hasContent) drawFrame()
            } catch (e: Exception) {
                log("[COMPOSITOR] setPreview failed: $e")
            }
        }
    }

    /** The preview SurfaceView changed size (rotation / layout). Recompute the fit rect. */
    fun updatePreviewSize(w: Int, h: Int) {
        handler.post {
            previewW = w; previewH = h
            computePreviewRect()
            if (hasContent && previewSurface != EGL14.EGL_NO_SURFACE) drawFrame()
        }
    }

    /** Detach the phone preview. Blocks until the GL thread has destroyed the EGL surface, so the
     *  caller (surfaceDestroyed) can safely let Android release the underlying Surface afterwards. */
    fun clearPreview() {
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                if (previewSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                    EGL14.eglDestroySurface(eglDisplay, previewSurface)
                }
            } catch (_: Exception) {
            } finally {
                previewSurface = EGL14.EGL_NO_SURFACE
                previewW = 0; previewH = 0
                previewMirror = false
                latch.countDown()
            }
        }
        try { latch.await(1, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
    }

    /**
     * Aspect-fit the AA source into the preview surface ([previewW]x[previewH]). Uses the *usable*
     * area (coded frame minus match-aspect margins, i.e. scaled by [cropU]/[cropV]) so the in-app
     * Dash view matches what the compositor actually samples and isn't stretched.
     */
    private fun computePreviewRect() {
        if (previewW == 0 || previewH == 0 || bufW == 0 || bufH == 0) return
        val srcAspect = (bufW * cropU) / (bufH * cropV)
        val viewAspect = previewW.toFloat() / previewH
        if (srcAspect < viewAspect) {           // source narrower → fit height, bars left/right
            ppH = previewH; ppW = Math.round(previewH * srcAspect)
        } else {                                // source wider → fit width, bars top/bottom
            ppW = previewW; ppH = Math.round(previewW / srcAspect)
        }
        ppX = (previewW - ppW) / 2
        ppY = (previewH - ppH) / 2
    }

    /**
     * Inverse of the letterbox: map a point in the bike canvas (the surface whose size we reported to
     * the bike, [canvasW]x[canvasH]) to Android Auto source coordinates ([srcW]x[srcH]). Returns null
     * if the point falls in a black bar (outside the drawn AA rect).
     *
     * Note: a prior experiment added a coded-buffer center offset (buf−src)/2 for match-aspect
     * panels; that broke NK Adv touch (~+Y) even with Match off. Keep the v2.0.6 linear map until
     * FILL+margins gets a dedicated, gated fix.
     */
    fun mapCanvasToSource(cx: Int, cy: Int): Pair<Int, Int>? {
        if (vpW == 0 || vpH == 0 || srcW == 0 || srcH == 0) return null
        if (camCovers()) return null
        if (liveBuild != null && cardUntil <= android.os.SystemClock.uptimeMillis()) {
            // Custom dashboard on the dash: only a touch inside the Android Auto window goes to Android Auto.
            if (!windowOn() || canvasW <= 0 || canvasH <= 0) return null
            val place = windowPlacement(AaWindowLayout.active(canvasW, canvasH))
            return AaWindowLayout.windowToSource(place, srcW, srcH, cx, cy)
        }
        val rx = cx - vpX
        val ry = cy - vpY
        if (rx < 0 || ry < 0 || rx >= vpW || ry >= vpH) return null
        val sx = (rx.toLong() * srcW / vpW).toInt().coerceIn(0, srcW - 1)
        val sy = (ry.toLong() * srcH / vpH).toInt().coerceIn(0, srcH - 1)
        return sx to sy
    }

    /**
     * Derive the draw rectangle from the current [fitMode]. All three modes centre the rect, so the
     * inverse map in [mapCanvasToSource] stays a single linear transform regardless of mode:
     *  - [ScreenFit.FIT]     shrink to fully contain src (letterbox; rect ≤ canvas, black bars).
     *  - [ScreenFit.FILL]    grow to fully cover the canvas (rect ≥ canvas; edges clipped by GL).
     *  - [ScreenFit.STRETCH] rect = canvas exactly (ignores aspect).
     */
    private fun computeViewport() {
        if (canvasW == 0 || canvasH == 0 || srcW == 0 || srcH == 0) return
        // Inset by rider/profile screen margins so chrome (e.g. 800NK pull-down) stays black.
        val mT = ScreenMargins.top.coerceIn(0, canvasH)
        val mB = ScreenMargins.bottom.coerceIn(0, canvasH - mT)
        val mL = ScreenMargins.left.coerceIn(0, canvasW)
        val mR = ScreenMargins.right.coerceIn(0, canvasW - mL)
        val areaW = (canvasW - mL - mR).coerceAtLeast(1)
        val areaH = (canvasH - mT - mB).coerceAtLeast(1)
        val srcAspect = srcW.toFloat() / srcH
        val areaAspect = areaW.toFloat() / areaH
        when (fitMode) {
            ScreenFit.STRETCH -> {
                vpW = areaW; vpH = areaH
            }
            ScreenFit.FIT -> {
                if (srcAspect < areaAspect) {
                    vpH = areaH; vpW = Math.round(areaH * srcAspect)
                } else {
                    vpW = areaW; vpH = Math.round(areaW / srcAspect)
                }
            }
            ScreenFit.FILL -> {
                if (srcAspect < areaAspect) {
                    vpW = areaW; vpH = Math.round(areaW / srcAspect)
                } else {
                    vpH = areaH; vpW = Math.round(areaH * srcAspect)
                }
            }
        }
        vpX = mL + (areaW - vpW) / 2
        vpY = mT + (areaH - vpH) / 2
        areaX = mL; areaY = mT; areaWpx = areaW; areaHpx = areaH
    }

    /** Live from the "Fit to dash" screen: change [ScreenFit] without reconnecting. */
    fun setFit(fit: ScreenFit) {
        handler.post {
            fitMode = fit
            computeViewport()
            if (hasContent) drawFrame()
            log("[COMPOSITOR] fit → $fit (live) draw rect=${vpW}x$vpH @($vpX,$vpY)")
        }
    }

    /** Show / hide the yellow calibration frame on the dash. */
    fun setCalibration(on: Boolean) {
        handler.post {
            calibrating = on
            if (hasContent) drawFrame()
        }
    }

    /** GL (bottom-left origin) frame around the usable area, drawn with scissored clears. */
    private fun drawCalibrationFrame() {
        if (canvasW == 0 || canvasH == 0 || areaWpx <= 0 || areaHpx <= 0) return
        val t = 4
        val x = areaX
        val y = canvasH - areaY - areaHpx
        val w = areaWpx
        val h = areaHpx
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(1f, 0.82f, 0.1f, 1f)
        fun bar(bx: Int, by: Int, bw: Int, bh: Int) {
            if (bw <= 0 || bh <= 0) return
            GLES20.glScissor(bx, by, bw, bh)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }
        bar(x, y + h - t, w, t)          // top
        bar(x, y, w, t)                  // bottom
        bar(x, y, t, h)                  // left
        bar(x + w - t, y, t, h)          // right
        // Arrow-ish tabs at each edge's midpoint so a partly hidden edge is still obvious.
        val tab = 24
        bar(x + w / 2 - tab, y + h - t - 10, tab * 2, 10)
        bar(x + w / 2 - tab, y + t, tab * 2, 10)
        bar(x + t, y + h / 2 - tab, 10, tab * 2)
        bar(x + w - t - 10, y + h / 2 - tab, 10, tab * 2)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    /**
     * Sample only [cu]x[cv] (fractions) of the coded AA frame — the usable content area when
     * match-panel-aspect margins are advertised. Crop is **centered** (see `uCrop` shader).
     * 1,1 = whole frame (default).
     */
    fun setSourceCrop(cu: Float, cv: Float) {
        handler.post {
            cropU = cu.coerceIn(0.05f, 1f)
            cropV = cv.coerceIn(0.05f, 1f)
            computePreviewRect()
            if (hasContent) drawFrame()
        }
    }

    /** Re-apply [ScreenMargins] after the rider changes them mid-session. */
    fun refreshMargins() {
        handler.post {
            computeViewport()
            if (hasContent) drawFrame()
            if (ScreenMargins.any) {
                log("[COMPOSITOR] screen margins: ${ScreenMargins.summary()}")
            }
        }
    }

    /**
     * The dash is waiting on a frame request and nothing new arrived (static screen, or a single-app
     * mirror whose app is not redrawing): paint the last picture again right now instead of waiting for
     * the 2 s keep-alive. The encoder turns an unchanged picture into a tiny P-frame.
     */
    fun redrawNow() {
        handler.post {
            if (hasContent && (windowSurface != EGL14.EGL_NO_SURFACE || previewSurface != EGL14.EGL_NO_SURFACE)) drawFrame()
        }
    }

    /** Set the live-frame cap (frames/sec) from the user's [dev.zanderp.opencfmoto.PowerMode]. */
    fun setFrameCap(fps: Int) {
        val clamped = fps.coerceIn(10, 60)
        minFrameIntervalMs = (1000L / clamped)
        log("[COMPOSITOR] frame cap → ${clamped}fps (min ${minFrameIntervalMs}ms/frame)")
    }

    private fun onFrame() {
        try {
            surfaceTexture.updateTexImage()
        } catch (e: Exception) {
            return
        }
        hasContent = true
        if (camCovers()) return   // camera layer on the dash: Android Auto keeps decoding behind it
        if (sceneOn() && scene?.covers == true && previewSurface == EGL14.EGL_NO_SURFACE && cardUntil <= android.os.SystemClock.uptimeMillis()) return   // «Solo strumenti»: the map isn't seen
        // Custom dashboard on the dash: the frame stays latched (decoder keeps flowing) but isn't drawn,
        // unless the dashboard has an Android Auto window (then it is drawn at the usual frame cap).
        if (liveBuild != null && cardUntil <= android.os.SystemClock.uptimeMillis() && !windowOn()) return
        // Throttle live frames to the power-mode cap. A too-soon frame is kept (texture already
        // latched above) and drawn by the keep-alive tick, so we cap the rate without losing motion.
        val idleMs = android.os.SystemClock.uptimeMillis() - lastDrawMs
        if (idleMs >= frameInterval()) drawFrame() else pendingFrame = true
    }

    /**
     * Re-emit the last decoded frame to the encoder if the Android Auto decoder has gone quiet, so the
     * bike keeps receiving video and never hits its media-socket timeout (CLIENT_INFO
     * socketTimeoutPeriodWifi, ~9s). AA legitimately pauses video during UI transitions (opening the
     * app launcher, an incoming call) and while the decoder restarts/recovers — without this the
     * encoder starves, the bike disconnects, and the whole projection drops (looks like a crash).
     * The dash instead shows a frozen last frame until live video resumes. Runs on the GL thread.
     */
    private val keepAlive = object : Runnable {
        override fun run() {
            if ((hasContent || camOn) && (windowSurface != EGL14.EGL_NO_SURFACE || previewSurface != EGL14.EGL_NO_SURFACE)) {
                val idleMs = android.os.SystemClock.uptimeMillis() - lastDrawMs
                if ((pendingFrame || (camOn && camPending)) && idleMs >= frameInterval()) {
                    // Flush the last coalesced live frame so motion doesn't stall at the cap.
                    drawFrame()
                } else if (idleMs >= IDLE_REDRAW_MS) {
                    // Static screen: a rare re-emit purely to hold the bike's media socket open.
                    drawFrame()
                }
            }
            handler.postDelayed(this, KEEPALIVE_TICK_MS)
        }
    }

    /**
     * Draw the current SurfaceTexture content (last decoded frame) into whichever targets exist: the
     * bike encoder ([windowSurface]) and/or the in-app phone preview ([previewSurface]). Each is
     * letterboxed into its own viewport.
     */
    private fun drawFrame() {
        if (windowSurface == EGL14.EGL_NO_SURFACE && previewSurface == EGL14.EGL_NO_SURFACE) return
        surfaceTexture.getTransformMatrix(texMatrix)
        // vpY is measured from the top (touch mapping); GL viewports are from the bottom. Same
        // result for symmetric margins, but a top-only inset used to land at the bottom.
        if (windowSurface != EGL14.EGL_NO_SURFACE) renderTo(windowSurface, vpX, canvasH - vpY - vpH, vpW, vpH)
        if (previewSurface != EGL14.EGL_NO_SURFACE) renderTo(previewSurface, ppX, ppY, ppW, ppH)
        lastDrawMs = android.os.SystemClock.uptimeMillis()
        pendingFrame = false
    }

    /** Render the latched frame into [target], letterboxed to viewport ([vx],[vy],[vw],[vh]). */
    private fun renderTo(target: EGLSurface, vx: Int, vy: Int, vw: Int, vh: Int) {
        EGL14.eglMakeCurrent(eglDisplay, target, target, eglContext)

        // Black background (the letterbox bars).
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // 3.0-voge-cam · camera layer: replaces Android Auto / the dashboard on the dash and in the preview.
        if (camCovers() && cardUntil <= android.os.SystemClock.uptimeMillis()) {
            if (target === windowSurface) {
                if (camLayout == 2) drawBoth()
                else { val v = visible(); drawCamera(v[0], canvasH - v[1] - v[3], v[2], v[3]) }
            } else {
                val r = if (canvasW > 0 && canvasH > 0) AaWindowLayout.fit(AaWindowLayout.Box(0, 0, previewW, previewH), canvasW, canvasH)
                    else AaWindowLayout.Box(0, 0, previewW, previewH)
                previewMirror = true
                drawCamera(r.x, previewH - r.y - r.h, r.w, r.h)
            }
            EGLExt.eglPresentationTimeANDROID(eglDisplay, target, System.nanoTime())
            EGL14.eglSwapBuffers(eglDisplay, target)
            return
        }

        // Welcome / goodbye card: replaces the AA frame on the bike output while it lasts.
        if (target === windowSurface && (cardUntil > android.os.SystemClock.uptimeMillis() || liveBuild != null)) {
            drawCard(0, 0, canvasW, canvasH)
            if (cardUntil <= android.os.SystemClock.uptimeMillis() && liveBuild != null && hasContent && windowOn()) drawAaWindow(0, 0, canvasW, canvasH)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, target, System.nanoTime())
            EGL14.eglSwapBuffers(eglDisplay, target)
            return
        }

        // 2.6 · the phone preview mirrors what the dash shows (dashboard, AA window, welcome cards) instead of
        // raw Android Auto. Same bitmap/texture, scaled into the canvas-aspect rect of the preview.
        if (target === previewSurface) {
            val now = android.os.SystemClock.uptimeMillis()
            val mirror = previewW > 0 && previewH > 0 && canvasW > 0 && canvasH > 0 && cardTex != 0 && cardProg != 0 &&
                (cardUntil > now || liveBuild != null)
            previewMirror = mirror
            if (mirror) {
                val r = AaWindowLayout.fit(AaWindowLayout.Box(0, 0, previewW, previewH), canvasW, canvasH)
                val ry = previewH - r.y - r.h
                drawCard(r.x, ry, r.w, r.h)
                if (cardUntil <= now && liveBuild != null && hasContent && windowOn()) drawAaWindow(r.x, ry, r.w, r.h)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, target, System.nanoTime())
                EGL14.eglSwapBuffers(eglDisplay, target)
                return
            }
        }

        // FILL may compute a viewport taller/wider than the canvas (center-crop). Scissor so we
        // never paint outside the bike encoder surface.
        val split = target === windowSurface && columnOn()
        val clipW = if (split) splitX() else if (target === windowSurface) canvasW else previewW
        val clipH = if (target === windowSurface) canvasH else previewH
        if (clipW > 0 && clipH > 0) {
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            GLES20.glScissor(0, 0, clipW, clipH)
        }

        GLES20.glViewport(vx, vy, vw, vh)
        GLES20.glUseProgram(program)

        quad.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPosition)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTexCoord)

        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uCrop, cropU, cropV)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        if (split) { if (splitOn()) drawSplit() else drawPanelColumn() } else if (target === windowSurface && sceneOn()) drawScene()
        if (calibrating && target === windowSurface) drawCalibrationFrame()

        // Monotonic presentation time so repeated (keep-alive) frames aren't dropped as duplicate PTS.
        EGLExt.eglPresentationTimeANDROID(eglDisplay, target, System.nanoTime())
        EGL14.eglSwapBuffers(eglDisplay, target)
    }

    /** The preview drew the dash mirror on its last frame (set on the GL thread). */
    @Volatile private var previewMirror = false

    /** Result of a touch on the phone preview while it mirrors the dash. */
    class MirrorHit(val onAndroidAuto: Boolean, val x: Int, val y: Int)

    /**
     * A touch at ([vx],[vy]) on a preview view of [viewW]x[viewH] that mirrors the dash. Null: the preview is
     * not mirroring (use the plain Android Auto mapping). Else: where it lands, either on Android Auto (source
     * coords) or on the dashboard / a bar (x,y = canvas point). Outside the picture is also a dashboard hit
     * with negative x.
     */
    fun previewHit(vx: Float, vy: Float, viewW: Int, viewH: Int): MirrorHit? {
        if (!previewMirror || canvasW <= 0 || canvasH <= 0 || viewW <= 0 || viewH <= 0) return null
        if (camOn) return MirrorHit(false, -1, -1)
        // A welcome / goodbye card is showing on the dash: touches do nothing (not Android Auto behind it).
        if (cardUntil > android.os.SystemClock.uptimeMillis()) return MirrorHit(false, -1, -1)
        val r = AaWindowLayout.fit(AaWindowLayout.Box(0, 0, viewW, viewH), canvasW, canvasH)
        val rx = vx - r.x
        val ry = vy - r.y
        if (rx < 0f || ry < 0f || rx >= r.w || ry >= r.h) return MirrorHit(false, -1, -1)
        val cx = (rx * canvasW / r.w).toInt()
        val cy = (ry * canvasH / r.h).toInt()
        val src = mapCanvasToSource(cx, cy)
        return if (src != null) MirrorHit(true, src.first, src.second) else MirrorHit(false, cx, cy)
    }

    private fun windowOn(): Boolean = windowCached && liveBuild != null

    /** Where the Android Auto picture goes in the dashboard's window: zoomed so its shortcut bar is cut off. */
    private fun windowPlacement(win: AaWindowLayout.Box): AaWindowLayout.Placement {
        val contentW = if (bufW > 0) (bufW * cropU).toInt() else win.w
        val contentH = if (bufH > 0) (bufH * cropV).toInt() else win.h
        // An imported design may ask to fill its rectangle; the built-in window always fits.
        return if (AaWindowLayout.packScreen?.cover == true) AaWindowLayout.placeCover(win, contentW, contentH, AaWindowLayout.bottomCropPct)
        else AaWindowLayout.placeZoomed(win, contentW, contentH, AaWindowLayout.bottomCropPct)
    }

    /** The latched Android Auto frame, aspect-fit into the dashboard's window (GL thread, target current). */
    private fun drawAaWindow(rx: Int, ry: Int, rw: Int, rh: Int) {
        if (canvasW <= 0 || canvasH <= 0) return
        val place = windowPlacement(AaWindowLayout.active(canvasW, canvasH))
        val clip = place.clip
        val f = place.draw
        // layout is top-left origin, GL viewports bottom-left; the rect is the canvas (or its scaled mirror)
        val sx = rw.toFloat() / canvasW
        val sy = rh.toFloat() / canvasH
        val cxg = rx + (clip.x * sx).toInt()
        val cyg = ry + ((canvasH - clip.y - clip.h) * sy).toInt()
        val cwg = maxOf(1, (clip.w * sx).toInt())
        val chg = maxOf(1, (clip.h * sy).toInt())
        val gx = rx + (f.x * sx).toInt()
        val gy = ry + ((canvasH - f.y - f.h) * sy).toInt()
        val gw = maxOf(1, (f.w * sx).toInt())
        val gh = maxOf(1, (f.h * sy).toInt())
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(cxg, cyg, cwg, chg)   // what is visible: the zoomed picture is cut here
        GLES20.glViewport(gx, gy, gw, gh)
        GLES20.glUseProgram(program)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPosition)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uCrop, cropU, cropV)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    fun release() {
        handler.removeCallbacks(keepAlive)
        handler.post {
            try { inputSurface?.release() } catch (_: Exception) {}
            try { if (::surfaceTexture.isInitialized) surfaceTexture.release() } catch (_: Exception) {}
            camOn = false
            releaseCameraSurface(); releaseCam2()
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (windowSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, windowSurface)
                if (previewSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, previewSurface)
                if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbuffer)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
        }
        thread.quitSafely()
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
        val cfgAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfig = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, configs, 0, 1, numConfig, 0)
        eglConfig = configs[0]
        val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
        // 1x1 pbuffer so the context can be current before we have an output window surface.
        pbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
    }

    private fun initGl() {
        val vs = """
            uniform mat4 uTexMatrix;
            uniform vec2 uCrop;
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                // AA splits margin_width/height evenly (DHU: marginwidth 280 → 140+140), so its UI is
                // CENTERED inside the coded frame. Sample the centered usable region on both axes; the
                // (1-crop)*0.5 offset is symmetric, so SurfaceTexture's y-flip needs no special case.
                float u = (1.0 - uCrop.x) * 0.5 + aTexCoord.x * uCrop.x;
                float v = (1.0 - uCrop.y) * 0.5 + aTexCoord.y * uCrop.y;
                vTexCoord = (uTexMatrix * vec4(u, v, aTexCoord.z, aTexCoord.w)).xy;
            }
        """.trimIndent()
        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() { gl_FragColor = texture2D(sTexture, vTexCoord); }
        """.trimIndent()
        program = linkProgram(vs, fs)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uCrop = GLES20.glGetUniformLocation(program, "uCrop")
        Matrix.setIdentityM(texMatrix, 0)

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val err = GLES20.glGetProgramInfoLog(p)
            throw RuntimeException("program link failed: $err")
        }
        return p
    }

    private fun compileShader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val status = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val err = GLES20.glGetShaderInfoLog(s)
            throw RuntimeException("shader compile failed: $err")
        }
        return s
    }
}

/** A4 · pure rule (unit tested): draw the live dashboard only if what it shows changed, or it's due. */
internal object LiveRedraw {
    fun shouldDraw(sig: Any?, lastSig: Any?, msSinceLastDraw: Long, forced: Boolean, forceEveryMs: Long): Boolean =
        forced || sig == null || sig != lastSig || msSinceLastDraw >= forceEveryMs
}
