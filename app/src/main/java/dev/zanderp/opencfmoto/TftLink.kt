// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import it.vogepocket.app.Tft
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the rest of Plancia can ask the TFT section, and the way back. */
class TftLink(private val app: Context) : Tft.Link {

    override fun open(from: Activity) {
        from.startActivity(Intent(from, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    override fun state(): String = try {
        val phase = ConnectionState.phase
        JSONObject().put("phase", phase.name).put("live", phase == Phase.STREAMING).put("busy", phase.busy)
            .put("saved", BikeMemory.hasSaved(app) || SimulatorTarget.ip(app) != null)
            .put("cam", DvrLive.shownName()).put("usesCam", usesCamera()).put("holdsCam", holdsCamera()).toString()
    } catch (e: Exception) { "{}" }

    override fun usesCamera(): Boolean = DvrLive.shownName() != "aa" || DirectLink.moving || DvrPlayback.active

    /** The dashcam's Wi-Fi is this app's own, not one that the phone has joined by hand. */
    override fun holdsCamera(): Boolean = DvrWifi.network != null

    override fun cameraWifi(): String = JSONObject().put("ssid", DvrWifi.ssid(app)).put("saved", DvrWifi.configured(app))
        .put("near", org.json.JSONArray(DvrWifi.nearby(app))).toString()

    override fun saveCamera(ssid: String, password: String): Boolean {
        val s = ssid.trim()
        if (s.isEmpty() || s.toByteArray().size > 32 || (password.isNotEmpty() && password.length !in 8..63)) return false
        if (password.isEmpty() && DvrWifi.locked(app, s)) return false
        DvrWifi.save(app, s, password)
        return true
    }

    override fun busy(): Boolean = ConnectionState.phase.let { it.busy || it == Phase.STREAMING }

    override fun releaseCamera() { DvrLive.stop(); DvrPlayback.stop() }

    /**
     * «Salva la prova»: the dashcam's Wi-Fi with the name and password already saved, without its picture on the TFT.
     * Blocking, never on the main thread. "" when the phone is in; otherwise why not: "setup" (never saved), "pwd",
     * "notfound", "busy" (the TFT is on the phone's only Wi-Fi) or "no".
     */
    override fun joinCamera(): String {
        fun there() = DvrLive.findNetwork(app, DvrLive.DEFAULT_HOST, quiet = true) != null
        if (testHost() != null || there()) return ""
        if (!DvrWifi.configured(app)) return "setup"
        val t0 = SystemClock.elapsedRealtime()
        // The TFT is connecting: the two share one radio, so one thing at a time.
        while (ConnectionState.phase.let { it.busy && it != Phase.WAITING_FOR_BIKE && it != Phase.RECONNECTING } && SystemClock.elapsedRealtime() - t0 < 40_000L) Thread.sleep(400)
        LogBus.log("[PROVA] the dashcam's Wi-Fi is needed (TFT ${ConnectionState.phase.name.lowercase()})")
        try {
            if (ConnectionState.phase != Phase.STREAMING) {
                DvrWifi.ensure(app, DvrLive.DEFAULT_HOST)
                return if (there()) "" else "no"
            }
            if (!DirectLink.occupied()) {
                AndroidAutoService.easeWifi(true)
                try {
                    val asked = SystemClock.elapsedRealtime(); DvrWifi.look(app)
                    while (!DvrWifi.fresh(app) && SystemClock.elapsedRealtime() - asked < 6_000L) Thread.sleep(250)
                } finally { AndroidAutoService.easeWifi(false) }
                if (DvrWifi.fresh(app) && DvrWifi.join(app)) return ""
                if (DvrWifi.why == "pwd" || DvrWifi.why == "wrong") return DvrWifi.why
            }
            // Not in sight while the TFT is connected: the TFT is left alone for a moment, as when the dashcam is switched on.
            val done = CountDownLatch(1); var ok = false
            Handler(Looper.getMainLooper()).post { DirectLink.fetchDashcam(app, wanted = { true }) { ok = it; done.countDown() } }
            done.await(90, TimeUnit.SECONDS)
            return if (ok || there()) "" else DvrWifi.why.ifEmpty { "no" }
        } catch (e: InterruptedException) { throw e } catch (e: Exception) {
            LogBus.log("[PROVA] ${e.message}")
            return if (DirectLink.occupied()) "busy" else DvrWifi.why.ifEmpty { "no" }
        }
    }

    /** With no TFT connected nobody else needs the dashcam's Wi-Fi: the phone goes back to its own. */
    override fun leaveCamera() { if (!busy() && DvrWifi.state == DvrWifi.State.READY) DvrWifi.release(app) }

    override fun log(line: String) = LogBus.log(line)

    /** Rehearsals only: where the simulated dashcam answers. */
    override fun testHost(): String? = if (BuildConfig.SIM_IP.isNotEmpty()) SimulatorTarget.ip(app) else null

    override fun autoPark(): String = AutoPark.json(app)

    override fun setAutoPark(on: Boolean) = AutoPark.setEnabled(app, on)

    /** The nickname in Plancia's profile: the TFT says hello with it. */
    override fun riderName(name: String) = TftWelcome.setProfileName(app, name)

    override fun countChanged() = TftPanel.refresh(app)

    override fun alwaysPosition(): Boolean = BackgroundLocationAsk.granted(app)

    override fun askAlways(from: Activity) = BackgroundLocationAsk.ask(from)

    override fun film(full: Boolean): String = try { RideTrace.json(app, full).toString() } catch (e: Exception) { "{}" }

    override fun setFilm(on: Boolean) = RideTrace.setOn(app, on)

    companion object {
        /** Back to Plancia's own screens. This section stays alive underneath: a connection in progress must not be cut. */
        fun toPocket(a: Activity, page: String? = null) {
            a.startActivity(Intent(a, it.vogepocket.app.MainActivity::class.java).apply { if (page != null) putExtra("page", page) }
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}
