// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Network
import android.os.SystemClock
import android.view.Surface
import javax.net.SocketFactory

/** One live stream of the dashcam, on its own thread, drawn into [surface]. */
internal class DvrFeed(
    val path: String,
    private val net: Network?,
    host: String,
    private val surface: Surface,
    private val onSize: (Int, Int) -> Unit,
) {
    private val client = RtspH264Client("rtsp://$host:554/liveRTSP/$path", net?.socketFactory ?: SocketFactory.getDefault()) { }
    /** Pictures received so far, drawn or not. */
    @Volatile var got = 0; private set
    /** Pictures drawn so far. */
    @Volatile var frames = 0; private set
    @Volatile var lastAt = 0L; private set
    /** How far behind the camera's own clock the pictures arrive, compared with the first one. */
    @Volatile var lagMs = 0L; private set
    @Volatile var ended = false; private set
    @Volatile var why = ""; private set
    private var t0 = 0L
    private var worker: Thread? = null

    fun start(): DvrFeed {
        worker = Thread({
            var avc: AvcDecoder? = null; var jpg: JpegPainter? = null
            val shown = { frames++; lastAt = SystemClock.elapsedRealtime() }
            try {
                client.onSdp = { sdp ->
                    if (sdp.kind == "jpeg") jpg = JpegPainter(surface, onSize, shown)
                    else avc = AvcDecoder(surface, sdp.sps, sdp.pps, onFrame = shown, onSize = onSize)
                }
                client.onAccessUnit = { au, us ->
                    got++
                    val now = SystemClock.elapsedRealtime()
                    if (t0 == 0L) t0 = now - us / 1000
                    // The first pictures can come in a burst: the earliest reading is the reference.
                    val lag = now - t0 - us / 1000
                    if (lag < 0) { t0 += lag; lagMs = 0 } else lagMs = lag
                    avc?.feed(au, us); jpg?.paint(au)
                }
                client.run()
            } catch (e: Exception) { why = "${e.javaClass.simpleName} ${e.message ?: ""}".trim() } finally {
                ended = true
                try { avc?.release() } catch (_: Exception) {}
            }
        }, "dvr-$path").also { it.start() }
        return this
    }

    /** Waits for the [n]th picture. */
    fun picture(timeoutMs: Long, n: Int = 1, wanted: () -> Boolean = { true }): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (frames < n && !ended && wanted() && SystemClock.elapsedRealtime() < end) Thread.sleep(30)
        return frames >= n
    }

    fun alive(maxAgeMs: Long = 1500) = !ended && frames > 0 && SystemClock.elapsedRealtime() - lastAt < maxAgeMs

    /** Time since the last picture drawn. */
    fun silentMs() = if (frames == 0) -1L else SystemClock.elapsedRealtime() - lastAt

    fun close() {
        client.close()
        try { worker?.join(1500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }
}

/** JPEG pictures → Surface. */
private class JpegPainter(private val surface: Surface, private val onSize: (Int, Int) -> Unit, private val shown: () -> Unit) {
    private val opts = BitmapFactory.Options().apply { inMutable = true }
    private var w = 0
    private var h = 0

    fun paint(jpeg: ByteArray) {
        val b: Bitmap = (try { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) } catch (_: Exception) { opts.inBitmap = null; null }) ?: return
        opts.inBitmap = b
        if (b.width != w || b.height != h) { w = b.width; h = b.height; LogBus.log("[CAM] JPEG picture ${w}x$h"); onSize(w, h); return }
        val c = surface.lockHardwareCanvas()
        try { c.drawBitmap(b, null, Rect(0, 0, c.width, c.height), null) } finally { surface.unlockCanvasAndPost(c) }
        shown()
    }
}
