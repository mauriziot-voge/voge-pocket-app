// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.Manifest;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Methods the web interface can call as window.VogeNative. */
final class Bridge {
    private final MainActivity activity;
    private final Map<String, Pending> files = new HashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();

    private static final class Pending {
        final Uri uri;
        final OutputStream out;
        final String name;
        Pending(Uri uri, OutputStream out, String name) { this.uri = uri; this.out = out; this.name = name; }
    }

    Bridge(MainActivity activity) {
        this.activity = activity;
    }

    static String quote(String value) {
        return JSONObject.quote(value == null ? "" : value);
    }

    static String versionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return info.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "3";
        }
    }

    private static String error(String message) {
        try { return new JSONObject().put("ok", false).put("error", message).toString(); }
        catch (Exception e) { return "{\"ok\":false}"; }
    }

    // ---------- app ----------
    @JavascriptInterface public String appInfo() {
        try {
            long build = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).getLongVersionCode();
            return new JSONObject().put("version", versionName(activity)).put("build", build).put("sdk", Build.VERSION.SDK_INT)
                    .put("device", Build.MANUFACTURER + " " + Build.MODEL).toString();
        } catch (Exception e) { return "{}"; }
    }

    @JavascriptInterface public void setTheme(String color, String mode) {
        int parsed;
        try { parsed = Color.parseColor(color); } catch (IllegalArgumentException e) { parsed = 0xFF0A0E0D; }
        final int background = parsed;
        activity.runOnUiThread(() -> activity.applyTheme(background, "light".equals(mode)));
    }

    @JavascriptInterface public String systemDark() {
        return activity.systemDark() ? "1" : "0";
    }

    @JavascriptInterface public void haptic(String kind) {
        activity.runOnUiThread(() -> activity.web.performHapticFeedback(
                "success".equals(kind) && Build.VERSION.SDK_INT >= 30 ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.KEYBOARD_TAP));
    }

    @JavascriptInterface public void keepScreenOn(String on) {
        activity.runOnUiThread(() -> activity.keepScreenOn("true".equals(on)));
    }

    @JavascriptInterface public void setLandscape(String on) {
        activity.runOnUiThread(() -> activity.setLandscape("true".equals(on)));
    }

    @JavascriptInterface public void openExternal(String url) {
        activity.runOnUiThread(() -> activity.openExternal(Uri.parse(url)));
    }

    @JavascriptInterface public void dial(String number) {
        String clean = number == null ? "" : number.replaceAll("[^+0-9]", "");
        if (clean.isEmpty()) return;
        activity.runOnUiThread(() -> activity.openExternal(Uri.parse("tel:" + clean)));
    }

    @JavascriptInterface public void copyText(String text) {
        activity.runOnUiThread(() -> {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("Plancia", text));
        });
    }

    @JavascriptInterface public void shareText(String text, String title) {
        activity.runOnUiThread(() -> {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, text);
            if (title != null && !title.isEmpty()) send.putExtra(Intent.EXTRA_SUBJECT, title);
            activity.startActivity(Intent.createChooser(send, "Condividi"));
        });
    }

    @JavascriptInterface public void shareUri(String uri, String mime) {
        if (uri == null || !uri.startsWith("content://")) return;
        activity.runOnUiThread(() -> {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime == null || mime.isEmpty() ? "*/*" : mime);
            send.putExtra(Intent.EXTRA_STREAM, Uri.parse(uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, "Condividi");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(chooser);
        });
    }

    /** Several files at once, e.g. the sheet of a proof and its clips. */
    @JavascriptInterface public void shareUris(String json, String mime) {
        java.util.ArrayList<Uri> list = new java.util.ArrayList<>();
        try {
            org.json.JSONArray all = new org.json.JSONArray(json);
            for (int i = 0; i < all.length() && i < 60; i++) if (all.getString(i).startsWith("content://")) list.add(Uri.parse(all.getString(i)));
        } catch (org.json.JSONException e) { return; }
        if (list.isEmpty()) return;
        activity.runOnUiThread(() -> {
            Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE);
            send.setType(mime == null || mime.isEmpty() ? "*/*" : mime);
            send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, list);
            android.content.ClipData clip = android.content.ClipData.newRawUri("", list.get(0));
            for (int i = 1; i < list.size(); i++) clip.addItem(new android.content.ClipData.Item(list.get(i)));
            send.setClipData(clip);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(send, "Condividi"));
        });
    }

    @JavascriptInterface public void viewUri(String uri, String mime) {
        if (uri == null || !uri.startsWith("content://")) return;
        activity.runOnUiThread(() -> {
            try { activity.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
            catch (android.content.ActivityNotFoundException none) { shareUri(uri, mime); }
        });
    }

    @JavascriptInterface public void printPage(String title) {
        activity.runOnUiThread(() -> {
            PrintManager printer = activity.getSystemService(PrintManager.class);
            if (printer == null) return;
            String name = title == null || title.isEmpty() ? "Plancia" : title;
            PrintDocumentAdapter adapter = activity.web.createPrintDocumentAdapter(name);
            printer.print(name, adapter, new PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build());
        });
    }

    @JavascriptInterface public void armChooser(String json) {
        List<Uri> uris = new ArrayList<>();
        try {
            JSONArray list = new JSONArray(json);
            for (int i = 0; i < list.length() && i < 40; i++) {
                String value = list.getString(i);
                if (value.startsWith("content://")) uris.add(Uri.parse(value));
            }
        } catch (Exception ignored) { }
        activity.arm(uris);
    }

    @JavascriptInterface public void playVideo(String json) {
        try {
            JSONObject item = new JSONObject(json);
            String name = item.optString("title", "Filmato");
            String uri = item.optString("uri", "");
            String path = item.optString("path", "");
            Intent intent;
            if (uri.startsWith("content://")) intent = PlayerActivity.forUri(activity, uri, name);
            else if (path.startsWith("/SD/")) intent = PlayerActivity.forDashcam(activity, path, name);
            else return;
            activity.runOnUiThread(() -> activity.startActivity(intent));
        } catch (Exception ignored) { }
    }

    @JavascriptInterface public String openLicense() {
        return "";
    }

    // ---------- files saved in Download/Plancia (the name of the app since 4.0) ----------
    @JavascriptInterface public synchronized String fileBegin(String name, String mime, String folder) {
        String clean = name == null ? "" : name.replaceAll("[^A-Za-z0-9 ._()-]", "_");
        if (clean.isEmpty() || clean.length() > 120) return "ERR:nome del file non valido";
        String sub = folder == null ? "" : folder.replaceAll("[^A-Za-z0-9 _-]", "");
        ContentResolver resolver = activity.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, clean);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Plancia" + (sub.isEmpty() ? "" : "/" + sub));
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        try {
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return "ERR:Android non riesce a preparare il file";
            OutputStream out = resolver.openOutputStream(uri, "w");
            if (out == null) { resolver.delete(uri, null, null); return "ERR:impossibile scrivere il file"; }
            String id = "f" + sequence.incrementAndGet();
            files.put(id, new Pending(uri, out, clean));
            return id;
        } catch (Exception e) {
            return "ERR:salvataggio non disponibile";
        }
    }

    @JavascriptInterface public synchronized String fileAppend(String id, String base64) {
        Pending file = files.get(id);
        if (file == null) return "error";
        try {
            file.out.write(Base64.decode(base64, Base64.DEFAULT));
            return "ok";
        } catch (IOException | IllegalArgumentException e) {
            return "error";
        }
    }

    @JavascriptInterface public synchronized void fileAbort(String id) {
        Pending file = files.remove(id);
        if (file == null) return;
        try { file.out.close(); } catch (IOException ignored) { }
        activity.getContentResolver().delete(file.uri, null, null);
    }

    @JavascriptInterface public synchronized String fileFinish(String id) {
        Pending file = files.remove(id);
        if (file == null) return error("file non trovato");
        try {
            file.out.close();
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            activity.getContentResolver().update(file.uri, ready, null, null);
            return new JSONObject().put("ok", true).put("uri", file.uri.toString()).put("name", file.name).toString();
        } catch (Exception e) {
            activity.getContentResolver().delete(file.uri, null, null);
            return error("salvataggio non completato");
        }
    }

    // ---------- parking timer ----------
    @JavascriptInterface public void timerSet(String end, String start) {
        try {
            long endMs = Long.parseLong(end), startMs = Long.parseLong(start);
            if (endMs > System.currentTimeMillis()) TimerAlarm.schedule(activity, endMs, startMs);
            else TimerAlarm.cancel(activity);
        } catch (NumberFormatException ignored) { }
    }

    @JavascriptInterface public void deadlinesSet(String json) {
        DeadlineAlarm.update(activity, json);
    }

    // ---------- the scooter's kilometres ----------
    @JavascriptInterface public String odo() {
        try {
            Tft.Link link = Tft.link;
            return new JSONObject(Odometer.json(activity)).put("always", activity.hasLocation() && (link == null || link.alwaysPosition())).toString();
        } catch (Exception e) { return "{}"; }
    }

    /** What the scooter shows, written by the rider (-1: nothing), and whether Plancia goes on counting. */
    @JavascriptInterface public void odoSet(String km, String on) {
        try { Odometer.set(activity, Double.parseDouble(km), "true".equals(on)); } catch (NumberFormatException ignored) { return; }
        Tft.Link link = Tft.link;
        if (link != null) link.countChanged();
    }

    /** First the position, then «always», which Android gives separately. */
    @JavascriptInterface public void odoPosition() {
        activity.runOnUiThread(() -> {
            Tft.Link link = Tft.link;
            if (!activity.hasLocation()) activity.requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, MainActivity.REQ_GEO);
            else if (link != null) link.askAlways(activity);
        });
    }

    @JavascriptInterface public void timerCancel() {
        TimerAlarm.cancel(activity);
    }

    @JavascriptInterface public String notifyStatus() {
        NotificationManager notifications = activity.getSystemService(NotificationManager.class);
        boolean allowed = notifications != null && notifications.areNotificationsEnabled();
        if (Build.VERSION.SDK_INT >= 33) allowed &= activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean exact = true;
        if (Build.VERSION.SDK_INT >= 31) {
            AlarmManager alarms = activity.getSystemService(AlarmManager.class);
            exact = alarms != null && alarms.canScheduleExactAlarms();
        }
        return "{\"notifications\":" + allowed + ",\"exact\":" + exact + "}";
    }

    @JavascriptInterface public void requestNotify() {
        activity.runOnUiThread(() -> {
            if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, MainActivity.REQ_NOTIFY);
            } else {
                openNotifySettings();
            }
        });
    }

    @JavascriptInterface public void requestExact() {
        if (Build.VERSION.SDK_INT < 31) return;
        activity.runOnUiThread(() -> {
            try {
                activity.startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + activity.getPackageName())));
            } catch (Exception ignored) { }
        });
    }

    @JavascriptInterface public void openNotifySettings() {
        activity.runOnUiThread(() -> {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
            try { activity.startActivity(intent); } catch (Exception ignored) { }
        });
    }

    // ---------- Android Auto on the TFT ----------
    @JavascriptInterface public String tftState() {
        Tft.Link link = Tft.link;
        return link == null ? "null" : link.state();
    }

    @JavascriptInterface public void tftOpen() {
        activity.runOnUiThread(() -> {
            Tft.Link link = Tft.link;
            if (link == null) return;
            activity.dashcam.freeForTft();
            link.open(activity);
        });
    }

    @JavascriptInterface public void tftReleaseCam() {
        activity.runOnUiThread(() -> { Tft.Link link = Tft.link; if (link != null) link.releaseCamera(); });
    }

    /** The nickname of the profile: the TFT says hello with it. */
    @JavascriptInterface public void riderName(String name) {
        Tft.Link link = Tft.link;
        if (link != null && name != null) link.riderName(name);
    }

    /** Where the scooter was left, saved when the link with the TFT ended. */
    @JavascriptInterface public String autoPark() {
        Tft.Link link = Tft.link;
        return link == null ? "null" : link.autoPark();
    }

    @JavascriptInterface public void autoParkSet(String on) {
        Tft.Link link = Tft.link;
        if (link == null) return;
        link.setAutoPark("true".equals(on));
        if ("true".equals(on)) activity.runOnUiThread(() -> {
            if (!activity.hasLocation()) activity.requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, MainActivity.REQ_GEO);
        });
    }

    // ---------- dashcam ----------
    @JavascriptInterface public String dcStatus() { return activity.dashcam.status(); }
    @JavascriptInterface public void dcOpenWifi() { activity.runOnUiThread(activity.dashcam::openWifi); }
    @JavascriptInterface public void dcCameraWifi(String callback) { activity.runOnUiThread(() -> activity.dashcam.cameraWifi(callback)); }
    @JavascriptInterface public String dcSaveWifi(String ssid, String password) { return "{\"ok\":" + (Tft.link != null && Tft.link.saveCamera(ssid, password)) + "}"; }
    @JavascriptInterface public void dcJoin(String callback) { activity.runOnUiThread(() -> activity.dashcam.join(callback)); }
    @JavascriptInterface public void dcLeave() { activity.runOnUiThread(() -> activity.dashcam.leave()); }
    @JavascriptInterface public void dcConnectDual(String ssid, String password, String callback) { activity.runOnUiThread(() -> activity.dashcam.connectDual(ssid, password, callback)); }
    @JavascriptInterface public void dcList(String folder, String callback) { activity.dashcam.list(folder, callback); }
    @JavascriptInterface public void dcDownload(String jobs, String callback) { activity.dashcam.download(jobs, callback); }
    @JavascriptInterface public void proofConnect(String callback) { activity.runOnUiThread(() -> activity.dashcam.proofConnect(callback)); }
    @JavascriptInterface public void proofList(String folder, String callback) { activity.dashcam.proofList(folder, callback); }
    @JavascriptInterface public void proofSave(String json, String callback) { activity.dashcam.proofSave(json, callback); }
    @JavascriptInterface public void proofSheet(String json, String callback) { activity.dashcam.proofSheet(json, callback); }
    /** «Il film del giro»: what the last ride was like, and whether the next ones have to be remembered. */
    @JavascriptInterface public String film(String full) { Tft.Link link = Tft.link; return link == null ? "{}" : link.film("true".equals(full)); }
    @JavascriptInterface public void filmSet(String on) {
        Tft.Link link = Tft.link;
        if (link == null) return;
        link.setFilm("true".equals(on));
        if ("true".equals(on)) activity.runOnUiThread(() -> {
            if (!activity.hasLocation()) activity.requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, MainActivity.REQ_GEO);
            else if (!link.alwaysPosition()) link.askAlways(activity);
        });
    }
    @JavascriptInterface public void filmLog(String text) { Tft.Link link = Tft.link; if (link != null && text != null) link.log("[FILM] " + text.substring(0, Math.min(300, text.length()))); }
    @JavascriptInterface public void proofDone() { activity.dashcam.proofDone(); }
    @JavascriptInterface public String proofDelete(String uris) { return activity.dashcam.proofDelete(uris); }
    @JavascriptInterface public void dcCancel() { activity.dashcam.cancel(); }
    @JavascriptInterface public String dcSaved() { return activity.dashcam.saved(); }
    @JavascriptInterface public String dcDelete(String id) { return activity.dashcam.delete(id); }
    @JavascriptInterface public void dcLiveStart(String camera, String x, String y, String w, String h) { activity.runOnUiThread(() -> activity.dashcam.startLive(camera, x, y, w, h)); }
    @JavascriptInterface public void dcLiveRect(String x, String y, String w, String h) { activity.runOnUiThread(() -> activity.dashcam.placeLive(x, y, w, h)); }
    @JavascriptInterface public void dcLiveSwitch(String camera) { activity.runOnUiThread(() -> activity.dashcam.switchLive(camera)); }
    @JavascriptInterface public void dcLiveStop() { activity.runOnUiThread(activity.dashcam::stopLive); }
    @JavascriptInterface public void dcLiveShot(String callback) { activity.runOnUiThread(() -> activity.dashcam.snapshot(callback)); }
}
