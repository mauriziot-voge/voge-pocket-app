// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket TFT, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONObject

/**
 * «Orologio del TFT»: what the dash gets when it asks the phone for the time. On one SR450X the full answer keeps its
 * clock right; on another (22 Dec 2026) the clock restarted from 00:00 although the same answer was sent every time. So
 * the rider can try the other ways with the scooter still, note how each one ends, and keep the one that works.
 */
object TftClock {
    enum class Way(val id: String, val query: ClockQueryMode, val sync: ClockTimeSyncMode) {
        /** Time, local time, zone and date ([HuQueryTime.standard]). */
        FULL("full", ClockQueryMode.EMPTY, ClockTimeSyncMode.ECHO),
        /** No answer at all: perhaps the dash then leaves its own clock alone. */
        SILENT("silent", ClockQueryMode.NO_ACK, ClockTimeSyncMode.ECHO),
        /** Time and date only. */
        SHORT("short", ClockQueryMode.CARBIT, ClockTimeSyncMode.ECHO),
        /** The full answer, and we also say we can correct the time: the dash then asks every couple of seconds. */
        STEADY("steady", ClockQueryMode.EMPTY, ClockTimeSyncMode.PHONE),
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tft_clock", Context.MODE_PRIVATE)

    fun way(ctx: Context): Way {
        val q = AppSettings.clockLabQuery(ctx); val s = AppSettings.clockLabTimeSync(ctx)
        return Way.entries.firstOrNull { it.query == q && it.sync == s } ?: Way.FULL
    }

    fun choose(ctx: Context, id: String) {
        val w = Way.entries.firstOrNull { it.id == id } ?: return
        AppSettings.setClockLabQuery(ctx, w.query)
        AppSettings.setClockLabTimeSync(ctx, w.sync)
        LogBus.log("[CLOCK] the rider chose way '${w.id}' (query ${w.query.id}, sync ${w.sync.id}) — from the next connection")
    }

    /** How the dash's clock was after using the chosen way. */
    fun result(ctx: Context, good: Boolean) {
        val w = way(ctx)
        prefs(ctx).edit().putString("res_${w.id}", if (good) "ok" else "bad").apply()
        LogBus.log("[CLOCK] the rider says the dash's clock is ${if (good) "RIGHT" else "WRONG"} with way '${w.id}'")
    }

    fun state(ctx: Context): JSONObject {
        val res = JSONObject()
        for (w in Way.entries) prefs(ctx).getString("res_${w.id}", null)?.let { res.put(w.id, it) }
        return JSONObject().put("way", way(ctx).id).put("res", res)
    }
}
