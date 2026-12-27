package io.freegen.smartcooler;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Locale;

/** Maps transport exceptions to scan outcomes without guessing the cause of a ConnectException. */
final class ProbeError {
    private ProbeError() { }

    static String classify(IOException error) {
        if (error instanceof SocketTimeoutException) return "TIMEOUT";
        if (error instanceof ConnectException && isRefused(error)) return "CONNECTION_REFUSED";
        return "NETWORK_ERROR";
    }

    private static boolean isRefused(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null) {
                String normalized = message.toLowerCase(Locale.ROOT);
                if (normalized.contains("econnrefused")
                        || normalized.contains("connection refused")) return true;
            }
            if (cause == cause.getCause()) break;
        }
        return false;
    }
}
