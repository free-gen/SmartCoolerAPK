package io.freegen.smartcooler;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/** Pick a *validated internet* network, even when WebView is bound to ESP32 Wi-Fi AP. */
final class InternetNetwork {
    private InternetNetwork() {}

    static Network find(ConnectivityManager manager) {
        if (manager == null) return null;
        Network active = manager.getActiveNetwork();
        if (hasInternet(manager, active)) return active;
        for (Network network : manager.getAllNetworks()) {
            if (hasInternet(manager, network)) return network;
        }
        return null;
    }

    private static boolean hasInternet(ConnectivityManager manager, Network network) {
        if (network == null) return false;
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
        return capabilities != null
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }
}
