// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PatternMatcher;

/**
 * Requests the DVR's local Wi-Fi separately from the Wi-Fi already in use.
 * The video display and mirroring session are owned by the system or the
 * vehicle's supported mirroring app.
 */
final class DvrMirrorConnection implements AutoCloseable {
    static final String CAMERA_PREFIX = "wifi_camera_";
    private static final int TIMEOUT_MS = 60000;

    interface Listener {
        void onConnected();
        void onEnded(String message);
    }

    private final ConnectivityManager connections;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private ConnectivityManager.NetworkCallback request;
    private ConnectivityManager.NetworkCallback originalWatch;
    private volatile Network camera;
    private final Runnable timeout = () -> fail("Android non ha completato il collegamento al Wi-Fi della dashcam.");

    DvrMirrorConnection(ConnectivityManager connections, Listener listener) {
        this.connections = connections;
        this.listener = listener;
    }

    static boolean supportsTwoNetworks(WifiManager wifi) {
        return Build.VERSION.SDK_INT >= 31 && wifi != null && wifi.isStaConcurrencyForLocalOnlyConnectionsSupported();
    }

    boolean active() {
        return request != null;
    }

    Network network() {
        return camera;
    }

    void connect(String ssid, String password) {
        WifiNetworkSpecifier.Builder specifier = new WifiNetworkSpecifier.Builder();
        if (CAMERA_PREFIX.equals(ssid)) {
            specifier.setSsidPattern(new PatternMatcher(CAMERA_PREFIX, PatternMatcher.PATTERN_PREFIX));
        } else {
            specifier.setSsid(ssid);
        }
        if (!password.isEmpty()) specifier.setWpa2Passphrase(password);
        NetworkRequest specified = wifiRequest().setNetworkSpecifier(specifier.build()).build();

        close();
        Network original = existingWifi();
        request = new ConnectivityManager.NetworkCallback() {
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (request != this) return;
                if (!DvrNetwork.hasCameraRoute(properties)) {
                    if (network.equals(camera)) fail("Il percorso locale verso la dashcam si è interrotto.");
                    return;
                }
                if (original != null && !isWifi(original)) {
                    fail("Il telefono ha lasciato il Wi-Fi già attivo. La seconda connessione è stata chiusa.");
                    return;
                }
                if (camera == null) {
                    camera = network;
                    main.removeCallbacks(timeout);
                    listener.onConnected();
                }
            }

            @Override public void onLost(Network network) {
                if (request == this) fail("Collegamento alla dashcam interrotto.");
            }

            @Override public void onUnavailable() {
                if (request == this) fail("Collegamento alla dashcam non riuscito. Controlla rete e password.");
            }
        };
        try {
            if (original != null) watchOriginal(original);
            connections.requestNetwork(specified, request, main, TIMEOUT_MS);
            main.postDelayed(timeout, TIMEOUT_MS);
        } catch (RuntimeException error) {
            close();
            throw error;
        }
    }

    private void watchOriginal(Network original) {
        originalWatch = new ConnectivityManager.NetworkCallback() {
            @Override public void onLost(Network network) {
                if (originalWatch == this && original.equals(network)) {
                    fail("Il Wi-Fi già attivo si è interrotto. La seconda connessione è stata chiusa.");
                }
            }
        };
        connections.registerNetworkCallback(wifiRequest().build(), originalWatch, main);
    }

    private static NetworkRequest.Builder wifiRequest() {
        return new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    @SuppressWarnings("deprecation")  // Snapshot of the connection already in use before requesting the camera.
    private Network existingWifi() {
        Network candidate = null;
        for (Network network : connections.getAllNetworks()) {
            if (!isWifi(network) || DvrNetwork.hasCameraRoute(connections.getLinkProperties(network))) continue;
            if (candidate != null) return null;
            candidate = network;
        }
        return candidate;
    }

    private boolean isWifi(Network network) {
        NetworkCapabilities capabilities = connections.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    private void fail(String message) {
        close();
        listener.onEnded(message);
    }

    @Override public void close() {
        main.removeCallbacks(timeout);
        ConnectivityManager.NetworkCallback pending = request;
        ConnectivityManager.NetworkCallback watch = originalWatch;
        request = null;
        originalWatch = null;
        camera = null;
        unregister(pending);
        unregister(watch);
    }

    private void unregister(ConnectivityManager.NetworkCallback callback) {
        if (callback == null) return;
        try {
            connections.unregisterNetworkCallback(callback);
        } catch (IllegalArgumentException alreadyReleased) {
            // Android can already have removed a request after its timeout.
        }
    }
}
