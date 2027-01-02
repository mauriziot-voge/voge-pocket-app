// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Locale

/**
 * «Cartolina del giro»: a picture of the ride to keep and to send to the friends: the line on a real map, with the towns, the
 * stops, the heights and the rider's own photos. The page draws it (assets/tft/cartolina.js); here are the rides.
 *
 * Off until the rider asks for it: it is the only thing of «Il tuo quadro» that keeps the route. The ride under way is [NOW];
 * when the next one starts it goes among the past ones, so that a Sunday's card isn't lost on Monday morning. All of them are in
 * files that only Plancia can read and that Android's backup doesn't take, and go away when the card is switched off.
 */
object RideCard {
    private const val PREFS = "ride_card"
    private const val APART_M = 12.0
    private const val MAX = 12_000
    private const val ROW = 24
    private const val MIN_KM = 1.0
    /** Below this a stop isn't worth a notification, nor a ride a place among the past ones. */
    private const val TELL_KM = 5.0
    private const val CHANNEL = "cartolina"
    private const val NOTE_ID = 4750
    const val EXTRA_OPEN = "plancia_cartolina"
    const val NOW = "ora"
    /** The past rides nobody has touched: the oldest leave. Those with a title, a thought, a photo, or sent, stay. */
    private const val KEEP = 30
    const val PHOTOS = 3
    private val ID = Regex("$NOW|[0-9]{10,14}")

    private val line = ArrayList<Track.Pt>()
    private var saved = 0
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "giri").apply { mkdirs() }
    private fun points(ctx: Context, id: String) = File(dir(ctx), "$id.bin")
    private fun notes(ctx: Context, id: String) = File(dir(ctx), "$id.json")
    /** The [n]th photo of a ride, from 1. */
    fun photo(ctx: Context, id: String, n: Int): File? = if (ID.matches(id) && n in 1..PHOTOS) File(dir(ctx), "$id-$n.jpg") else null

    fun on(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("on", on).apply()
        if (!on) { clear(ctx); dir(ctx).listFiles()?.forEach { it.delete() } }
        LogBus.log("[GIRO] card ${if (on) "on" else "off, all its rides deleted"}")
        TftPanel.refresh(ctx)
    }

    fun json(ctx: Context): JSONObject {
        val km = RideMeter.savedKm(ctx)
        return JSONObject().put("on", on(ctx)).put("ready", on(ctx) && km >= MIN_KM).put("km", TftPanel.kmText(km)).put("past", if (on(ctx)) past(ctx).size else 0)
    }

    // ---------- the line ----------

    private fun read(f: File): ArrayList<Track.Pt> {
        val out = ArrayList<Track.Pt>()
        if (f.isFile) DataInputStream(f.inputStream().buffered()).use { d ->
            repeat((f.length() / ROW).toInt().coerceAtMost(MAX * 2)) { out.add(Track.Pt(d.readDouble(), d.readDouble(), d.readFloat(), d.readInt().toLong())) }
        }
        return out
    }

    @Synchronized
    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true; line.clear(); saved = 0
        try {
            line.addAll(read(points(ctx, NOW))); saved = line.size
            val old = File(ctx.noBackupFilesDir, "giro.bin")              // up to 4.1: without the time
            if (old.isFile) {
                if (line.isEmpty()) DataInputStream(old.inputStream().buffered()).use { d -> repeat((old.length() / 20).toInt().coerceAtMost(MAX * 2)) { line.add(Track.Pt(d.readDouble(), d.readDouble(), d.readFloat())) } }
                old.delete(); saved = -1; save(ctx)
            }
        } catch (e: Exception) { LogBus.log("[GIRO] line unreadable: $e") }
    }

    /** One good position of a scooter that is moving, from [RideMeter]. */
    @Synchronized
    fun add(ctx: Context, l: Location) {
        load(ctx)
        val p = Track.Pt(l.latitude, l.longitude, RideMeter.height(l)?.toFloat() ?: Float.NaN, System.currentTimeMillis() / 1000)
        if (line.isNotEmpty() && Track.metres(line.last(), p) < APART_M) return
        line.add(p)
        if (line.size > MAX) {                                      // a very long day: half the points are plenty
            val half = line.filterIndexed { i, _ -> i % 2 == 0 }; line.clear(); line.addAll(half); saved = -1
        }
    }

    /** The bends of the ride under way, null when its line isn't kept. */
    fun bends(ctx: Context): Int? = if (!on(ctx)) null else synchronized(this) { load(ctx); Track.bends(ArrayList(line)) }

    @Synchronized
    fun save(ctx: Context) {
        if (!loaded || saved == line.size) return
        try {
            val again = saved < 0
            val b = ByteArrayOutputStream()
            DataOutputStream(b).use { d -> for (i in (if (again) 0 else saved) until line.size) { val p = line[i]; d.writeDouble(p.lat); d.writeDouble(p.lon); d.writeFloat(p.alt); d.writeInt(p.at.toInt()) } }
            if (again) points(ctx, NOW).writeBytes(b.toByteArray()) else points(ctx, NOW).appendBytes(b.toByteArray())
            saved = line.size
        } catch (e: Exception) { LogBus.log("[GIRO] line not saved: $e") }
    }

    /** «Azzera», or after [keep]: the ride under way starts from nothing. */
    @Synchronized
    fun clear(ctx: Context) {
        line.clear(); saved = 0; loaded = true
        try { delete(ctx, NOW); File(ctx.noBackupFilesDir, "giro.bin").delete() } catch (_: Exception) {}
        prefs(ctx).edit().remove("told").apply()
        try { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID) } catch (_: Exception) {}
    }

    // ---------- the past rides ----------

    /** A new ride is about to start: this one goes among the past ones, with its numbers. */
    @Synchronized
    fun keep(ctx: Context) {
        if (!on(ctx)) return
        try {
            load(ctx); save(ctx)
            val km = RideMeter.savedKm(ctx); val at = RideMeter.savedAtMs(ctx)
            if (km < TELL_KM || line.size < 20) return
            val id = at.toString()
            val o = about(ctx, NOW).put("km", km).put("ms", RideMeter.savedMs(ctx)).put("at", at)
            if (!points(ctx, NOW).renameTo(points(ctx, id))) return
            notes(ctx, id).writeText(o.toString()); notes(ctx, NOW).delete()
            for (n in 1..PHOTOS) photo(ctx, NOW, n)?.let { if (it.isFile) it.renameTo(photo(ctx, id, n)!!) }
            LogBus.log("[GIRO] ${TftPanel.kmText(km)} km kept among the past rides")
            past(ctx).filterNot { about(ctx, it).optBoolean("mine") }.drop(KEEP).forEach { delete(ctx, it) }
        } catch (e: Exception) { LogBus.log("[GIRO] ride not kept: $e") }
    }

    /** The latest first. */
    private fun past(ctx: Context): List<String> = dir(ctx).listFiles().orEmpty().filter { it.name.endsWith(".bin") }.map { it.name.removeSuffix(".bin") }.filter { it != NOW && ID.matches(it) }.sortedByDescending { it.toLong() }

    private fun about(ctx: Context, id: String): JSONObject = try { JSONObject(notes(ctx, id).readText()) } catch (_: Exception) { JSONObject() }

    /** [{id, km, at, title}], the one under way first. */
    fun rides(ctx: Context): JSONArray {
        val out = JSONArray()
        fun one(id: String, km: Double, at: Long) { val o = about(ctx, id); val e = o.optJSONObject("edit"); out.put(JSONObject().put("id", id).put("km", TftPanel.kmText(km)).put("at", at).put("title", e?.optString("title").orEmpty().ifEmpty { e?.optString("auto").orEmpty() })) }
        if (on(ctx) && RideMeter.savedKm(ctx) >= MIN_KM) one(NOW, RideMeter.savedKm(ctx), RideMeter.savedAtMs(ctx))
        for (id in past(ctx)) about(ctx, id).let { one(id, it.optDouble("km", 0.0), it.optLong("at", id.toLong())) }
        return out
    }

    @Synchronized
    fun delete(ctx: Context, id: String) {
        if (!ID.matches(id)) return
        points(ctx, id).delete(); notes(ctx, id).delete(); for (n in 1..PHOTOS) photo(ctx, id, n)?.delete()
    }

    /** How the rider wants this card: the page's own words. [mine]: he has touched it, so the ride isn't thrown away. */
    @Synchronized
    fun edit(ctx: Context, id: String, edit: String, mine: Boolean) {
        if (!ID.matches(id) || edit.length > 4_000) return
        try { val o = about(ctx, id).put("edit", JSONObject(edit)); if (mine) o.put("mine", true); notes(ctx, id).writeText(o.toString()) } catch (e: Exception) { LogBus.log("[GIRO] card's notes not saved: $e") }
    }

    fun style(ctx: Context): String = prefs(ctx).getString("last", null) ?: "{}"
    fun setStyle(ctx: Context, json: String) { if (json.length < 200) prefs(ctx).edit().putString("last", json).apply() }

    /** The photos the rider has chosen, in the order they were taken. None: they are taken off. */
    @Synchronized
    fun photos(ctx: Context, id: String, uris: List<android.net.Uri>): Boolean {
        if (!ID.matches(id)) return false
        for (n in 1..PHOTOS) photo(ctx, id, n)?.delete()
        val shots = JSONArray(); var n = 0
        val taken = uris.take(PHOTOS).map { it to TftLook.takenAt(ctx, it) }.sortedBy { if (it.second == 0L) Long.MAX_VALUE else it.second }
        for ((uri, at) in taken) try {
            val b = TftLook.upright(ctx, uri, 1500)
            photo(ctx, id, n + 1)!!.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }; b.recycle()
            n++; shots.put(at / 1000)
        } catch (e: Exception) { LogBus.log("[GIRO] photo not read: ${e.javaClass.simpleName}") } catch (_: OutOfMemoryError) { LogBus.log("[GIRO] photo too large") }
        try { val o = about(ctx, id).put("shots", shots); if (n > 0) o.put("mine", true); notes(ctx, id).writeText(o.toString()) } catch (_: Exception) { return false }
        return n == taken.size
    }

    /** Everything the page needs to draw a ride: {pts: [[lat, lon, height, seconds], …], numbers, how the rider wants it}. */
    fun data(ctx: Context, id: String): String {
        if (!ID.matches(id)) return "{}"
        val now = id == NOW; val about = about(ctx, id)
        val pts = try { synchronized(this) { if (now) { load(ctx); ArrayList(line) } else read(points(ctx, id)) } } catch (_: Exception) { ArrayList() }
        val km = if (now) RideMeter.savedKm(ctx) else about.optDouble("km", 0.0); val ms = if (now) RideMeter.savedMs(ctx) else about.optLong("ms")
        val at = if (now) RideMeter.savedAtMs(ctx) else about.optLong("at", id.toLongOrNull() ?: 0L)
        val to = (pts.lastOrNull()?.at ?: 0L).takeIf { it > 0 } ?: (at / 1000); val from = (pts.firstOrNull()?.at ?: 0L).takeIf { it > 0 } ?: (to - ms / 1000)
        val s = StringBuilder(pts.size * 34 + 2_000).append("{\"pts\":[")
        pts.forEachIndexed { i, p -> if (i > 0) s.append(','); s.append('[').append(Math.round(p.lat * 1e5) / 1e5).append(',').append(Math.round(p.lon * 1e5) / 1e5).append(',').append(if (p.alt.isNaN()) "null" else Math.round(p.alt).toString()).append(',').append(p.at).append(']') }
        val o = JSONObject().put("id", id).put("km", km).put("kmText", TftPanel.kmText(km)).put("ms", ms).put("from", from).put("to", to).put("climb", Track.climb(pts)).put("bends", Track.bends(pts))
            .put("name", TftWelcome.name(ctx)).put("today", android.text.format.DateUtils.isToday(at)).put("riding", now && RideMeter.counting).put("edit", about.optJSONObject("edit") ?: JSONObject())
            .put("shots", about.optJSONArray("shots") ?: JSONArray())
        return s.append("],").append(o.toString().substring(1)).toString()
    }

    // ---------- the end of the ride ----------

    /** The TFT has gone off: the card is ready, without a sound. */
    fun onRideOver(ctx: Context) {
        if (!on(ctx)) return
        save(ctx)
        val km = RideMeter.savedKm(ctx)
        if (km < TELL_KM || km - prefs(ctx).getFloat("told", 0f) in -0.05..2.0) return   // «told» is kept with less precision: a hair less isn't a new ride
        prefs(ctx).edit().putFloat("told", km.toFloat()).apply()
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Cartolina del giro", NotificationManager.IMPORTANCE_LOW))
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_OPEN, true)
        nm.notify(NOTE_ID, Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome).setContentTitle("La cartolina del giro è pronta")
            .setContentText("${TftPanel.kmText(km)} km. Tocca per vederla e mandarla al gruppo.").setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, NOTE_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
        LogBus.log("[GIRO] card ready: ${TftPanel.kmText(km)} km, ${line.size} points")
    }

    // ---------- the picture ----------

    /** The finished card, from the page: to the friends. */
    fun share(ctx: Context, jpeg: ByteArray, name: String = "Plancia_giro", title: String = "Manda la cartolina") {
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, "$name.jpg").apply { writeBytes(jpeg) }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri("", uri)
        ctx.startActivity(Intent.createChooser(send, title))
        LogBus.log("[GIRO] $name shared")
    }

    /** The finished card, in the phone's gallery: Pictures/Plancia. */
    fun toGallery(ctx: Context, jpeg: ByteArray, kind: String = "giro"): Boolean {
        val name = "Plancia_${kind}_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(java.util.Date())}.jpg"
        val cr = ctx.contentResolver; var uri: android.net.Uri? = null
        return try {
            val v = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg"); put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Plancia"); put(MediaStore.Images.Media.IS_PENDING, 1) }
            uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
            (cr.openOutputStream(uri) ?: throw java.io.IOException("no stream")).use { it.write(jpeg) }
            cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            LogBus.log("[GIRO] card saved in the gallery"); true
        } catch (e: Exception) { LogBus.log("[GIRO] card not saved: $e"); uri?.let { try { cr.delete(it, null, null) } catch (_: Exception) {} }; false }
    }
}
