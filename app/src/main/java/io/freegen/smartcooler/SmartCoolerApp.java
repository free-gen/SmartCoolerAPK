package io.freegen.smartcooler;

import android.app.Application;

/** Installs crash reporting before Activity or WebView creation. */
public final class SmartCoolerApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        CrashReporter.install(this);
        CrashReporter.capturePreviousSystemExit();
        CrashReporter.log("Application startup hooks registered");
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        CrashReporter.log("ANDROID_TRIM_MEMORY level=" + level);
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        CrashReporter.log("ANDROID_LOW_MEMORY callback");
    }
}
