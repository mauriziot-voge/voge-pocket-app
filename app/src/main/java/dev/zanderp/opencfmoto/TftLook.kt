// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import org.json.JSONObject
import java.io.File

/** The colours of «Il tuo quadro». */
internal class TftLook(
    val id: String, val accent: Int, val ground: Int, val tile: Int, val rule: Int, val ink: Int, val muted: Int,
    /** The part of a gauge that isn't lit. */
    val track: Int = rule,
    val light: Boolean = false,
) {
    val amber = if (light) 0xFFB06A00.toInt() else 0xFFFFC24B.toInt()
    val blue = if (light) 0xFF1C6FC4.toInt() else 0xFF60B2FF.toInt()
    val cloud = if (light) 0xFF8FA39A.toInt() else 0xFFD6E0DA.toInt()

    /** How the boxes are drawn. */
    enum class Frame(val id: String) { TECH("tecnico"), ROUND("tondo"), LINE("linea") }

    /** What «Solo strumenti» has behind it. */
    enum class Back(val id: String) { SUNSET("tramonto"), PLAIN("tinta"), PHOTO("foto") }

    companion object {
        private fun c(hex: Long) = (0xFF000000L or hex).toInt()
        val PLANCIA = TftLook("plancia", c(0xC4F03B), c(0x0C120E), c(0x131B17), c(0x2C3A30), c(0xFFFFFF), c(0xAABAB0), track = c(0x263029))
        private val ALL = listOf(
            PLANCIA,
            TftLook("mare", c(0x3CD3F2), c(0x06121B), c(0x0B1E2B), c(0x1F4257), c(0xFFFFFF), c(0xA3BECD)),
            TftLook("corsa", c(0xFF5545), c(0x120A0A), c(0x1E1111), c(0x4E2826), c(0xFFFFFF), c(0xCDB4B1)),
            TftLook("tramonto", c(0xFFB340), c(0x140E08), c(0x21180E), c(0x4D3A20), c(0xFFFFFF), c(0xD2C1A8)),
            TftLook("giorno", c(0x1B7F3B), c(0xDDE3DA), c(0xFFFFFF), c(0xBCC7BB), c(0x0E1512), c(0x4C5A52), light = true),
        )
        private const val OWN = "tuo"
        private const val PREFS = "tft_look"
        private const val FIRST_TINT = 0xFF4DA3FF.toInt()
        private const val PHOTO = "tft_sfondo.jpg"

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        /** The rider's own colour: everything else takes its shade. */
        private fun own(tint: Int): TftLook {
            val h = FloatArray(3); Color.colorToHSV(tint, h)
            val s = h[1]                                            // white or grey stays grey
            fun shade(sat: Float, v: Float) = Color.HSVToColor(floatArrayOf(h[0], sat * s, v))
            return TftLook("$OWN${Integer.toHexString(tint)}", tint or 0xFF000000.toInt(), shade(0.62f, 0.085f), shade(0.58f, 0.145f), shade(0.55f, 0.31f), 0xFFFFFFFF.toInt(), shade(0.18f, 0.79f))
        }

        @Volatile private var kept: TftLook? = null
        fun now(ctx: Context): TftLook {
            val id = prefs(ctx).getString("theme", null)
            if (id != OWN) return ALL.firstOrNull { it.id == id } ?: PLANCIA
            val tint = prefs(ctx).getInt("tint", FIRST_TINT)
            return kept?.takeIf { it.accent == tint or 0xFF000000.toInt() } ?: own(tint).also { kept = it }
        }

        fun frame(ctx: Context) = prefs(ctx).getString("frame", null).let { id -> Frame.entries.firstOrNull { it.id == id } } ?: Frame.TECH
        fun back(ctx: Context) = (prefs(ctx).getString("back", null).let { id -> Back.entries.firstOrNull { it.id == id } } ?: Back.SUNSET)
            .let { if (it == Back.PHOTO && !file(ctx).isFile) Back.SUNSET else it }

        /** theme, tint, frame or back: false when the page asks for something that isn't there. */
        fun set(ctx: Context, what: String, value: String): Boolean {
            val e = prefs(ctx).edit()
            when (what) {
                "theme" -> if (value == OWN || ALL.any { it.id == value }) e.putString("theme", value) else return false
                "tint" -> e.putInt("tint", (value.removePrefix("#").toIntOrNull(16) ?: return false) or 0xFF000000.toInt()).putString("theme", OWN)
                "frame" -> if (Frame.entries.any { it.id == value }) e.putString("frame", value) else return false
                "back" -> if (Back.entries.any { it.id == value } && (value != Back.PHOTO.id || file(ctx).isFile)) e.putString("back", value) else return false
                else -> return false
            }
            e.apply()
            LogBus.log("[PANEL] $what: $value")
            return true
        }

        fun json(ctx: Context): JSONObject = JSONObject().put("theme", if (prefs(ctx).getString("theme", null) == OWN) OWN else now(ctx).id)
            .put("tint", String.format("#%06X", prefs(ctx).getInt("tint", FIRST_TINT) and 0xFFFFFF))
            .put("frame", frame(ctx).id).put("back", back(ctx).id).put("photo", file(ctx).isFile)

        // ---------- the rider's own picture, behind «Solo strumenti» ----------

        private fun file(ctx: Context) = File(ctx.filesDir, PHOTO)
        /** Changes with the picture: the screen is drawn again. */
        fun photoMark(ctx: Context): Long = if (back(ctx) == Back.PHOTO) file(ctx).lastModified() else 0L
        fun photo(ctx: Context): Bitmap? = try { BitmapFactory.decodeFile(file(ctx).path) } catch (_: Exception) { null }

        /** Takes a picture from the gallery: cut to the shape of the TFT around its middle, and kept in the app only. */
        fun takePhoto(ctx: Context, uri: Uri): Boolean = try {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, size) }
            val o = BitmapFactory.Options().apply { inSampleSize = 1; while (minOf(size.outWidth, size.outHeight) / (inSampleSize * 2) >= W) inSampleSize *= 2 }
            val all = ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, o) } ?: throw IllegalArgumentException("not a picture")
            val turn = try { ctx.contentResolver.openInputStream(uri)?.use {
                when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) { 3, 4 -> 180; 5, 6 -> 90; 7, 8 -> 270; else -> 0 }
            } ?: 0 } catch (_: Exception) { 0 }
            val flat = turn % 180 == 0; val iw = if (flat) all.width else all.height; val ih = if (flat) all.height else all.width
            val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); val c = Canvas(out)
            val k = maxOf(W / iw.toFloat(), H / ih.toFloat())
            c.translate(W / 2f, H / 2f); c.rotate(turn.toFloat()); c.scale(k, k)
            c.drawBitmap(all, null, RectF(-all.width / 2f, -all.height / 2f, all.width / 2f, all.height / 2f), Paint(Paint.FILTER_BITMAP_FLAG))
            val part = File(ctx.filesDir, "$PHOTO.part")
            part.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            all.recycle(); out.recycle()
            part.renameTo(file(ctx)) && set(ctx, "back", Back.PHOTO.id)
        } catch (e: Exception) { LogBus.log("[PANEL] picture not taken: ${e.javaClass.simpleName}"); false }

        private const val W = 1024
        private const val H = 464
    }
}
