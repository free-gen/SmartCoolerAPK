package io.freegen.smartcooler;

import android.net.Network;
import android.os.SystemClock;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * Low-overhead cold-discovery signals, requiring neither root nor any ESP32 change.
 * The TCP connection is always pinned to the chosen Android Wi-Fi Network.
 * The optional ICMP attempt is bound to its Wi-Fi NetworkInterface; when Android
 * cannot supply that interface, TCP and the HTTP fallback still work.
 *
 * An unsuccessful fast check is NEVER interpreted as proof that no device exists.
 */
final class FastHostProbe {
    private static final int TCP_CONNECT_TIMEOUT_MS = 350;
    private static final int ICMP_TIMEOUT_MS = 300;
    private static final int HTTP_PORT = 80;

    private FastHostProbe() { }

    static NetworkInterface wifiInterface(String localWifiIp, ScanTrace trace) {
        try {
            NetworkInterface selected = NetworkInterface.getByInetAddress(
                    InetAddress.getByName(localWifiIp));
            if (selected == null) {
                trace.setFastInterfaceContext("No NetworkInterface for selected Wi-Fi IPv4; "
                        + "ICMP is skipped; TCP and HTTP fallback stay enabled");
            } else {
                trace.setFastInterfaceContext("ICMP interface: " + selected.getName()
                        + "; address: " + localWifiIp);
            }
            return selected;
        } catch (Exception e) {
            trace.setFastInterfaceContext("ICMP interface lookup failed: "
                    + e.getClass().getSimpleName() + "; TCP/HTTP unaffected");
            trace.noteFast(localWifiIp, "ICMP_SETUP", "ERROR", 0, e);
            return null;
        }
    }

    /** Non-null signal means a host is worth immediate HTTP /data verification. */
    static String candidateSignal(Network network, NetworkInterface wifiInterface,
                               String host, ScanTrace trace) {
        long started = SystemClock.elapsedRealtime();
        try (Socket socket = network.getSocketFactory().createSocket()) {
            socket.connect(new InetSocketAddress(host, HTTP_PORT), TCP_CONNECT_TIMEOUT_MS);
            trace.noteFast(host, "TCP_80", "OPEN",
                    SystemClock.elapsedRealtime() - started, null);
            return "TCP_80";
        } catch (SocketTimeoutException e) {
            trace.noteFast(host, "TCP_80", "TIMEOUT",
                    SystemClock.elapsedRealtime() - started, e);
        } catch (IOException e) {
            String outcome = "CONNECTION_REFUSED".equals(ProbeError.classify(e))
                    ? "REFUSED" : "ERROR";
            trace.noteFast(host, "TCP_80", outcome,
                    SystemClock.elapsedRealtime() - started, e);
        } catch (RuntimeException e) {
            trace.noteFast(host, "TCP_80", "ERROR",
                    SystemClock.elapsedRealtime() - started, e);
        }

        if (Thread.currentThread().isInterrupted()) return null;
        if (wifiInterface == null) {
            trace.noteFast(host, "ICMP", "NO_INTERFACE", 0, null);
            return null;
        }
        started = SystemClock.elapsedRealtime();
        try {
            boolean reachable = InetAddress.getByName(host)
                    .isReachable(wifiInterface, 0, ICMP_TIMEOUT_MS);
            trace.noteFast(host, "ICMP", reachable ? "REACHABLE" : "NO_REPLY",
                    SystemClock.elapsedRealtime() - started, null);
            return reachable ? "ICMP" : null;
        } catch (IOException | RuntimeException e) {
            trace.noteFast(host, "ICMP", "ERROR",
                    SystemClock.elapsedRealtime() - started, e);
            return null;
        }
    }
}
