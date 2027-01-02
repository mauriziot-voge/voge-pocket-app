// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The next hours for «Il tuo quadro» and for [TftVoice]: one question to Open-Meteo every twenty minutes, and only while a screen that shows the
 * weather is chosen, with the position rounded to about a kilometre. Sunrise and sunset are worked out here ([Sun]).
 */
object TftSky {
    enum class Icon { SUN, MOON, HALF, CLOUD, FOG, RAIN, SNOW, STORM }
    data class Hour(val at: Long, val temp: Int, val rain: Int, val icon: Icon)
    data class Sky(val temp: Int, val icon: Icon, val hours: List<Hour>, val asked: Long)

    private const val EVERY_MS = 20 * 60_000L
    private const val RETRY_MS = 90_000L
    private const val OLD_MS = 3 * 3_600_000L

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "tft-sky").apply { isDaemon = true } }
    @Volatile private var sky: Sky? = null
    @Volatile private var askAt = 0L

    /** The forecast, unless it is too old to be believed; asks for a new one when it's time. */
    fun now(ctx: Context): Sky? {
        val t = System.currentTimeMillis()
        if (t >= askAt || askAt - t > EVERY_MS) { askAt = t + RETRY_MS; val app = ctx.applicationContext; io.execute { ask(app) } }
        return sky?.takeIf { t - it.asked < OLD_MS }
    }

    /** The three hours after this one. */
    fun next(s: Sky): List<Hour> = System.currentTimeMillis().let { t -> s.hours.filter { it.at > t }.take(3) }

    /** The most probable rain in the next three hours. */
    fun rainSoon(s: Sky): Int? = next(s).maxOfOrNull { it.rain }

    private fun ask(app: Context) {
        try {
            val loc = RideMeter.here ?: RideExtras.lastLocation(app, 6 * 3_600_000L) ?: return
            val body = AppHttp.getText(
                "https://api.open-meteo.com/v1/forecast?latitude=${String.format(Locale.ROOT, "%.2f", loc.latitude)}" +
                    "&longitude=${String.format(Locale.ROOT, "%.2f", loc.longitude)}&current=temperature_2m,weather_code,is_day" +
                    "&hourly=temperature_2m,weather_code,precipitation_probability,is_day&forecast_days=2&timeformat=unixtime&timezone=auto",
            )
            val root = JSONObject(body); val cur = root.getJSONObject("current"); val h = root.getJSONObject("hourly")
            val at = h.getJSONArray("time"); val te = h.getJSONArray("temperature_2m"); val co = h.getJSONArray("weather_code")
            val ra = h.getJSONArray("precipitation_probability"); val da = h.getJSONArray("is_day")
            val hours = (0 until at.length()).filter { !te.isNull(it) }.map {
                Hour(at.getLong(it) * 1000, Math.round(te.getDouble(it)).toInt(), ra.optInt(it, 0), icon(co.optInt(it, 3), da.optInt(it, 1) == 1))
            }
            sky = Sky(Math.round(cur.getDouble("temperature_2m")).toInt(), icon(cur.optInt("weather_code", 3), cur.optInt("is_day", 1) == 1), hours, System.currentTimeMillis())
            askAt = System.currentTimeMillis() + EVERY_MS
            LogBus.log("[SKY] ${sky?.temp}°, next hours ${sky?.let { s -> next(s).joinToString { "${it.temp}° ${it.rain}%" } }}")
        } catch (e: Exception) { LogBus.log("[SKY] no forecast: ${e.message}") }
    }

    private fun icon(code: Int, day: Boolean) = when (code) {
        0, 1 -> if (day) Icon.SUN else Icon.MOON
        2 -> if (day) Icon.HALF else Icon.CLOUD
        45, 48 -> Icon.FOG
        in 51..67, in 80..82 -> Icon.RAIN
        in 71..77, 85, 86 -> Icon.SNOW
        in 95..99 -> Icon.STORM
        else -> Icon.CLOUD
    }
}
