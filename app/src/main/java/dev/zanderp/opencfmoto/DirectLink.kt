// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.Handler
import android.os.Looper

/** The dash and the dashcam share one Wi-Fi radio, with rules of their own (all seen on 23 Dec 2026). */
object DirectLink {
    /** The dash is being left alone for a few seconds, on purpose. */
    @Volatile var moving = false
        private set
    private val main = Handler(Looper.getMainLooper())

    /**
     * The dash is on the phone's own Wi-Fi (the emergency way, when Wi-Fi Direct does not answer in time): no room for the
     * dashcam, because Android gives an app one network of that kind at a time.
     */
    fun occupied(): Boolean = BikeWifi.currentNetwork != null && !BikeWifiP2p.isConnected

    /**
     * Lets go of the dash, takes the dashcam's Wi-Fi, comes back to the dash. While the dash is connected the phone renews
     * no Wi-Fi list, so this is the only sure moment; and the rider has just asked for the dashcam, so he knows why the
     * TFT goes dark. Android Auto keeps running meanwhile. [done] with true when the dashcam is there.
     */
    fun fetchDashcam(context: Context, wanted: () -> Boolean = { DvrLive.enabled }, done: (Boolean) -> Unit) {
        val ctx = context.applicationContext
        val qr = BikeMemory.lastQr(ctx)
        if (moving) return
        if (qr == null || !BikeMemory.isDirect(qr.ssid) || !BikeWifiP2p.hasPermission(ctx)) { done(false); return }
        moving = true
        val t0 = android.os.SystemClock.elapsedRealtime()
        LogBus.log("[LINK] leaving the dash for a few seconds to take the dashcam's Wi-Fi")
        ConnectionState.set(Phase.RECONNECTING, "taking the dashcam's Wi-Fi")
        try { BikeLink.prober?.stop() } catch (_: Exception) {}
        if (BikeWifi.isActive) BikeWifi.leave(ctx, LogBus::log)
        BikeWifiP2p.stop(LogBus::log)
        Thread({
            Thread.sleep(500)
            val ok = try { DvrWifi.join(ctx) { !over() && wanted() } } catch (e: Exception) { LogBus.log("[LINK] $e"); false }
            LogBus.log("[LINK] dashcam ${if (ok) "taken" else "not there"}, ${android.os.SystemClock.elapsedRealtime() - t0} ms — back to the dash")
            main.post { back(ctx, qr, ok, 1, t0, done) }
        }, "dashcam-fetch").start()
    }

    /** The rider has pressed Stop meanwhile. */
    private fun over() = ConnectionState.phase == Phase.STOPPED || ConnectionState.phase == Phase.IDLE

    private fun back(ctx: Context, qr: QrData, ok: Boolean, attempt: Int, t0: Long, done: (Boolean) -> Unit) {
        if (over()) { moving = false; DvrWifi.release(ctx); done(false); return }
        BikeWifiP2p.connect(
            context = ctx, qr = qr, timeoutMs = 30_000L, log = LogBus::log,
            onConnected = { bind, go ->
                moving = false
                LogBus.log("[LINK] dash back after ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                BikeMemory.setWinningTransport(ctx, qr.ssid, "P2P")
                done(ok)
                BikeLink.onP2pReacquired(bind, go)
            },
            onFailed = { why ->
                LogBus.log("[LINK] the dash did not answer ($why), attempt $attempt")
                if (attempt < 4) main.post { back(ctx, qr, ok, attempt + 1, t0, done) }
                else { moving = false; ConnectionState.set(Phase.ERROR, "Wi‑Fi Direct failed"); done(false) }
            },
        )
    }
}
