// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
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
            .put("undo", TftTheme.canUndo(ctx))
            .put("edit", if (File(ctx.filesDir, WHOLE).isFile) prefs(ctx).getString("edit", "") else "")

        // ---------- the rider's own picture, behind «Solo strumenti» ----------

        private fun file(ctx: Context) = File(ctx.filesDir, PHOTO)
        /** Changes with the picture: the screen is drawn again. */
        fun photoMark(ctx: Context): Long = if (back(ctx) == Back.PHOTO) file(ctx).lastModified() else 0L
        fun photo(ctx: Context): Bitmap? = try { BitmapFactory.decodeFile(file(ctx).path) } catch (_: Exception) { null }

        /**
         * A picture from the gallery, upright and no larger than a phone can move under a finger: the page cuts it to the
         * shape of the TFT (assets/tft/sfondo.js) and gives the result to [savePhoto]. Nothing changes on the TFT until then.
         * Answers with the faces in it, so that the page doesn't cut them off; null when the picture can't be read.
         */
        fun openPhoto(ctx: Context, uri: Uri): String? = try {
            val out = upright(ctx, uri, LARGE)
            if (keep(ctx, FRESH) { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }) faces(out) else null
        } catch (e: Exception) { LogBus.log("[PANEL] picture not read: ${e.javaClass.simpleName}"); null }
        catch (e: OutOfMemoryError) { LogBus.log("[PANEL] picture too large"); null }

        /** Where the faces are, by Android itself and on the phone: [[x, y, distance between the eyes], …], as fractions. Not who. */
        private fun faces(b: Bitmap): String = try {
            val k = 640f / maxOf(b.width, b.height); val w = maxOf(2, (b.width * k).toInt() and 1.inv()); val h = maxOf(2, (b.height * k).toInt() and 1.inv())
            val small = Bitmap.createScaledBitmap(b, w, h, true).copy(Bitmap.Config.RGB_565, false)
            val found = arrayOfNulls<android.media.FaceDetector.Face>(6); val n = android.media.FaceDetector(w, h, found.size).findFaces(small, found)
            val at = android.graphics.PointF()
            found.take(n).filterNotNull().filter { it.confidence() >= 0.45f && it.eyesDistance() > w * 0.02f }.joinToString(",", "[", "]") { it.getMidPoint(at); "[${at.x / w},${at.y / h},${it.eyesDistance() / w}]" }
        } catch (_: Exception) { "[]" } catch (_: OutOfMemoryError) { "[]" }

        /** A picture from the gallery the way it was seen when it was taken, its long side no more than [large]. */
        fun upright(ctx: Context, uri: Uri, large: Int): Bitmap {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, size) }
            val o = BitmapFactory.Options().apply { inSampleSize = 1; while (maxOf(size.outWidth, size.outHeight) / (inSampleSize * 2) >= large) inSampleSize *= 2 }
            val all = ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, o) } ?: throw IllegalArgumentException("not a picture")
            val m = Matrix()
            when (exif(ctx, uri) { it.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }) {
                2 -> m.postScale(-1f, 1f); 3 -> m.postRotate(180f); 4 -> m.postScale(1f, -1f); 5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }
                6 -> m.postRotate(90f); 7 -> { m.postRotate(270f); m.postScale(-1f, 1f) }; 8 -> m.postRotate(270f)
            }
            val k = minOf(1f, large / maxOf(all.width, all.height).toFloat()); m.postScale(k, k)
            return Bitmap.createBitmap(all, 0, 0, all.width, all.height, m, true)
        }

        /** When a picture was taken, in milliseconds by the phone's clock; 0 when it doesn't say. */
        fun takenAt(ctx: Context, uri: Uri): Long {
            val t = exif(ctx, uri) { it.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL) ?: it.getAttribute(android.media.ExifInterface.TAG_DATETIME) } ?: return 0L
            return try { java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.ROOT).parse(t)?.time ?: 0L } catch (_: Exception) { 0L }
        }

        private fun <T> exif(ctx: Context, uri: Uri, read: (android.media.ExifInterface) -> T): T? =
            try { ctx.contentResolver.openInputStream(uri)?.use { read(android.media.ExifInterface(it)) } } catch (_: Exception) { null }

        /** What the page shows while the picture is being placed: the one just chosen, or the one behind the background in use. */
        fun photoFile(ctx: Context, fresh: Boolean): File? =
            (if (fresh) listOf(FRESH) else listOf(WHOLE, PHOTO)).map { File(ctx.filesDir, it) }.firstOrNull { it.isFile }

        /** The finished background, [W] × [H], and how it was made ([edit]: the page's own words, to go on from there). */
        fun savePhoto(ctx: Context, jpeg: ByteArray, edit: String, fresh: Boolean): Boolean = try {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, size)
            require(size.outWidth == W && size.outHeight == H) { "${size.outWidth}x${size.outHeight}" }
            if (fresh) File(ctx.filesDir, FRESH).renameTo(File(ctx.filesDir, WHOLE))
            prefs(ctx).edit().putString("edit", JSONObject(edit).toString()).apply()
            keep(ctx, PHOTO) { it.write(jpeg); true } && set(ctx, "back", Back.PHOTO.id)
        } catch (e: Exception) { LogBus.log("[PANEL] background not saved: $e"); false }

        // ---------- «Temi da scambiare» ----------

        private val KEYS = listOf("theme", "frame", "back", "edit")
        private fun aside(ctx: Context, name: String) = File(ctx.filesDir, "$name.prima")

        /** The look as it is now, its pictures included: [restore] gives it back. */
        fun keep(ctx: Context): JSONObject {
            for (n in listOf(PHOTO, WHOLE)) { val f = File(ctx.filesDir, n); if (f.isFile) f.copyTo(aside(ctx, n), overwrite = true) else aside(ctx, n).delete() }
            val o = JSONObject().put("tint", prefs(ctx).getInt("tint", FIRST_TINT)); for (k in KEYS) prefs(ctx).getString(k, null)?.let { o.put(k, it) }
            return o
        }

        fun restore(ctx: Context, o: JSONObject) {
            for (n in listOf(PHOTO, WHOLE)) { val f = File(ctx.filesDir, n); f.delete(); aside(ctx, n).let { if (it.isFile && it.renameTo(f)) f.setLastModified(System.currentTimeMillis()) } }
            val e = prefs(ctx).edit().putInt("tint", o.optInt("tint", FIRST_TINT)); for (k in KEYS) if (o.has(k)) e.putString(k, o.getString(k)) else e.remove(k)
            e.apply(); LogBus.log("[PANEL] the look of before is back")
        }

        fun forgetKept(ctx: Context) { for (n in listOf(PHOTO, WHOLE)) aside(ctx, n).delete() }

        /** A background already in the right shape, from a theme. */
        fun takePhoto(ctx: Context, from: File): Boolean = try {
            from.copyTo(File(ctx.filesDir, PHOTO), overwrite = true); File(ctx.filesDir, WHOLE).delete(); prefs(ctx).edit().remove("edit").apply(); true
        } catch (e: Exception) { LogBus.log("[PANEL] theme's photo not taken: $e"); false }

        /** The background as it goes on the TFT, without the instruments. */
        fun finished(ctx: Context): File? = file(ctx).takeIf { it.isFile }

        private fun keep(ctx: Context, name: String, write: (java.io.OutputStream) -> Boolean): Boolean {
            val part = File(ctx.filesDir, "$name.part")
            return part.outputStream().use(write) && part.renameTo(File(ctx.filesDir, name))
        }

        private const val WHOLE = "tft_sfondo_intera.jpg"
        private const val FRESH = "tft_sfondo_nuova.jpg"
        private const val LARGE = 2600
        private const val W = 1024
        private const val H = 464
    }
}
