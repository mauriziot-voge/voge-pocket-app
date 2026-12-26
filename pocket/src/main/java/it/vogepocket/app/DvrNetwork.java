// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;

final class DvrNetwork {
    // The address is valid for this app only on the camera's directly connected Wi-Fi subnet.
    private static final InetAddress CAMERA_ADDRESS = cameraAddress();

    private static InetAddress cameraAddress() {
        try {
            return InetAddress.getByAddress(new byte[] {(byte) 192, 72, 1, 1});
        } catch (UnknownHostException invalidAddress) {
            throw new AssertionError(invalidAddress);
        }
    }

    static boolean hasCameraRoute(LinkProperties properties) {
        if (properties == null) return false;
        for (LinkAddress local : properties.getLinkAddresses()) {
            InetAddress address = local.getAddress();
            int prefix = local.getPrefixLength();
            if (address.getAddress().length == 4 && prefix >= 16 && !address.equals(CAMERA_ADDRESS)
                    && new IpPrefix(address, prefix).contains(CAMERA_ADDRESS)) return true;
        }
        return false;
    }

    @SuppressWarnings("deprecation")  // This is a one-shot lookup of the user's already connected network.
    static Network requireCameraWifi(ConnectivityManager manager) throws IOException {
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities == null || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
            if (hasCameraRoute(manager.getLinkProperties(network))) return network;
        }
        throw new IOException("Collega il telefono al Wi-Fi della dashcam e riprova.");
    }

    static CameraDvr client(Network network) {
        return client(network, CameraDvr.HOST);
    }

    static CameraDvr client(Network network, String host) {
        return new CameraDvr(URI.create("http://" + host + "/"),
                url -> (HttpURLConnection) network.openConnection(url, Proxy.NO_PROXY));
    }
}
