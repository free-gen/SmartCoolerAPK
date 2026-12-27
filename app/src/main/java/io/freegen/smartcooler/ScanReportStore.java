package io.freegen.smartcooler;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Keeps the latest scan diagnostics on this device; never uploads them. */
final class ScanReportStore {
    private static final String LATEST_NAME = "latest-scan-report.txt";
    private static final int MAX_REPORT_BYTES = 48_000;

    private ScanReportStore() { }

    static boolean saveLatest(Context context, String content) {
        if (context == null || content == null || content.trim().isEmpty()) return false;
        try {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_REPORT_BYTES) {
                int length = content.length();
                do {
                    length = length * 3 / 4;
                    bytes = content.substring(0, length).getBytes(StandardCharsets.UTF_8);
                } while (bytes.length > MAX_REPORT_BYTES && length > 1);
            }
            try (FileOutputStream stream = new FileOutputStream(new File(context.getFilesDir(), LATEST_NAME))) {
                stream.write(bytes);
                stream.flush();
            }
            return true;
        } catch (Exception e) {
            CrashReporter.error("Unable to save local scan report", e);
            return false;
        }
    }

    static String readLatest(Context context) {
        if (context == null) return null;
        File file = new File(context.getFilesDir(), LATEST_NAME);
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_REPORT_BYTES) return null;
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) return null;
                offset += count;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception ignored) { return null; }
    }
}
