package io.freegen.smartcooler;

import android.app.Application;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Device-local diagnostic journal. Never uploads data.
 */
public final class CrashReporter {
    private static final String TAG = "SmartCooler";
    private static final String LOG_NAME = "smartcooler-diagnostics.txt";
    private static final String CRASH_NAME = "smartcooler-crash.flag";
    private static final String REPORT_PREFERENCES = "diagnostics";
    private static final long MAX_BYTES = 192 * 1024;
    private static Context app;
    private static String sessionId = "not-started";
    private static String stage = "initializing";
    private static boolean foreground;
    private static long startElapsedMs;

    private CrashReporter() {}

    public static synchronized void install(Application application) {
        app = application.getApplicationContext();
        sessionId = UUID.randomUUID().toString().substring(0, 8);
        startElapsedMs = SystemClock.elapsedRealtime();
        stage = "application-created";
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try { recordCrash("Uncaught exception on thread " + thread.getName(), throwable); }
            catch (Throwable ignored) { /* Never prevent OS crash handling. */ }
            if (previous != null) previous.uncaughtException(thread, throwable);
            else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
        log("APP_START; session=" + sessionId + "; Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + "); " + Build.MANUFACTURER + " " + Build.MODEL);
    }

    public static synchronized void stage(String next) {
        if (!next.equals(stage)) {
            stage = next;
            log("STAGE " + next);
        }
    }

    public static synchronized void foreground(boolean visible) {
        if (foreground != visible) {
            foreground = visible;
            log(visible ? "APP_FOREGROUND" : "APP_BACKGROUND");
        }
    }

    public static synchronized void log(String message) {
        Log.i(TAG, message);
        write("INFO", message);
    }

    public static synchronized void error(String message, Throwable error) {
        Log.e(TAG, message, error);
        write("ERROR", message + (error == null ? "" : "\n" + stack(error)));
    }

    /** A recoverable but unexpected failure, written to the local journal. */
    public static synchronized void recordIssue(String type, String message, Throwable error) {
        write("ISSUE", type + ": " + message + (error == null ? "" : "\n" + stack(error)));
    }

    public static synchronized void recordCrash(String message) { recordCrash(message, null); }

    public static synchronized void recordCrash(String message, Throwable error) {
        write("FATAL", message + (error == null ? "" : "\n" + stack(error)));
        if (app == null) return;
        try (FileOutputStream stream = new FileOutputStream(new File(app.getFilesDir(), CRASH_NAME))) {
            stream.write(DiagnosticQueue.redact(message).getBytes(StandardCharsets.UTF_8));
            stream.flush();
            stream.getFD().sync();
        } catch (Exception ignored) { }
    }

    public static synchronized void recordRendererExit(String component, boolean didCrash, int priority) {
        recordRendererExit(component, didCrash, priority, false);
    }

    /**
     * A recoverable renderer exit is locally logged, but must NOT
     * leave a fatal-crash marker: otherwise the next normal launch shows the
     * "Try again" screen even after the WebView was successfully recreated.
     * The fatal marker is retained only if automatic recovery was not possible.
     */
    public static synchronized void recordRendererExit(String component, boolean didCrash,
                                                       int priority, boolean recoveryPlanned) {
        String message = component + " renderer terminated; didCrash=" + didCrash
                + "; rendererPriorityAtExit=" + priority
                + "; recoveryPlanned=" + recoveryPlanned;
        write(recoveryPlanned ? "ISSUE" : "FATAL", message);
        if (app == null) return;
        if (!recoveryPlanned) {
            try (FileOutputStream stream = new FileOutputStream(new File(app.getFilesDir(), CRASH_NAME))) {
                stream.write(message.getBytes(StandardCharsets.UTF_8));
                stream.flush();
                stream.getFD().sync();
            } catch (Exception ignored) { }
        }
    }

    /** API 30+ can identify Java/native crashes and ANRs from a previous process. */
    public static synchronized void capturePreviousSystemExit() {
        if (app == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            SharedPreferences prefs = app.getSharedPreferences(REPORT_PREFERENCES, Context.MODE_PRIVATE);
            long checkedThrough = prefs.getLong("last_exit_timestamp", 0L);
            ActivityManager manager = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) return;
            List<ApplicationExitInfo> exits = manager.getHistoricalProcessExitReasons(app.getPackageName(), 0, 8);
            long newest = checkedThrough;
            for (ApplicationExitInfo info : exits) {
                if (!app.getPackageName().equals(info.getProcessName())) continue;
                long timestamp = info.getTimestamp();
                if (timestamp <= checkedThrough) continue;
                newest = Math.max(newest, timestamp);
                int reason = info.getReason();
                String desc = "Android previous process exit: reason=" + reason
                        + ", status=" + info.getStatus() + ", timestamp=" + timestamp
                        + ", importance=" + info.getImportance()
                        + ", lastPssKiB=" + info.getPss()
                        + ", lastRssKiB=" + info.getRss()
                        + ", details=" + info.getDescription();
                if (reason == ApplicationExitInfo.REASON_CRASH
                        || reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                        || reason == ApplicationExitInfo.REASON_ANR
                        || reason == ApplicationExitInfo.REASON_INITIALIZATION_FAILURE
                        || reason == ApplicationExitInfo.REASON_LOW_MEMORY) {
                    recordIssue("AndroidPreviousProcessExit", desc, null);
                } else log(desc);
            }
            if (newest > checkedThrough) prefs.edit().putLong("last_exit_timestamp", newest).commit();
        } catch (RuntimeException e) { error("Could not read historical process exit reasons", e); }
    }

    public static synchronized boolean hasPendingCrash() {
        return app != null && new File(app.getFilesDir(), CRASH_NAME).exists();
    }

    public static synchronized void clearPendingCrash() {
        if (app != null) new File(app.getFilesDir(), CRASH_NAME).delete();
    }

    public static synchronized String readLog() {
        if (app == null) return "No application context";
        File file = new File(app.getFilesDir(), LOG_NAME);
        if (!file.exists()) return "No diagnostic events recorded yet";
        try (FileInputStream stream = new FileInputStream(file)) {
            long skip = Math.max(0, file.length() - MAX_BYTES);
            while (skip > 0) { long count = stream.skip(skip); if (count <= 0) break; skip -= count; }
            byte[] bytes = new byte[(int)Math.min(file.length(), MAX_BYTES)];
            int offset = 0;
            while (offset < bytes.length) {
                int count = stream.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            return new String(bytes, 0, offset, StandardCharsets.UTF_8);
        } catch (Exception e) { return "Unable to read journal: " + e.getClass().getSimpleName(); }
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static void write(String level, String message) {
        if (app == null) return;
        File file = new File(app.getFilesDir(), LOG_NAME);
        try {
            if (file.length() > MAX_BYTES) {
                try (FileOutputStream output = new FileOutputStream(file, false)) {
                    output.write("--- Journal rotated ---\n".getBytes(StandardCharsets.UTF_8));
                }
            }
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            String line = time + " session=" + sessionId + " " + level + " " + message + "\n";
            try (FileOutputStream stream = new FileOutputStream(file, true)) {
                stream.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { /* Never fail the application while logging. */ }
    }

    private static String stack(Throwable throwable) {
        if (throwable == null) return "";
        StringWriter output = new StringWriter();
        throwable.printStackTrace(new PrintWriter(output));
        return output.toString();
    }
}
