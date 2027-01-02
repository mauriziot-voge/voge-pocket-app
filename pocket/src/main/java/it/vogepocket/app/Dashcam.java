// SPDX-License-Identifier: AGPL-3.0-or-later
// Dashcam features of Plancia, built on the DVR classes adapted from RidePasca / OpenCfMoto (see NOTICE).
package it.vogepocket.app;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class Dashcam {
    private final MainActivity activity;
    private final ConnectivityManager connections;
    private final DvrMirrorConnection mirror;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, CameraDvr.Clip> clips = new ConcurrentHashMap<>();
    /** Last network that reached the dashcam, for the video player. */
    static volatile Network lastCamera;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ConnectivityManager.NetworkCallback watch;
    private Future<?> job;
    private volatile RtspStream stream;
    private String liveCamera;
    private boolean liveWanted;
    private String pendingDual;
    private String pendingSsid;
    private String pendingPassword;

    Dashcam(MainActivity activity) {
        this.activity = activity;
        this.connections = activity.getSystemService(ConnectivityManager.class);
        this.mirror = new DvrMirrorConnection(connections, new DvrMirrorConnection.Listener() {
            @Override public void onConnected() {
                if (pendingDual != null) { activity.reply(pendingDual, "{\"ok\":true}"); pendingDual = null; }
                activity.emit("dcNetwork", "{}");
            }

            @Override public void onEnded(String message) {
                if (pendingDual != null) { activity.reply(pendingDual, error(message)); pendingDual = null; }
                activity.emit("dcNetwork", "{}");
            }
        });
        activity.live.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { if (liveWanted) runLive(); }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }
            @Override public void surfaceDestroyed(SurfaceHolder holder) { stopStream(); }
        });
        watch = new ConnectivityManager.NetworkCallback() {
            private long last;
            private void changed() {
                long now = SystemClock.elapsedRealtime();
                if (now - last < 700) return;
                last = now;
                activity.emit("dcNetwork", "{}");
            }
            @Override public void onAvailable(Network network) { changed(); }
            @Override public void onLost(Network network) { changed(); }
        };
        try {
            connections.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watch);
        } catch (RuntimeException ignored) {
            watch = null;
        }
    }

    private static String error(String message) {
        try { return new JSONObject().put("ok", false).put("error", message == null ? "Operazione non riuscita." : message).toString(); }
        catch (Exception e) { return "{\"ok\":false}"; }
    }

    Network network() throws IOException {
        Network requested = mirror.network();
        Network found = requested != null ? requested : DvrNetwork.requireCameraWifi(connections);
        lastCamera = found;
        return found;
    }

    String status() {
        boolean connected;
        try { network(); connected = true; } catch (IOException e) { connected = false; }
        WifiManager wifi = activity.getApplicationContext().getSystemService(WifiManager.class);
        return "{\"connected\":" + connected + ",\"network\":" + (connected && Tft.link != null && Tft.link.holdsCamera() ? "\"tft\"" : mirror.network() != null ? "\"dual\"" : connected ? "\"wifi\"" : "null")
                + ",\"dualSupported\":" + DvrMirrorConnection.supportsTwoNetworks(wifi) + "}";
    }

    void openWifi() {
        try { activity.startActivity(new Intent(Settings.Panel.ACTION_WIFI)); }
        catch (ActivityNotFoundException unavailable) {
            try { activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); } catch (ActivityNotFoundException ignored) { }
        }
    }

    // ---------- second Wi-Fi for the camera (keeps the home Wi-Fi) ----------
    private static String wifiPermission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
    }

    /** The TFT section is opening: the picture on the phone and our own Wi-Fi request would be in its way. */
    void freeForTft() {
        stopLive();
        if (mirror.network() != null) { mirror.close(); activity.emit("dcNetwork", "{}"); }
    }

    void connectDual(String ssid, String password, String callback) {
        if (Tft.link != null && Tft.link.busy()) {
            activity.reply(callback, error("Il TFT è collegato: attiva la dashcam da «Android Auto sul TFT» e la trovi anche qui."));
            return;
        }
        if (pendingDual != null) activity.reply(pendingDual, error("Richiesta sostituita."));
        pendingDual = callback;
        pendingSsid = ssid == null || ssid.trim().isEmpty() ? DvrMirrorConnection.CAMERA_PREFIX : ssid.trim();
        pendingPassword = password == null ? "" : password;
        if (activity.checkSelfPermission(wifiPermission()) == PackageManager.PERMISSION_GRANTED) doConnectDual();
        else activity.requestPermissions(Build.VERSION.SDK_INT >= 33 ? new String[] {wifiPermission()}
                : new String[] {Manifest.permission.ACCESS_COARSE_LOCATION, wifiPermission()}, MainActivity.REQ_WIFI);
    }

    /** What the app knows of the dashcam's Wi-Fi; asks for the permission to see the networks around, and goes on without it. */
    void cameraWifi(String callback) {
        if (Tft.link == null) { activity.reply(callback, error("Funzione non disponibile su questo telefono.")); return; }
        if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) { replyCameraWifi(callback); return; }
        if (pendingNets != null) replyCameraWifi(pendingNets);
        pendingNets = callback;
        activity.requestPermissions(new String[] {Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, MainActivity.REQ_WIFI);
    }

    private String pendingNets;

    private void replyCameraWifi(String callback) {
        try { activity.reply(callback, new JSONObject(Tft.link.cameraWifi()).put("ok", true).toString()); }
        catch (org.json.JSONException e) { activity.reply(callback, error("Elenco delle reti non leggibile.")); }
    }

    void onWifiPermission() {
        if (pendingNets != null) { String callback = pendingNets; pendingNets = null; replyCameraWifi(callback); return; }
        if (pendingDual == null) return;
        if (activity.checkSelfPermission(wifiPermission()) == PackageManager.PERMISSION_GRANTED) doConnectDual();
        else { activity.reply(pendingDual, error("Autorizza Plancia a cercare il Wi-Fi della dashcam.")); pendingDual = null; }
    }

    private void doConnectDual() {
        String ssid = pendingSsid, password = pendingPassword;
        pendingPassword = null;
        if (password != null && !password.isEmpty() && (password.length() < 8 || password.length() > 63)) {
            activity.reply(pendingDual, error("La password Wi-Fi deve avere da 8 a 63 caratteri."));
            pendingDual = null;
            return;
        }
        try {
            mirror.connect(ssid, password == null ? "" : password);
        } catch (RuntimeException e) {
            activity.reply(pendingDual, error("Android non riesce a richiedere il Wi-Fi della dashcam."));
            pendingDual = null;
        }
    }

    // ---------- jobs ----------
    private interface Work { void run() throws IOException, InterruptedException; }

    private synchronized void start(Work work, String callback) {
        cancelJob();
        job = worker.submit(() -> {
            try {
                CameraDvr.checkCancelled();
                work.run();
            } catch (InterruptedException | InterruptedIOException stopped) {
                activity.reply(callback, error("Operazione interrotta."));
            } catch (IOException problem) {
                activity.reply(callback, error(message(problem)));
            } catch (RuntimeException problem) {
                activity.reply(callback, error("Operazione non riuscita. Riprova."));
            }
        });
    }

    private synchronized void cancelJob() {
        Future<?> previous = job;
        job = null;
        if (previous != null) previous.cancel(true);
        RtspStream current = stream;
        if (current != null) current.close();
    }

    void cancel() { cancelJob(); }

    private static String message(IOException problem) {
        if (problem instanceof SocketTimeoutException) return "La dashcam non risponde. Controlla il Wi-Fi e riprova.";
        String text = problem.getMessage();
        return text == null ? "Collegamento alla dashcam interrotto." : text;
    }

    private interface IoAction { void run() throws IOException; }

    private static void retryAfterLive(IoAction action) throws IOException, InterruptedException {
        try {
            action.run();
        } catch (SocketTimeoutException | SocketException | EOFException cooldown) {
            CameraDvr.checkCancelled();
            Thread.sleep(3000);
            action.run();
        }
    }

    // ---------- archive ----------
    void list(String folderName, String callback) {
        CameraDvr.Folder folder = "event".equals(folderName) ? CameraDvr.Folder.EVENT : CameraDvr.Folder.NORMAL;
        start(() -> {
            CameraDvr dvr = DvrNetwork.client(network());
            List<CameraDvr.Clip> result = new ArrayList<>();
            retryAfterLive(() -> { result.clear(); result.addAll(dvr.list(folder)); });
            JSONArray out = new JSONArray();
            try {
                for (CameraDvr.Clip clip : result) {
                    String path = clip.path(CameraDvr.Camera.FRONT);
                    clips.put(path, clip);
                    out.put(new JSONObject().put("path", path).put("name", clip.name(CameraDvr.Camera.FRONT))
                            .put("time", clip.time).put("seconds", clip.seconds).put("size", clip.size));
                }
                activity.reply(callback, new JSONObject().put("ok", true).put("clips", out).toString());
            } catch (org.json.JSONException e) {
                activity.reply(callback, error("Elenco non leggibile."));
            }
        }, callback);
    }

    void download(String jobsJson, String callback) {
        List<String[]> jobs = new ArrayList<>();
        try {
            JSONArray list = new JSONArray(jobsJson);
            for (int i = 0; i < list.length() && i < 200; i++) {
                JSONObject item = list.getJSONObject(i);
                jobs.add(new String[] {item.getString("path"), item.optString("cam", "front")});
            }
        } catch (Exception e) {
            activity.reply(callback, error("Richiesta non valida."));
            return;
        }
        start(() -> {
            CameraDvr dvr = DvrNetwork.client(network());
            ContentResolver resolver = activity.getContentResolver();
            JSONArray saved = new JSONArray();
            int index = 0;
            for (String[] item : jobs) {
                CameraDvr.checkCancelled();
                CameraDvr.Clip clip = clips.get(item[0]);
                if (clip == null) throw new IOException("Ricarica l'elenco dei filmati e riprova.");
                CameraDvr.Camera camera = "rear".equals(item[1]) ? CameraDvr.Camera.REAR : CameraDvr.Camera.FRONT;
                String name = clip.name(camera);
                final int position = index;
                try {
                    Uri existing = findSaved(resolver, name);
                    Uri file = existing != null ? existing : DvrDownloads.save(resolver, name,
                            output -> dvr.copy(clip, camera, output, progress(position, jobs.size(), name, item[1])));
                    saved.put(new JSONObject().put("uri", file.toString()).put("name", name));
                } catch (IOException problem) {
                    if (saved.length() == 0) throw problem;
                    throw new IOException(saved.length() + " su " + jobs.size() + " salvati. " + message(problem));
                } catch (org.json.JSONException ignored) { }
                index++;
            }
            try { activity.reply(callback, new JSONObject().put("ok", true).put("saved", saved).toString()); }
            catch (org.json.JSONException ignored) { }
        }, callback);
    }

    private CameraDvr.Progress progress(int index, int total, String name, String camera) {
        return new CameraDvr.Progress() {
            private long last;
            @Override public void onBytes(long copied, long expected) {
                long now = SystemClock.elapsedRealtime();
                if (copied != 0 && now - last < 250) return;
                last = now;
                activity.emit("dcProgress", "{\"index\":" + index + ",\"total\":" + total + ",\"copied\":" + copied
                        + ",\"expected\":" + expected + ",\"name\":" + Bridge.quote(name) + ",\"cam\":" + Bridge.quote(camera) + "}");
            }
        };
    }

    // ---------- «Salva la prova»: the clips of a moment, both cameras, with their fingerprints ----------
    /** Rehearsals only: the simulated dashcam, once the page has asked for it. */
    private volatile String simHost;

    private CameraDvr proofClient() throws IOException {
        return simHost != null ? DvrNetwork.client(connections.getActiveNetwork(), simHost) : DvrNetwork.client(network());
    }

    /** Some bytes of a clip, for who needs only a few seconds of it: the answer is open, and whoever asked closes it. */
    java.net.HttpURLConnection part(String path, long from, long to) throws IOException {
        String host = simHost;
        Network network = host != null ? connections.getActiveNetwork() : network();
        if (network == null) throw new IOException("Dashcam non raggiungibile.");
        java.net.HttpURLConnection request = (java.net.HttpURLConnection) network.openConnection(new java.net.URL("http://" + (host != null ? host : CameraDvr.HOST) + path), java.net.Proxy.NO_PROXY);
        request.setInstanceFollowRedirects(false);
        request.setConnectTimeout(6000);
        request.setReadTimeout(15000);
        request.setRequestProperty("Connection", "close");
        request.setRequestProperty("Accept-Encoding", "identity");
        request.setRequestProperty("Range", "bytes=" + from + "-" + to);
        return request;
    }

    /** Into the dashcam's Wi-Fi, by itself if it can: {ok} or {ok:false, why, error}. */
    void proofConnect(String callback) { connect(callback, true); }

    /** The same for the dashcam's page: only the app goes in, so the phone keeps its Internet and «Ehi Google» its voice. */
    void join(String callback) { connect(callback, false); }

    /** The phone goes back to its own Wi-Fi, unless the TFT needs this one. */
    void leave() {
        stopLive();
        worker.submit(() -> { if (Tft.link != null) Tft.link.leaveCamera(); activity.emit("dcNetwork", "{}"); });
    }

    private void connect(String callback, boolean proof) {
        stopLive();
        start(() -> {
            String why = "";
            try { network(); } catch (IOException notThere) { why = Tft.link == null ? "setup" : Tft.link.joinCamera(); }
            if (proof && why.isEmpty() && Tft.link != null) {
                simHost = Tft.link.testHost();
                if (Tft.link.usesCamera()) { Tft.link.releaseCamera(); Thread.sleep(3500); }   // it feeds one screen at a time
            }
            note(why.isEmpty() ? "in the dashcam's Wi-Fi" : "no dashcam: " + why);
            if (why.isEmpty()) { activity.reply(callback, "{\"ok\":true}"); activity.emit("dcNetwork", "{}"); return; }
            String text;
            switch (why) {
                case "setup": text = "Manca il Wi-Fi della dashcam. Premi «Collega la dashcam» e scrivilo: si fa una volta sola."; break;
                case "pwd": text = "La password salvata per la dashcam non va bene. Premi «Collega la dashcam» e riscrivila."; break;
                case "wrong": text = "Il Wi-Fi salvato non è quello della dashcam. Premi «Collega la dashcam» e scegli la rete giusta: di solito inizia con «wifi_camera_»."; break;
                case "busy": text = "Il Wi-Fi del telefono è occupato dal TFT. Scollega il TFT e riprova."; break;
                case "notfound": text = "Il telefono non vede la dashcam. Accendi il quadro, aspetta mezzo minuto e riprova. Se continua, controlla il nome della rete salvata: di solito inizia con «wifi_camera_»."; break;
                default: text = "Non riesco a entrare nel Wi-Fi della dashcam. Controlla che il quadro sia acceso, poi riprova.";
            }
            try { activity.reply(callback, new JSONObject().put("ok", false).put("why", why).put("error", text).toString()); }
            catch (org.json.JSONException ignored) { }
        }, callback);
    }

    void proofList(String folderName, String callback) {
        CameraDvr.Folder folder = "event".equals(folderName) ? CameraDvr.Folder.EVENT : CameraDvr.Folder.NORMAL;
        start(() -> {
            CameraDvr dvr = proofClient();
            List<CameraDvr.Clip> result = new ArrayList<>();
            retryAfterLive(() -> { result.clear(); result.addAll(dvr.list(folder)); });
            String clock = folder == CameraDvr.Folder.NORMAL ? dvr.clock() : "";
            long at = System.currentTimeMillis();
            note(folderName + ": " + result.size() + " clips, newest " + (result.isEmpty() ? "-" : result.get(0).time + " (" + (int) result.get(0).seconds + " s)") + ", dashcam clock " + (clock.isEmpty() ? "not told" : clock));
            JSONArray out = new JSONArray();
            try {
                for (CameraDvr.Clip clip : result) {
                    clips.put(clip.path(CameraDvr.Camera.FRONT), clip);
                    if (out.length() < 80) out.put(new JSONObject().put("path", clip.path(CameraDvr.Camera.FRONT)).put("name", clip.name(CameraDvr.Camera.FRONT))
                            .put("time", clip.time).put("seconds", clip.seconds).put("size", clip.size));
                }
                activity.reply(callback, new JSONObject().put("ok", true).put("clips", out).put("clock", clock).put("at", at).toString());
            } catch (org.json.JSONException e) {
                activity.reply(callback, error("Elenco non leggibile."));
            }
        }, callback);
    }

    /** For the report that the rider can send: never the place, never the network's name. */
    private static void note(String text) { Tft.Link link = Tft.link; if (link != null) link.log("[PROVA] " + text); }

    /**
     * One after the other into Download/Plancia/Prove/[folder]. A clip that can't be copied (the one being recorded, a rear
     * camera that isn't there) doesn't stop the others. {ok, saved:[{uri,name,cam,size,sha}], failed:[{path,cam,error}], stopped}
     */
    void proofSave(String json, String callback) {
        start(() -> {
            JSONArray saved = new JSONArray(), failed = new JSONArray();
            String stopped = "";
            try {
                JSONObject request = new JSONObject(json);
                String folder = Proof.folder(request.getString("folder"));
                JSONArray jobs = request.getJSONArray("jobs");
                ContentResolver resolver = activity.getContentResolver();
                int total = Math.min(jobs.length(), 60);
                for (int i = 0; i < total; i++) {
                    CameraDvr.checkCancelled();
                    JSONObject item = jobs.getJSONObject(i);
                    String cam = item.optString("cam", "front");
                    CameraDvr.Camera camera = "rear".equals(cam) ? CameraDvr.Camera.REAR : CameraDvr.Camera.FRONT;
                    CameraDvr.Clip clip = clips.get(item.getString("path"));
                    if (clip == null) continue;
                    String name = clip.name(camera);
                    int position = i;
                    long began = SystemClock.elapsedRealtime();
                    try {
                        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
                        CameraDvr dvr = proofClient();
                        Uri[] file = new Uri[1];
                        retryAfterLive(() -> {
                            sha.reset();
                            file[0] = DvrDownloads.save(resolver, name, "video/mp4", folder, output -> dvr.copy(clip, camera,
                                    new java.security.DigestOutputStream(output, sha), progress(position, total, name, cam)));
                        });
                        if (!Proof.plays(activity, file[0])) {
                            resolver.delete(file[0], null, null);
                            throw new IOException("La dashcam lo stava ancora registrando.");
                        }
                        saved.put(new JSONObject().put("uri", file[0].toString()).put("name", name).put("cam", cam)
                                .put("path", item.getString("path")).put("size", Proof.size(resolver, file[0])).put("sha", Proof.hex(sha.digest())));
                        note("saved " + name + " in " + (SystemClock.elapsedRealtime() - began) / 1000 + " s");
                    } catch (InterruptedIOException cancelled) {
                        if (Thread.currentThread().isInterrupted() || !(cancelled instanceof SocketTimeoutException)) throw cancelled;
                        failed.put(new JSONObject().put("path", item.getString("path")).put("cam", cam).put("name", name).put("error", message(cancelled)));
                    } catch (IOException problem) {
                        note(name + " not saved: " + message(problem));
                        failed.put(new JSONObject().put("path", item.getString("path")).put("cam", cam).put("name", name).put("error", message(problem)));
                    }
                    if (simHost == null) {
                        try { network(); } catch (IOException gone) { stopped = "La dashcam si è scollegata."; break; }
                    }
                }
            } catch (InterruptedException | InterruptedIOException cancelled) {
                stopped = "Interrotto.";
            } catch (org.json.JSONException | java.security.NoSuchAlgorithmException e) {
                stopped = "Richiesta non valida.";
            }
            // Whatever is on the phone by now is worth keeping, however it ended.
            try { activity.reply(callback, new JSONObject().put("ok", true).put("saved", saved).put("failed", failed).put("stopped", stopped).toString()); }
            catch (org.json.JSONException ignored) { }
        }, callback);
    }

    /** Done with the dashcam: the phone goes back to its own Wi-Fi, unless the TFT needs this one. */
    void proofDone() { simHost = null; if (Tft.link != null) worker.submit(() -> Tft.link.leaveCamera()); }

    /** The sheet (PDF) of a proof; never cancelled by, nor cancelling, what the dashcam is doing. */
    void proofSheet(String json, String callback) {
        new Thread(() -> {
            try { activity.reply(callback, Proof.sheet(activity, new JSONObject(json))); }
            catch (Exception e) { activity.reply(callback, error("Scheda non salvata.")); }
        }, "proof-sheet").start();
    }

    /** Deletes the files of a proof (only this app's own, one by one). */
    String proofDelete(String uris) {
        int gone = 0;
        try {
            JSONArray list = new JSONArray(uris);
            for (int i = 0; i < list.length(); i++) {
                Uri uri = Uri.parse(list.getString(i));
                if (!uri.toString().startsWith("content://media/")) continue;
                try { gone += activity.getContentResolver().delete(uri, null, null); } catch (RuntimeException ignored) { }
            }
        } catch (org.json.JSONException e) { return error("Eliminazione non riuscita."); }
        return "{\"ok\":true,\"count\":" + gone + "}";
    }

    private static Uri findSaved(ContentResolver resolver, String name) {
        String[] projection = {MediaStore.MediaColumns._ID};
        String where = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " IN (?,?) AND "
                + MediaStore.MediaColumns.IS_PENDING + "=0";
        // up to 3.x the app was called Voge Pocket and saved in that folder: its files still count
        String[] args = {name, Environment.DIRECTORY_DOWNLOADS + "/Plancia/", Environment.DIRECTORY_DOWNLOADS + "/Voge Pocket/"};
        try (Cursor cursor = resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, where, args, null)) {
            if (cursor != null && cursor.moveToFirst()) return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0));
        } catch (RuntimeException ignored) { }
        return null;
    }

    // ---------- files on the phone ----------
    String saved() {
        JSONArray out = new JSONArray();
        String[] projection = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.RELATIVE_PATH};
        String where = "(" + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?) AND " + MediaStore.MediaColumns.IS_PENDING + "=0";
        String[] args = {Environment.DIRECTORY_DOWNLOADS + "/Plancia/%", Environment.DIRECTORY_DOWNLOADS + "/Voge Pocket/%"};
        try (Cursor cursor = activity.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, where, args,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            while (cursor != null && cursor.moveToNext() && out.length() < 300) {
                String mime = cursor.getString(4) == null ? "" : cursor.getString(4);
                if (!mime.startsWith("video/") && !mime.startsWith("image/")) continue;
                String path = cursor.getString(5) == null ? "" : cursor.getString(5);
                long id = cursor.getLong(0);
                String kind = mime.startsWith("image/") ? "photo" : path.contains("/Studio") || path.contains("/Film") ? "studio" : "clip";
                out.put(new JSONObject().put("id", String.valueOf(id)).put("name", cursor.getString(1)).put("size", cursor.getLong(2))
                        .put("date", cursor.getLong(3) * 1000).put("kind", kind).put("mime", mime)
                        .put("uri", ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id).toString()));
            }
        } catch (Exception ignored) { }
        return out.toString();
    }

    String delete(String id) {
        try {
            Uri uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, Long.parseLong(id));
            return activity.getContentResolver().delete(uri, null, null) > 0 ? "{\"ok\":true}" : error("File non trovato.");
        } catch (Exception e) {
            return error("Eliminazione non riuscita.");
        }
    }

    // ---------- live view ----------
    void placeLive(String x, String y, String w, String h) {
        float density = activity.getResources().getDisplayMetrics().density;
        try {
            int left = activity.webLeft() + Math.round(Float.parseFloat(x) * density);
            int top = activity.webTop() + Math.round(Float.parseFloat(y) * density);
            int width = Math.max(2, Math.round(Float.parseFloat(w) * density));
            int height = Math.max(2, Math.round(Float.parseFloat(h) * density));
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, height);
            params.leftMargin = left;
            params.topMargin = top;
            activity.live.setLayoutParams(params);
        } catch (NumberFormatException ignored) { }
    }

    void startLive(String camera, String x, String y, String w, String h) {
        liveCamera = "rear".equals(camera) ? "rear" : "front";
        liveWanted = true;
        placeLive(x, y, w, h);
        if (activity.live.getVisibility() != View.VISIBLE) activity.live.setVisibility(View.VISIBLE);
        else if (activity.live.getHolder().getSurface().isValid()) runLive();
    }

    void switchLive(String camera) {
        liveCamera = "rear".equals(camera) ? "rear" : "front";
        if (liveWanted && activity.live.getHolder().getSurface().isValid()) runLive();
    }

    private void runLive() {
        CameraDvr.Camera camera = "rear".equals(liveCamera) ? CameraDvr.Camera.REAR : CameraDvr.Camera.FRONT;
        Surface surface = activity.live.getHolder().getSurface();
        activity.emit("live", "{\"state\":\"connecting\"}");
        String callback = "";
        start(() -> {
            try {
                Network network = network();
                CameraDvr dvr = DvrNetwork.client(network);
                retryAfterLive(() -> {
                    dvr.choose(camera);
                    try (RtspStream current = new RtspStream(URI.create(CameraDvr.LIVE_URL), network.getSocketFactory());
                         AvcPreview decoder = new AvcPreview(surface, () -> activity.emit("live", "{\"state\":\"playing\"}"))) {
                        stream = current;
                        CameraDvr.checkCancelled();
                        current.play(decoder);
                    } finally {
                        stream = null;
                    }
                });
                if (liveWanted) activity.emit("live", "{\"state\":\"error\",\"message\":\"La diretta si è interrotta. Tocca di nuovo la camera per riprovare.\"}");
            } catch (InterruptedException | InterruptedIOException stopped) {
                // closed by the user or by a camera switch
            } catch (IOException problem) {
                if (liveWanted) activity.emit("live", "{\"state\":\"error\",\"message\":" + Bridge.quote(message(problem)) + "}");
            } catch (RuntimeException problem) {
                if (liveWanted) activity.emit("live", "{\"state\":\"error\",\"message\":\"Diretta non disponibile su questo telefono.\"}");
            }
        }, callback);
    }

    private void stopStream() {
        cancelJob();
    }

    void stopLive() {
        liveWanted = false;
        stopStream();
        if (activity.live.getVisibility() != View.GONE) activity.live.setVisibility(View.GONE);
    }

    void snapshot(String callback) {
        View view = activity.live;
        if (view.getVisibility() != View.VISIBLE || view.getWidth() < 2 || !activity.live.getHolder().getSurface().isValid()) {
            activity.reply(callback, error("Avvia prima la diretta."));
            return;
        }
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        HandlerThread thread = new HandlerThread("snapshot");
        thread.start();
        PixelCopy.request(activity.live, bitmap, result -> {
            thread.quitSafely();
            if (result != PixelCopy.SUCCESS) { activity.reply(callback, error("Foto non riuscita: attendi che la diretta sia visibile.")); return; }
            new Thread(() -> saveSnapshot(bitmap, callback), "snapshot-save").start();
        }, new Handler(thread.getLooper()));
    }

    private void saveSnapshot(Bitmap bitmap, String callback) {
        String name = "VOGE_Diretta_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ITALY).format(new java.util.Date()) + ".jpg";
        ContentResolver resolver = activity.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Plancia/Foto");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = null;
        try {
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("Salvataggio non disponibile.");
            try (OutputStream out = resolver.openOutputStream(uri, "w")) {
                if (out == null || !bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw new IOException("Foto non salvata.");
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, ready, null, null);
            activity.reply(callback, new JSONObject().put("ok", true).put("uri", uri.toString()).put("name", name).toString());
        } catch (Exception e) {
            if (uri != null) resolver.delete(uri, null, null);
            activity.reply(callback, error("Foto non salvata."));
        } finally {
            bitmap.recycle();
        }
    }

    void close() {
        liveWanted = false;
        cancelJob();
        mirror.close();
        if (watch != null) {
            try { connections.unregisterNetworkCallback(watch); } catch (RuntimeException ignored) { }
        }
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
