// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * The sheets of the map under «Cartolina del giro»: OpenStreetMap data from OpenFreeMap, which asks for no key and no account.
 *
 * Only when the rider opens the card, and only the sheets around that ride: the service sees which area is being looked at, never
 * the line, the times or a name. At most four at a time, as it asks, and what has come is kept for the next time.
 */
internal object RideMap {
    private const val HOME = "https://tiles.openfreemap.org/"
    private const val MOST = 48
    private const val LARGEST = 4 * 1024 * 1024
    private val KEY = Regex("([0-9]{1,2})/([0-9]{1,6})/([0-9]{1,6})")
    private val io = Executors.newFixedThreadPool(4) { Thread(it, "ride-map").apply { isDaemon = true } }
    private val boss = Executors.newSingleThreadExecutor { Thread(it, "ride-map-0").apply { isDaemon = true } }

    private fun dir(ctx: Context) = File(ctx.cacheDir, "mappa").apply { mkdirs() }
    /** A sheet that is already here, by its «z/x/y». */
    fun file(ctx: Context, key: String): File? = if (KEY.matches(key)) File(dir(ctx), key.replace('/', '-')).takeIf { it.isFile } else null

    /** Fetches what is missing among [keys]; [done] gets how many are still missing. Any thread. */
    fun fetch(ctx: Context, keys: List<String>, done: (Int) -> Unit) {
        val app = ctx.applicationContext
        boss.execute {
            val need = keys.filter { KEY.matches(it) }.distinct().take(MOST)
            val left = need.filter { file(app, it) == null }
            if (left.isNotEmpty()) try {
                trim(app)
                val t0 = System.currentTimeMillis(); val at = address(app, false)
                val jobs = left.map { k -> io.submit { one(app, at, k) } }
                for (j in jobs) try { j.get(maxOf(1L, 30_000L - (System.currentTimeMillis() - t0)), TimeUnit.MILLISECONDS) } catch (_: Exception) { j.cancel(true) }
                LogBus.log("[GIRO] map: ${left.count { file(app, it) != null }} of ${left.size} sheets in ${(System.currentTimeMillis() - t0) / 1000} s")
            } catch (e: Exception) { LogBus.log("[GIRO] no map: ${e.message}") }
            done(need.count { file(app, it) == null })
        }
    }

    /** Where the sheets are: the address changes every week, with the data. */
    private fun address(ctx: Context, again: Boolean): String {
        val p = ctx.getSharedPreferences("ride_map", Context.MODE_PRIVATE); val had = p.getString("url", null)
        if (!again && had != null && System.currentTimeMillis() - p.getLong("at", 0L) in 0..3 * 86_400_000L) return had
        return try {
            val url = JSONObject(AppHttp.getText(HOME + "planet")).getJSONArray("tiles").getString(0)
            if (!url.startsWith(HOME) || "{z}" !in url || "{x}" !in url || "{y}" !in url) throw IOException("unexpected address")
            p.edit().putString("url", url).putLong("at", System.currentTimeMillis()).apply()
            url
        } catch (e: Exception) { if (again || had == null) throw e; had }
    }

    private fun one(ctx: Context, at: String, key: String) {
        val (z, x, y) = KEY.matchEntire(key)!!.destructured
        fun url(a: String) = a.replace("{z}", z).replace("{x}", x).replace("{y}", y)
        val b = get(url(at)) ?: get(url(synchronized(this) { address(ctx, true) })) ?: return
        val f = File(dir(ctx), "$z-$x-$y"); val part = File(dir(ctx), "$z-$x-$y.part-${Thread.currentThread().id}")
        part.writeBytes(b); if (!part.renameTo(f)) part.delete()
    }

    /** The sheet, or null when it isn't at this address any more. */
    private fun get(url: String): ByteArray? {
        AppHttp.ensureCellularUplink()
        val c = AppHttp.openUrl(url)
        try {
            c.connectTimeout = 10_000; c.readTimeout = 15_000; c.setRequestProperty("User-Agent", AppHttp.USER_AGENT)
            val code = c.responseCode
            if (code == 204) return ByteArray(0)
            if (code == 404 || code == 410) return null
            if (code !in 200..299) throw IOException("HTTP $code")
            val b = c.inputStream.use { limited(it) }
            return if (b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()) GZIPInputStream(ByteArrayInputStream(b)).use { limited(it) } else b
        } finally { c.disconnect() }
    }

    private fun limited(i: java.io.InputStream): ByteArray {
        val o = java.io.ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); if (o.size() > LARGEST) throw IOException("sheet too large") }
        return o.toByteArray()
    }

    /** Roads change slowly: a month is fine. */
    private fun trim(ctx: Context) {
        val all = dir(ctx).listFiles().orEmpty().sortedByDescending { it.lastModified() }; val old = System.currentTimeMillis() - 30 * 86_400_000L
        all.forEachIndexed { i, f -> if (i >= 220 || f.lastModified() < old) f.delete() }
    }
}
