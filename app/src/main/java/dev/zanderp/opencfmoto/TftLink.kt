// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Context
import android.content.Intent
import it.vogepocket.app.Tft
import org.json.JSONObject

/** What the rest of Voge Pocket can ask the TFT section, and the way back. */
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

    override fun holdsCamera(): Boolean = DvrWifi.state == DvrWifi.State.READY

    override fun busy(): Boolean = ConnectionState.phase.let { it.busy || it == Phase.STREAMING }

    override fun releaseCamera() { DvrLive.stop(); DvrPlayback.stop() }

    override fun autoPark(): String = AutoPark.json(app)

    override fun setAutoPark(on: Boolean) = AutoPark.setEnabled(app, on)

    companion object {
        /** Back to Voge Pocket's own screens. This section stays alive underneath: a connection in progress must not be cut. */
        fun toPocket(a: Activity) {
            a.startActivity(Intent(a, it.vogepocket.app.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}
