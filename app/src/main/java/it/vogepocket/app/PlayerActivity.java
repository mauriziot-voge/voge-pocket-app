// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;

/**
 * Plays a video with Android's own player: a saved file (content URI), or a clip on the dashcam.
 * A dashcam clip is first streamed; if it does not start, a temporary copy is downloaded and played.
 */
public final class PlayerActivity extends Activity {
    private static final int START_TIMEOUT_MS = 12000;
    private VideoView video;
    private TextView title;
    private TextView status;
    private ProgressBar bar;
    private LinearLayout overlay;
    private LinearLayout top;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ConnectivityManager connections;
    private boolean bound;
    private boolean prepared;
    private boolean usingCopy;
    private volatile boolean closed;
    private volatile HttpURLConnection download;
    private Thread worker;
    private File copy;
    private Network network;
    private String path;

    static Intent forUri(Context context, String uri, String name) {
        return new Intent(context, PlayerActivity.class).putExtra("uri", uri).putExtra("title", name);
    }

    static Intent forDashcam(Context context, String path, String name) {
        return new Intent(context, PlayerActivity.class).putExtra("path", path).putExtra("title", name);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        connections = getSystemService(ConnectivityManager.class);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new VideoView(this);
        FrameLayout.LayoutParams videoParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(video, videoParams);

        top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(8), dp(16), dp(8));
        top.setBackgroundColor(0xB3000000);
        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextColor(Color.WHITE);
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription("Chiudi");
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        String name = getIntent().getStringExtra("title");
        title.setText(name == null ? "Filmato" : name);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER_HORIZONTAL);
        overlay.setPadding(dp(28), dp(20), dp(28), dp(20));
        status = new TextView(this);
        status.setTextColor(0xFFEEF3EF);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        status.setGravity(Gravity.CENTER);
        overlay.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(true);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFC4F03B));
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xFFC4F03B));
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barParams.topMargin = dp(16);
        overlay.addView(bar, barParams);
        root.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        setContentView(root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int topInset = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()).top : insets.getSystemWindowInsetTop();
            top.setPadding(dp(8), dp(8) + topInset, dp(16), dp(8));
            return insets;
        });

        MediaController controls = new MediaController(this);
        controls.setAnchorView(video);
        video.setMediaController(controls);
        video.setOnPreparedListener(player -> {
            prepared = true;
            main.removeCallbacksAndMessages(null);
            overlay.setVisibility(View.GONE);
            video.start();
            controls.show(2500);
        });
        video.setOnErrorListener((player, what, extra) -> {
            main.removeCallbacksAndMessages(null);
            if (path != null && !usingCopy) startCopy();
            else showError("Impossibile riprodurre questo filmato su questo telefono. Scaricalo e aprilo con un'altra app video.");
            return true;
        });
        video.setOnCompletionListener(player -> controls.show(0));

        String uri = getIntent().getStringExtra("uri");
        path = getIntent().getStringExtra("path");
        if (uri != null) {
            showStatus("Apertura del filmato…", -1);
            video.setVideoURI(Uri.parse(uri));
        } else if (path != null && path.matches("(?i)/SD/(?:[A-Za-z0-9_-]+/){1,6}[A-Za-z0-9_-]+\\.mp4")) {
            startStream();
        } else {
            showError("Filmato non valido.");
        }
    }

    private void showStatus(String text, int percent) {
        overlay.setVisibility(View.VISIBLE);
        status.setText(text);
        bar.setVisibility(View.VISIBLE);
        if (percent < 0) bar.setIndeterminate(true);
        else { bar.setIndeterminate(false); bar.setProgress(percent); }
    }

    private void showError(String text) {
        overlay.setVisibility(View.VISIBLE);
        status.setText(text);
        bar.setVisibility(View.GONE);
    }

    private Network cameraNetwork() throws IOException {
        try { return DvrNetwork.requireCameraWifi(connections); }
        catch (IOException missing) {
            Network last = Dashcam.lastCamera;
            if (last != null) return last;
            throw missing;
        }
    }

    // ---------- 1. stream straight from the dashcam ----------
    private void startStream() {
        try {
            network = cameraNetwork();
        } catch (IOException e) {
            showError("La dashcam non è collegata. Torna indietro, ricollegala e riprova.");
            return;
        }
        showStatus("Collegamento alla dashcam…", -1);
        bound = connections.bindProcessToNetwork(network);
        main.postDelayed(() -> { if (!prepared && !usingCopy) { video.stopPlayback(); startCopy(); } }, START_TIMEOUT_MS);
        video.setVideoURI(Uri.parse("http://" + CameraDvr.HOST + path));
    }

    // ---------- 2. temporary copy, then play it ----------
    private void startCopy() {
        if (usingCopy || closed) return;
        usingCopy = true;
        unbind();
        showStatus("Preparazione dell'anteprima…", 0);
        File folder = new File(getCacheDir(), "anteprima");
        if (!folder.isDirectory() && !folder.mkdirs()) { showError("Spazio non disponibile per l'anteprima."); return; }
        File[] old = folder.listFiles();
        if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
            f.delete();
        copy = new File(folder, "anteprima.mp4");
        worker = new Thread(() -> {
            IOException failure = null;
            for (int attempt = 0; attempt < 3 && !closed; attempt++) {
                try {
                    if (attempt > 0) Thread.sleep(1500);
                    if (copyOnce()) return;
                    failure = null;
                    break;
                } catch (InterruptedException stop) {
                    return;
                } catch (IOException e) {
                    failure = e;
                }
            }
            if (failure != null && !closed) {
                final IOException e = failure;
                main.post(() -> showError("Anteprima non disponibile: " + (e.getMessage() == null ? "collegamento interrotto" : e.getMessage())
                        + ".\nControlla il collegamento alla dashcam e riprova."));
            }
        }, "anteprima");
        worker.start();
    }

    /** Downloads the clip to the cache and starts it. Returns true when playback was started. */
    private boolean copyOnce() throws IOException {
                if (network == null) network = cameraNetwork();
                HttpURLConnection request = (HttpURLConnection) network.openConnection(new URL("http://" + CameraDvr.HOST + path), Proxy.NO_PROXY);
                download = request;
                request.setInstanceFollowRedirects(false);
                request.setConnectTimeout(5000);
                request.setReadTimeout(12000);
                request.setRequestProperty("Connection", "close");
                request.setRequestProperty("Accept-Encoding", "identity");
                int code = request.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) throw new IOException("risposta della dashcam " + code);
                long expected = request.getContentLengthLong();
                long copied = 0, lastShown = 0;
                try (InputStream in = request.getInputStream(); FileOutputStream out = new FileOutputStream(copy)) {
                    byte[] buffer = new byte[128 * 1024];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        if (closed) return true;
                        out.write(buffer, 0, n);
                        copied += n;
                        long now = System.currentTimeMillis();
                        if (now - lastShown > 300) {
                            lastShown = now;
                            final int percent = expected > 0 ? (int) Math.min(100, copied * 100 / expected) : -1;
                            final String text = "Preparazione dell'anteprima…" + (expected > 0 ? "\n" + (copied / 1048576) + " di " + (expected / 1048576) + " MB" : "");
                            main.post(() -> { if (!closed) showStatus(text, percent); });
                        }
                    }
                } finally {
                    request.disconnect();
                    download = null;
                }
                if (expected > 0 && copied != expected) throw new IOException("copia incompleta");
                main.post(() -> {
                    if (closed) return;
                    showStatus("Apertura del filmato…", -1);
                    video.setVideoPath(copy.getAbsolutePath());
                });
                return true;
    }

    private void unbind() {
        if (bound) {
            connections.bindProcessToNetwork(null);
            bound = false;
        }
    }

    @Override protected void onPause() {
        super.onPause();
        if (video.isPlaying()) video.pause();
    }

    @Override protected void onDestroy() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        HttpURLConnection request = download;
        if (request != null) request.disconnect();
        if (worker != null) worker.interrupt();
        video.stopPlayback();
        unbind();
        if (copy != null) //noinspection ResultOfMethodCallIgnored
            copy.delete();
        super.onDestroy();
    }
}
