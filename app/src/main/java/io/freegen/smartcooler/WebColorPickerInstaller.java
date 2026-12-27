package io.freegen.smartcooler;

import android.app.Activity;
import android.webkit.WebView;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Installs the offline iro.js color picker into the verified Smart Cooler WebView page.
 * No JavaScript bridge is exposed to firmware pages; the adapter uses DOM events only.
 */
final class WebColorPickerInstaller {
    private static String scripts;

    private WebColorPickerInstaller() { }

    static void install(Activity activity, WebView web) {
        try {
            if (scripts == null) {
                // Both scripts are APK assets; no network is needed on the phone.
                scripts = readAsset(activity, "iro.min.js") + "\n;\n"
                        + readAsset(activity, "smartcooler-color-picker.js");
            }
            String palette = "window.__smartCoolerColorPickerTheme={"
                    + "panel:'" + hexColor(activity.getColor(R.color.sc_control_fill)) + "',"
                    + "text:'" + hexColor(activity.getColor(R.color.sc_text_primary)) + "',"
                    + "secondary:'" + hexColor(activity.getColor(R.color.sc_text_secondary)) + "',"
                    + "border:'" + cssColor(activity.getColor(R.color.sc_border_color)) + "'"
                    + "};\n";
            // Only used by MainActivity for an already verified, selected device URL.
            web.evaluateJavascript(palette + scripts, null);
        } catch (IOException | RuntimeException error) {
            // A missing/unsupported optional picker must not break the normal WebView.
            CrashReporter.recordIssue("ColorPickerInstallationFailure", "Unable to install offline color picker", error);
        }
    }

    private static String hexColor(int color) {
        return String.format(Locale.US, "#%06X", color & 0xFFFFFF);
    }

    private static String cssColor(int color) {
        int alpha = (color >>> 24) & 0xFF;
        int red = (color >>> 16) & 0xFF;
        int green = (color >>> 8) & 0xFF;
        int blue = color & 0xFF;

        return String.format(Locale.US, "rgba(%d,%d,%d,%.3f)",
                red, green, blue, alpha / 255f);
    }

    private static String readAsset(Activity activity, String name) throws IOException {
        try (InputStream stream = activity.getAssets().open(name)) {
            byte[] buffer = new byte[4096];
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            int read;
            while ((read = stream.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
