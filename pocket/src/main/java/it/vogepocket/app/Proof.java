// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package it.vogepocket.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.location.Address;
import android.location.Geocoder;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** «Salva la prova»: where its files go and the one-page sheet that goes with them. */
final class Proof {
    private static final int W = 595, H = 842, M = 44;   // A4, in points

    private Proof() { }

    static String folder(String name) {
        String clean = name.replaceAll("[^0-9A-Za-z ._-]", "_");
        return "Prove/" + (clean.isEmpty() ? "Prova" : clean);
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format(Locale.ROOT, "%02x", b));
        return out.toString();
    }

    static long size(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[] {MediaStore.MediaColumns.SIZE}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? cursor.getLong(0) : 0;
        } catch (RuntimeException e) { return 0; }
    }

    /** A clip copied while the dashcam was still writing it has no index at the end: no player opens it. */
    static boolean plays(Context context, Uri uri) {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            reader.setDataSource(context, uri);
            String ms = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return ms != null && Long.parseLong(ms) > 0;
        } catch (RuntimeException e) {
            return false;
        } finally {
            try { reader.release(); } catch (Exception ignored) { }
        }
    }

    /** The street, if the phone has Internet: a few seconds at most, it is only a help next to the coordinates. */
    private static String street(Context context, double lat, double lon) {
        if (!Geocoder.isPresent()) return "";
        ExecutorService one = Executors.newSingleThreadExecutor();
        try {
            Future<String> ask = one.submit(() -> {
                @SuppressWarnings("deprecation") List<Address> found = new Geocoder(context, Locale.ITALY).getFromLocation(lat, lon, 1);
                String line = found == null || found.isEmpty() ? null : found.get(0).getAddressLine(0);
                return line == null ? "" : line;
            });
            return ask.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return "";
        } finally {
            one.shutdownNow();
        }
    }

    private static final class Sheet {
        final PdfDocument pdf = new PdfDocument();
        final Typeface title, bold, plain = Typeface.create("sans-serif", Typeface.NORMAL), mono = Typeface.MONOSPACE;
        PdfDocument.Page page;
        Canvas c;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float y;
        int pages;

        Sheet(Context context) {
            title = font(context, "fonts/barlow-condensed-800-italic.ttf");
            bold = font(context, "fonts/inter-700.ttf");
            turn();
        }

        private static Typeface font(Context context, String path) {
            try { return Typeface.createFromAsset(context.getAssets(), path); } catch (RuntimeException e) { return Typeface.DEFAULT_BOLD; }
        }

        void turn() {
            if (page != null) pdf.finishPage(page);
            page = pdf.startPage(new PdfDocument.PageInfo.Builder(W, H, ++pages).create());
            c = page.getCanvas();
            p.setColor(0xFF6B7772); p.setTypeface(plain); p.setTextSize(8);
            c.drawText("Scheda creata da Plancia, app indipendente per SR450X · pagina " + pages, M, H - 26, p);
            y = M;
        }

        void room(float needed) { if (y + needed > H - 46) turn(); }

        void text(String text, Typeface face, float size, int color, float gap) {
            p.setTypeface(face); p.setTextSize(size); p.setColor(color);
            for (String part : text.split("\n", -1)) {
                List<String> lines = new ArrayList<>();
                StringBuilder line = new StringBuilder();
                for (String word : part.split(" ")) {
                    while (p.measureText(word) > W - 2 * M) {      // a word longer than the line
                        int n = p.breakText(word, true, W - 2 * M, null);
                        if (line.length() > 0) { lines.add(line.toString()); line.setLength(0); }
                        lines.add(word.substring(0, n)); word = word.substring(n);
                    }
                    String longer = line.length() == 0 ? word : line + " " + word;
                    if (p.measureText(longer) > W - 2 * M) { lines.add(line.toString()); line.setLength(0); line.append(word); }
                    else { line.setLength(0); line.append(longer); }
                }
                lines.add(line.toString());
                for (String one : lines) {
                    room(size * 1.4f);
                    p.setTypeface(face); p.setTextSize(size); p.setColor(color);
                    y += size * 1.05f; c.drawText(one, M, y, p); y += size * 0.35f;
                }
            }
            y += gap;
        }

        /** Small print at the right end of the line just written: the file's fingerprint next to its name. */
        void beside(String text) {
            p.setTypeface(mono); p.setTextSize(6.4f); p.setColor(0xFF6B7772);
            c.drawText(text, W - M - p.measureText(text), y - 3.2f, p);
            y += 5;
        }

        void head(String text) {
            room(46);
            y += 10;
            p.setColor(0xFFC4F03B); c.drawRect(M, y, M + 26, y + 4, p);
            y += 10;
            text(text, bold, 12, 0xFF0A0E0D, 3);
        }
    }

    /**
     * {folder, when, moment, lat, lon, accuracy, vehicle, notes, files:[{name,cam,time,size,sha}], failed, clock, old}
     * → {ok, uri, place}
     */
    static String sheet(Context context, JSONObject in) throws Exception {
        String place = in.optString("place");
        boolean where = in.has("lat") && in.has("lon");
        double lat = in.optDouble("lat"), lon = in.optDouble("lon");
        if (where && place.isEmpty()) place = street(context, lat, lon);

        Sheet s = new Sheet(context);
        s.text("SCHEDA DELLA PROVA", s.title, 34, 0xFF0A0E0D, 0);
        s.text("Filmati della dashcam salvati il " + in.optString("when") + ".", s.plain, 11, 0xFF3A4541, 6);

        s.head("Quando");
        s.text(in.optString("moment"), s.plain, 11, 0xFF1B2420, 2);
        if (!in.optString("clock").isEmpty()) s.text(in.optString("clock"), s.plain, 9.5f, 0xFF6B7772, 2);

        s.head("Dove");
        if (where) {
            if (!place.isEmpty()) s.text(place, s.plain, 11, 0xFF1B2420, 1);
            s.text(String.format(Locale.ROOT, "%.6f, %.6f", lat, lon) + (in.optInt("accuracy") > 0 ? "  (precisione circa " + in.optInt("accuracy") + " m)" : ""), s.plain, 11, 0xFF1B2420, 1);
            s.text(String.format(Locale.ROOT, "https://maps.google.com/?q=%.6f,%.6f", lat, lon), s.plain, 9.5f, 0xFF2B5DA8, 1);
            s.text("È la posizione del telefono quando è stato premuto «Salva la prova».", s.plain, 9.5f, 0xFF6B7772, 2);
        } else s.text("Posizione non rilevata.", s.plain, 11, 0xFF1B2420, 2);

        if (!in.optString("vehicle").isEmpty()) { s.head("Veicolo"); s.text(in.optString("vehicle"), s.plain, 11, 0xFF1B2420, 2); }
        s.head("Note");
        s.text(in.optString("notes").trim().isEmpty() ? "Nessuna nota." : in.optString("notes").trim(), s.plain, 11, 0xFF1B2420, 2);

        JSONArray files = in.optJSONArray("files");
        int n = files == null ? 0 : files.length();
        s.head(n == 1 ? "1 filmato" : n + " filmati");
        for (int i = 0; i < n; i++) {
            JSONObject f = files.getJSONObject(i);
            s.room(32);
            s.text(("rear".equals(f.optString("cam")) ? "Posteriore" : "Anteriore") + " · " + f.optString("time") + " · " + f.optString("mb"), s.bold, 10, 0xFF1B2420, 0);
            s.text(f.optString("name"), s.plain, 9, 0xFF3A4541, 0);
            s.beside("SHA-256 " + f.optString("sha"));
        }
        if (!in.optString("failed").isEmpty()) s.text(in.optString("failed"), s.plain, 9.5f, 0xFF6B7772, 4);
        s.text("Gli orari dei filmati sono quelli dell'orologio della dashcam. L'impronta SHA-256 cambia se un file viene modificato: "
                + "serve a mostrare che i filmati sono ancora quelli salvati da Plancia. Questa scheda è un promemoria, non un atto ufficiale.", s.plain, 9, 0xFF6B7772, 0);
        s.pdf.finishPage(s.page);

        ContentResolver resolver = context.getContentResolver();
        String old = in.optString("old");
        if (old.startsWith("content://media/")) try { resolver.delete(Uri.parse(old), null, null); } catch (RuntimeException ignored) { }
        Uri uri = DvrDownloads.save(resolver, "Scheda della prova.pdf", "application/pdf", folder(in.getString("folder")), s.pdf::writeTo);
        s.pdf.close();
        return new JSONObject().put("ok", true).put("uri", uri.toString()).put("place", place).toString();
    }
}
