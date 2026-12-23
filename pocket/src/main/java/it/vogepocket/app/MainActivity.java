// SPDX-License-Identifier: AGPL-3.0-or-later
// Voge Pocket — community app for the Voge SR450X. The interface lives in assets/www.
package it.vogepocket.app;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity {
    static final String HOST = "app.vogepocket.invalid";
    static final String ORIGIN = "https://" + HOST + "/";
    private static final int REQ_FILE = 11;
    static final int REQ_GEO = 12;
    static final int REQ_NOTIFY = 13;
    static final int REQ_WIFI = 14;

    FrameLayout root;
    WebView web;
    SurfaceView live;
    Bridge bridge;
    Dashcam dashcam;
    private AssetServer server;
    private ValueCallback<Uri[]> fileCallback;
    private final List<Uri> armed = new ArrayList<>();
    private GeolocationPermissions.Callback geoCallback;
    private String geoOrigin;
    private OnBackInvokedCallback backCallback;
    private int insetTop;
    private int insetBottom;
    private boolean immersive;
    private boolean lightTheme;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A0E0D);

        live = new SurfaceView(this);
        live.setVisibility(View.GONE);
        root.addView(live, new FrameLayout.LayoutParams(1, 1));

        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        setupWindow();
        dashcam = new Dashcam(this);
        bridge = new Bridge(this);
        server = new AssetServer(this);
        setupWeb();

        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
        TimerAlarm.createChannels(this);
        DeadlineAlarm.createChannel(this);
        web.loadUrl(ORIGIN + "index.html" + pageFrom(getIntent()));
    }

    private static String pageFrom(Intent intent) {
        String page = intent == null ? null : intent.getStringExtra("page");
        return page != null && page.matches("[a-z]{2,20}") ? "#" + page : "";
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String page = pageFrom(intent);
        if (!page.isEmpty()) js("window.Pocket&&Pocket.navigate(" + Bridge.quote(page.substring(1)) + ")");
    }

    // ---------- window, insets, theme ----------
    @SuppressWarnings("deprecation")
    private void setupWindow() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                top = bars.top;
                bottom = Math.max(bars.bottom, ime.bottom);
                left = bars.left;
                right = bars.right;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
            }
            if (immersive) { top = 0; bottom = 0; left = 0; right = 0; }
            insetTop = top;
            insetBottom = bottom;
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) web.getLayoutParams();
            if (params.topMargin != top || params.bottomMargin != bottom || params.leftMargin != left || params.rightMargin != right) {
                params.setMargins(left, top, right, bottom);
                web.setLayoutParams(params);
            }
            return insets;
        });
    }

    int webTop() { return insetTop; }
    int webLeft() { return ((FrameLayout.LayoutParams) web.getLayoutParams()).leftMargin; }

    @SuppressWarnings("deprecation")
    void applyTheme(int background, boolean light) {
        lightTheme = light;
        root.setBackgroundColor(background);
        getWindow().getDecorView().setBackgroundColor(background);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(light ? mask : 0, mask);
            }
        } else {
            int flags = root.getSystemUiVisibility();
            int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            root.setSystemUiVisibility(light ? flags | mask : flags & ~mask);
        }
    }

    @SuppressWarnings("deprecation")
    void setLandscape(boolean landscape) {
        immersive = landscape;
        setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                if (landscape) {
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    controller.hide(WindowInsets.Type.systemBars());
                } else {
                    controller.show(WindowInsets.Type.systemBars());
                }
            }
        } else {
            int base = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (landscape) base |= View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            if (lightTheme && !landscape) base |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            root.setSystemUiVisibility(base);
        }
        root.requestApplyInsets();
    }

    void keepScreenOn(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        js("window.Pocket&&Pocket._event('uimode','{}')");
    }

    boolean systemDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    // ---------- web view ----------
    private void setupWeb() {
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setGeolocationEnabled(true);
        settings.setSupportMultipleWindows(false);
        settings.setTextZoom(100);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(settings.getUserAgentString() + " VogePocket/" + Bridge.versionName(this));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.addJavascriptInterface(bridge, "VogeNative");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if ("https".equals(url.getScheme()) && HOST.equals(url.getHost())) return false;
                openExternal(url);
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (AssetServer.isDriveList(request)) return server.drive(request);
                if (!HOST.equals(url.getHost())) return null;
                return server.handle(request);
            }

            @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                recreate();
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = null;
                synchronized (armed) {
                    if (!armed.isEmpty()) {
                        Uri[] ready = armed.toArray(new Uri[0]);
                        armed.clear();
                        callback.onReceiveValue(ready);
                        return true;
                    }
                }
                fileCallback = callback;
                try {
                    startActivityForResult(chooser(params), REQ_FILE);
                } catch (ActivityNotFoundException missing) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                    return false;
                }
                return true;
            }

            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                if (!origin.startsWith(ORIGIN.substring(0, ORIGIN.length() - 1))) { callback.invoke(origin, false, false); return; }
                if (hasLocation()) { callback.invoke(origin, true, false); return; }
                geoCallback = callback;
                geoOrigin = origin;
                requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_GEO);
            }

            @Override public void onPermissionRequest(PermissionRequest request) {
                request.deny();
            }
        });
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
    }

    private static Intent chooser(WebChromeClient.FileChooserParams params) {
        String type = "*/*";
        boolean images = true, videos = true, any = false;
        for (String accept : params.getAcceptTypes()) {
            for (String part : accept.split(",")) {
                String t = part.trim().toLowerCase(java.util.Locale.ROOT);
                if (t.isEmpty()) continue;
                if (t.startsWith("image/")) { videos = false; }
                else if (t.startsWith("video/")) { images = false; }
                else if (t.startsWith(".mp4") || t.startsWith(".mov") || t.startsWith(".ts") || t.startsWith(".mkv")) { images = false; }
                else { any = true; }
            }
        }
        if (!any && images && !videos) type = "image/*";
        else if (!any && videos && !images) type = "video/*";
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(type);
        if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        return Intent.createChooser(intent, "Scegli un file");
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQ_FILE || fileCallback == null) return;
        Uri[] picked = null;
        if (result == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                picked = new Uri[clip.getItemCount()];
                for (int i = 0; i < clip.getItemCount(); i++) picked[i] = clip.getItemAt(i).getUri();
            } else if (data.getData() != null) {
                picked = new Uri[] {data.getData()};
            }
        }
        fileCallback.onReceiveValue(picked);
        fileCallback = null;
    }

    void arm(List<Uri> uris) {
        synchronized (armed) {
            armed.clear();
            armed.addAll(uris);
        }
    }

    boolean hasLocation() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQ_GEO && geoCallback != null) {
            geoCallback.invoke(geoOrigin, hasLocation(), false);
            geoCallback = null;
        } else if (code == REQ_WIFI) {
            dashcam.onWifiPermission();
        } else if (code == REQ_NOTIFY) {
            js("window.Pocket&&Pocket._event('notify','{}')");
        }
    }

    void openExternal(Uri url) {
        String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http") && !scheme.equals("tel") && !scheme.equals("mailto") && !scheme.equals("geo")) return;
        Intent intent = new Intent(scheme.equals("tel") ? Intent.ACTION_DIAL : Intent.ACTION_VIEW, url);
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try { startActivity(intent); }
        catch (ActivityNotFoundException ignored) { }
    }

    // ---------- JS helpers ----------
    void js(String script) {
        runOnUiThread(() -> { if (!isDestroyed()) web.evaluateJavascript(script, null); });
    }

    void emit(String name, String json) {
        js("window.Pocket&&Pocket._event(" + Bridge.quote(name) + "," + Bridge.quote(json) + ")");
    }

    void reply(String callback, String json) {
        if (callback == null || callback.isEmpty()) return;
        js("window.Pocket&&Pocket._cb(" + Bridge.quote(callback) + "," + Bridge.quote(json) + ")");
    }

    // ---------- back ----------
    private void handleBack() {
        web.evaluateJavascript("(window.VogeApp&&VogeApp.back)?VogeApp.back():'none'", value -> {
            if (value != null && value.contains("handled")) return;
            if (value != null && value.contains("exit")) { leave(); return; }
            if (web.canGoBack()) { web.goBack(); return; }
            leave();
        });
    }

    /** With the TFT section alive underneath, closing this screen would show it: put the whole app away instead. */
    private void leave() {
        if (isTaskRoot()) finish(); else moveTaskToBack(true);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        handleBack();
    }

    // ---------- lifecycle ----------
    @Override protected void onResume() {
        super.onResume();
        web.onResume();
        long[] timer = TimerAlarm.current(this);
        emit("timerNative", "{\"end\":" + timer[0] + ",\"start\":" + timer[1] + "}");
        emit("dcNetwork", "{}");
    }

    @Override protected void onPause() {
        web.onPause();
        super.onPause();
    }

    @Override protected void onStop() {
        super.onStop();
        dashcam.stopLive();
        js("window.DashcamUI&&DashcamUI.closeLive&&DashcamUI.closeLive()");
    }

    @Override protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        dashcam.close();
        web.destroy();
        super.onDestroy();
    }
}
