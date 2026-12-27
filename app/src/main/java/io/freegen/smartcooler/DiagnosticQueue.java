package io.freegen.smartcooler;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;

/** Durable, bounded FIFO of fault reports. No Android dependencies; safe to unit test. */
final class DiagnosticQueue {
    static final int MAX_ITEMS = 48;
    static final int MAX_REPORT_BYTES = 96 * 1024;

    static final class Item {
        final File file;
        final String body;
        Item(File file, String body) { this.file = file; this.body = body; }
    }

    private DiagnosticQueue() {}

    static synchronized boolean enqueue(File dir, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_REPORT_BYTES || (!dir.isDirectory() && !dir.mkdirs())) return false;
        // Write temp -> sync -> rename. A process killed during the write leaves no partial report.
        File temp = new File(dir, ".writing-" + UUID.randomUUID());
        File finalFile = new File(dir, String.format(java.util.Locale.US, "event-%013d-%s.json",
                System.currentTimeMillis(), UUID.randomUUID()));
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) {
                output.write(bytes);
                output.flush();
                output.getFD().sync();
            }
            if (!temp.renameTo(finalFile)) return false;
            File[] items = list(dir);
            for (int i = 0; i < items.length - MAX_ITEMS; i++) items[i].delete();
            return true;
        } catch (IOException error) {
            return false;
        } finally {
            temp.delete();
        }
    }

    static synchronized Item peek(File dir) {
        for (File file : list(dir)) {
            try {
                if (file.length() <= 0 || file.length() > MAX_REPORT_BYTES) {
                    file.delete();
                    continue;
                }
                try (FileInputStream input = new FileInputStream(file)) {
                    byte[] bytes = new byte[(int)file.length()];
                    int offset = 0;
                    while (offset < bytes.length) {
                        int count = input.read(bytes, offset, bytes.length - offset);
                        if (count < 0) throw new IOException("short read");
                        offset += count;
                    }
                    return new Item(file, new String(bytes, StandardCharsets.UTF_8));
                }
            } catch (IOException ignored) {
                // Keep a report if a read failed transiently; never silently acknowledge it.
                return null;
            }
        }
        return null;
    }

    static synchronized Item last(File dir) {
        File[] files = list(dir);
        if (files.length == 0) return null;
        File f = files[files.length - 1];
        try { return new Item(f, new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)); }
        catch (IOException ignored) { return null; }
    }

    static synchronized int count(File dir) { return list(dir).length; }

    static synchronized void ack(Item item) {
        if (item != null) item.file.delete();
    }

    static synchronized void clear(File dir) {
        for (File file : list(dir)) file.delete();
    }

    private static File[] list(File dir) {
        File[] files = dir.listFiles(f -> f.isFile() && f.getName().startsWith("event-") && f.getName().endsWith(".json"));
        if (files == null) return new File[0];
        Arrays.sort(files, Comparator.comparing(File::getName));
        return files;
    }

    static String tail(String input, int maxCharacters) {
        if (input == null) return "";
        if (maxCharacters <= 0) return "";
        if (input.length() <= maxCharacters) return input;
        String text = input.substring(input.length() - maxCharacters);
        int newline = text.indexOf('\n');
        if (newline >= 0 && newline < 250 && newline + 1 < text.length()) return text.substring(newline + 1);
        return text;
    }

    /** Whitelist-style field selection happens in CrashReporter; this scrubs free text. */
    static String redact(String text) {
        if (text == null) return "";
        return text.replaceAll("(?i)https?://[^\\s<>\\\"]+", "[URL]")
                .replaceAll("(?i)\\b(?:authorization|cookie)\\s*[:=][^\\r\\n]*", "[SECRET_HEADER]")
                .replaceAll("(?i)(?<![0-9a-f])(?:[0-9a-f]{2}:){5}[0-9a-f]{2}(?![0-9a-f])", "[MAC]")
                .replaceAll("(?<![0-9])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9])", "[IP]")
                .replaceAll("(?i)\\b(?:device[_ -]?id|id)\\s*[:=]\\s*[0-9a-f]{12}\\b", "deviceId=[REDACTED]")
                .replaceAll("(?i)\\b(ssid|password|passwd|token|pin|cookie|authorization|api[_-]?key)\\s*[:=]\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s,;]+)", "$1=[REDACTED]");
    }
}
