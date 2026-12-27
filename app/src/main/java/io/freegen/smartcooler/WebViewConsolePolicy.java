package io.freegen.smartcooler;

/** Filters expected WebView console noise without masking real JS exceptions. */
final class WebViewConsolePolicy {
    private WebViewConsolePolicy() {}

    static boolean isExpectedNoise(String message, boolean inDeviceSelector,
                                   boolean activityResumed) {
        if (message == null) return false;
        if (message.contains("Ignored attempt to cancel a touchstart event with cancelable=false")) {
            return true;
        }
        // A hidden WebView may still run the ESP32 frontend's fetch() polling.
        // Disconnected / background requests are not APK crashes.
        return (inDeviceSelector || !activityResumed)
                && message.contains("TypeError: Failed to fetch");
    }
}
