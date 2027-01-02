// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * «Temi da scambiare»: how «Solo strumenti» looks, as one picture to send to the group. The page draws it
 * (assets/tft/tema.js): the preview, the name, the clean photo and a small code with colours, boxes and background. Who gets
 * it shares it to Plancia, and has the same theme. No server, no account: the picture is the theme.
 */
internal object TftTheme {
    private const val PREFS = "tft_theme"
    /** In the intent: something has been shared to Plancia and is waiting in [inbox]. */
    const val EXTRA_IN = "plancia_arrivo"
    private const val MAX_IN = 40L * 1024 * 1024

    private const val HEAD = "TEMA1"
    private val CODE = Regex("$HEAD([PMCTGX])([0-9A-F]{6})?([TRL])([SPF])([0-9A-Z]{4})")
    private val LOOKS = mapOf('P' to "plancia", 'M' to "mare", 'C' to "corsa", 'T' to "tramonto", 'G' to "giorno", 'X' to "tuo")
    private val FRAMES = mapOf('T' to "tecnico", 'R' to "tondo", 'L' to "linea")
    private val BACKS = mapOf('S' to "tramonto", 'P' to "tinta", 'F' to "foto")
    /** The place in this list is what the code says: new boxes go at the end. */
    private val CELLS = listOf("ora", "km", "sella", "media", "velocita", "batteria", "fuori", "pioggia", "tramonto", "altitudine", "direzione", "piega", "totali", "tagliando", "niente")

    // Where things are in the picture, 1080 points wide: the same numbers as in tema.js.
    private const val W = 1080f
    private const val H = 1350f
    private val PHOTO = RectF(40f, 833f, 1040f, 1286f)
    private const val QR_X = 851f
    private const val QR_Y = 626f
    private const val QR_SIDE = 168f

    class Theme(val look: String, val tint: String, val frame: String, val back: String, val cells: List<String>)

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "tft-theme").apply { isDaemon = true } }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun inbox(ctx: Context) = File(ctx.cacheDir, "arrivo.jpg")
    /** The photo of the theme that has arrived, while the rider decides. */
    fun photo(ctx: Context) = File(ctx.filesDir, "tft_tema.jpg")

    /** The theme in use, in 20 characters at most ([QrEncoder]). */
    private fun code(l: JSONObject, cells: List<String>): String {
        fun key(m: Map<Char, String>, v: String) = m.entries.first { it.value == v }.key
        val look = key(LOOKS, l.getString("theme"))
        return HEAD + look + (if (look == 'X') l.getString("tint").removePrefix("#").uppercase() else "") + key(FRAMES, l.getString("frame")) + key(BACKS, l.getString("back")) +
            cells.take(4).joinToString("") { CELLS.indexOf(it).coerceAtLeast(0).toString(36).uppercase() }
    }

    fun parse(text: String): Theme? {
        val (look, tint, frame, back, cells) = CODE.matchEntire(text.trim())?.destructured ?: return null
        if ((look == "X") != tint.isNotEmpty()) return null
        return Theme(LOOKS.getValue(look[0]), if (tint.isEmpty()) "" else "#$tint", FRAMES.getValue(frame[0]), BACKS.getValue(back[0]), cells.map { CELLS.getOrNull(it.digitToInt(36)) ?: return null })
    }

    /** What the page needs to draw the picture of the theme in use. */
    fun own(ctx: Context): JSONObject {
        val l = TftLook.json(ctx); val cells = TftPanel.cells(ctx, TftPanel.Face.GAUGES).map { it.id }
        val qr = QrEncoder.encodeAlphanumeric(code(l, cells))
        return JSONObject().put("look", l).put("cells", JSONArray(cells)).put("qr", JSONArray(qr?.toRows().orEmpty())).put("by", TftWelcome.name(ctx))
    }

    // ---------- something shared to Plancia ----------

    /** Copies what another app is sharing, while it lets us read it. Not on the main thread. */
    fun receive(ctx: Context, uri: Uri): Boolean = try {
        val f = inbox(ctx); var size = 0L
        (ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("nothing there")).use { i ->
            f.outputStream().use { o -> val buf = ByteArray(64 * 1024); while (true) { val n = i.read(buf); if (n < 0) break; size += n; if (size > MAX_IN) throw java.io.IOException("too large"); o.write(buf, 0, n) } }
        }
        size > 0
    } catch (e: Exception) { LogBus.log("[TEMA] nothing received: ${e.javaClass.simpleName}"); inbox(ctx).delete(); false }

    /** What is in the picture: [theme] with the theme to show to the rider, or [other] when there is none in it. */
    fun read(ctx: Context, from: Uri, theme: (JSONObject) -> Unit, other: () -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val b = try { TftLook.upright(app, from, 2_400) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            if (b == null) { other(); return@execute }
            val reader = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
            reader.process(InputImage.fromBitmap(b, 0)).addOnCompleteListener(io) { t ->
                reader.close()
                val found = if (t.isSuccessful) t.result.orEmpty().firstNotNullOfOrNull { q -> q.rawValue?.let(::parse)?.let { it to q.boundingBox } } else null
                if (found == null) { b.recycle(); other(); return@addOnCompleteListener }
                val (th, box) = found
                photo(app).delete()
                val pic = if (th.back == "foto") try { cut(b, box) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null } else null
                if (pic != null) { photo(app).outputStream().use { pic.compress(Bitmap.CompressFormat.JPEG, 92, it) }; pic.recycle() }
                b.recycle()
                LogBus.log("[TEMA] received: ${th.look} ${th.frame} ${th.back}${if (th.back == "foto" && pic == null) " (photo missing)" else ""}")
                theme(json(th, pic != null))
            }
        }
    }

    private fun json(t: Theme, photo: Boolean) = JSONObject().put("theme", t.look).put("tint", t.tint).put("frame", t.frame)
        .put("back", if (t.back == "foto" && !photo) "tinta" else t.back).put("cells", JSONArray(t.cells)).put("lost", t.back == "foto" && !photo)

    /** The clean photo, out of the picture: chats make it smaller, and a screenshot moves it, but the code tells where it is. */
    private fun cut(b: Bitmap, box: Rect?): Bitmap? {
        val whole = Math.abs(b.height / b.width.toFloat() - H / W) < 0.012f
        val k: Float; val x: Float; val y: Float
        if (whole) { k = b.width / W; x = 0f; y = 0f } else { box ?: return null; k = box.width() / QR_SIDE; x = box.left - QR_X * k; y = box.top - QR_Y * k }
        val edge = (if (whole) 1.5f else 5f) * k
        val r = Rect(Math.round(x + PHOTO.left * k + edge), Math.round(y + PHOTO.top * k + edge), Math.round(x + PHOTO.right * k - edge), Math.round(y + PHOTO.bottom * k - edge))
        if (r.left < 0 || r.top < 0 || r.right > b.width || r.bottom > b.height || r.width() < 300) return null
        return Bitmap.createBitmap(1024, 464, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(b, r, RectF(0f, 0f, 1024f, 464f), Paint(Paint.FILTER_BITMAP_FLAG)) }
    }

    // ---------- on the TFT ----------

    /** The rider wants it: what he had is put aside, and [undo] gives it back. */
    fun use(ctx: Context, t: JSONObject): Boolean {
        val th = Theme(t.getString("theme"), t.optString("tint"), t.getString("frame"), t.getString("back"), t.getJSONArray("cells").let { c -> (0 until c.length()).map { c.getString(it) } })
        if (!prefs(ctx).contains("before")) {
            prefs(ctx).edit().putString("before", JSONObject().put("face", TftPanel.face(ctx).id).put("cells", TftPanel.savedCells(ctx, TftPanel.Face.GAUGES)).put("look", TftLook.keep(ctx)).toString()).apply()
        }
        if (th.back == "foto" && !TftLook.takePhoto(ctx, photo(ctx))) return false
        if (th.look == "tuo") TftLook.set(ctx, "tint", th.tint) else TftLook.set(ctx, "theme", th.look)
        TftLook.set(ctx, "frame", th.frame); TftLook.set(ctx, "back", th.back)
        TftPanel.saveCells(ctx, TftPanel.Face.GAUGES, th.cells.joinToString(","))
        TftPanel.choose(ctx, TftPanel.Face.GAUGES.id); TftPanel.refresh(ctx)
        photo(ctx).delete()
        return true
    }

    fun canUndo(ctx: Context) = prefs(ctx).contains("before")

    fun undo(ctx: Context) {
        val o = try { JSONObject(prefs(ctx).getString("before", null) ?: return) } catch (_: Exception) { return } finally { prefs(ctx).edit().remove("before").apply() }
        TftLook.restore(ctx, o.getJSONObject("look"))
        TftPanel.saveCells(ctx, TftPanel.Face.GAUGES, o.optString("cells").ifEmpty { null })
        TftPanel.choose(ctx, o.getString("face")); TftPanel.refresh(ctx)
    }

    /** He goes on with the new one: what was put aside isn't needed. */
    fun settled(ctx: Context) { if (canUndo(ctx)) { prefs(ctx).edit().remove("before").apply(); TftLook.forgetKept(ctx) } }
}
