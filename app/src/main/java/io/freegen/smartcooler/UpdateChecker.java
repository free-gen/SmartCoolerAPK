package io.freegen.smartcooler;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** One check per launch: Install via Android installer, or open official GitHub release. */
final class UpdateChecker {
    private static final String API_URL =
            "https://api.github.com/repos/free-gen/SmartCoolerAPK/releases/latest";
    private static final String RELEASE_PAGE =
            "https://github.com/free-gen/SmartCoolerAPK/releases/latest";
    private static final String APK_MIME = "application/vnd.android.package-archive";

    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean destroyed;
    private File awaitingInstallPermission;

    private static final class Asset {
        final String url;
        final String digest;
        final long size;
        Asset(String url, String digest, long size) {
            this.url = url;
            this.digest = digest;
            this.size = size;
        }
    }

    UpdateChecker(Activity activity) {
        this.activity = activity;
    }

    void checkOnce() {
        worker.execute(() -> {
            try {
                ConnectivityManager manager = (ConnectivityManager)
                        activity.getSystemService(Activity.CONNECTIVITY_SERVICE);
                Network internet = InternetNetwork.find(manager);
                if (internet == null) {
                    CrashReporter.log("Update check skipped: no validated internet network");
                    return;
                }
                JSONObject release = requestRelease(internet);
                if (release == null) return;

                String version = release.optString("tag_name");
                if (!UpdateVersion.isNewer(version, BuildConfig.VERSION_NAME)) return;

                Asset asset = getVerifiedAssetMetadata(release, version);
                String notes = release.optString("body", "").trim();
                main.post(() -> showAvailable(version, notes, asset));
            } catch (Exception error) {
                // Updating must never interfere with local ESP32 operation.
                CrashReporter.log("GitHub update check skipped: "
                        + error.getClass().getSimpleName());
            }
        });
    }

    private JSONObject requestRelease(Network network) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)
                network.openConnection(new URL(API_URL));
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(6000);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "SmartCoolerAndroid/" + BuildConfig.VERSION_NAME);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            try (InputStream stream = connection.getInputStream()) {
                byte[] buffer = new byte[48000];
                int length = 0;
                while (length < buffer.length) {
                    int read = stream.read(buffer, length, buffer.length - length);
                    if (read < 0) break;
                    length += read;
                }
                if (length == 0 || length == buffer.length) return null;
                return new JSONObject(new String(buffer, 0, length, StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private Asset getVerifiedAssetMetadata(JSONObject release, String tag) {
        JSONArray assets = release.optJSONArray("assets");
        if (assets == null) return null;
        for (int index = 0; index < assets.length(); index++) {
            JSONObject entry = assets.optJSONObject(index);
            if (entry == null) continue;
            String name = entry.optString("name", "");
            String url = entry.optString("browser_download_url", "");
            String digest = entry.optString("digest", "");
            long size = entry.optLong("size", -1L);
            if (ReleaseAssetPolicy.isTrusted(tag, name, url, digest, size)) {
                return new Asset(url, digest, size);
            }
        }
        CrashReporter.log("Update: no verifiable SmartCooler.apk asset; GitHub only");
        return null;
    }

    private void showAvailable(String version, String notes, Asset asset) {
        if (destroyed || activity.isFinishing()) return;
        String description = notes.isEmpty()
                ? "A new Smart Cooler version is available on GitHub."
                : notes.substring(0, Math.min(700, notes.length()));

        AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
                .setTitle("Update available: " + version)
                .setMessage(description)
                .setNegativeButton("Later", null)
                .setNeutralButton("GitHub", (d, which) -> openGitHub());

        if (asset != null) {
            dialog.setPositiveButton("Install", (d, which) -> downloadUpdate(asset));
        }
        dialog.show();
    }

    private void openGitHub() {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(RELEASE_PAGE)));
        } catch (ActivityNotFoundException error) {
            Toast.makeText(activity, "No browser available", Toast.LENGTH_LONG).show();
        }
    }

    private void downloadUpdate(Asset asset) {
        if (destroyed || activity.isFinishing()) return;
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AlertDialog downloading = new AlertDialog.Builder(activity)
                .setTitle("Downloading update")
                .setMessage("Downloading SmartCooler.apk from GitHub...")
                .setNegativeButton("Cancel", (dialog, which) -> cancelled.set(true))
                .setCancelable(false)
                .create();
        downloading.show();

        worker.execute(() -> {
            File file = null;
            try {
                ConnectivityManager manager = (ConnectivityManager)
                        activity.getSystemService(Activity.CONNECTIVITY_SERVICE);
                Network internet = InternetNetwork.find(manager);
                if (internet == null) throw new IllegalStateException("No internet connection");
                file = downloadVerifiedApk(internet, asset, cancelled);
                if (cancelled.get() || destroyed) {
                    deleteSilently(file);
                    return;
                }
                verifyPackageAndVersion(file);
                final File apk = file;
                main.post(() -> {
                    downloading.dismiss();
                    if (!destroyed && !cancelled.get() && !activity.isFinishing()) {
                        offerSystemInstall(apk);
                    } else {
                        deleteSilently(apk);
                    }
                });
            } catch (Exception error) {
                deleteSilently(file);
                if (!cancelled.get()) CrashReporter.recordIssue("UpdateDownloadOrVerificationFailure",
                        "User-requested update download or verification failed", error);
                main.post(() -> {
                    downloading.dismiss();
                    if (!destroyed && !cancelled.get() && !activity.isFinishing()) {
                        new AlertDialog.Builder(activity)
                                .setTitle("Update failed")
                                .setMessage("Could not download or verify the APK. "
                                        + "You can install it from the official GitHub release instead.")
                                .setNegativeButton("Close", null)
                                .setPositiveButton("GitHub", (dialog, which) -> openGitHub())
                                .show();
                    }
                });
            }
        });
    }

    private File downloadVerifiedApk(Network network, Asset asset, AtomicBoolean cancelled)
            throws Exception {
        File directory = new File(activity.getCacheDir(), "updates");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("Cannot create update cache");
        }
        File downloaded = new File(directory, "SmartCooler.apk");
        // Existing cached APK must never be shared if this download fails.
        if (downloaded.exists() && !downloaded.delete()) {
            throw new IllegalStateException("Cannot replace cached APK");
        }

        HttpURLConnection connection = (HttpURLConnection)
                network.openConnection(new URL(asset.url));
        try {
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("User-Agent", "SmartCoolerAndroid/" + BuildConfig.VERSION_NAME);
            connection.setInstanceFollowRedirects(true);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK ||
                    !"https".equalsIgnoreCase(connection.getURL().getProtocol())) {
                throw new IllegalStateException("Invalid GitHub download response");
            }

            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long bytes = 0L;
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(downloaded)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (cancelled.get() || destroyed) {
                        throw new IllegalStateException("Cancelled");
                    }
                    bytes += n;
                    if (bytes > ReleaseAssetPolicy.MAX_APK_BYTES || bytes > asset.size) {
                        throw new IllegalStateException("Unexpected APK size");
                    }
                    output.write(buffer, 0, n);
                    sha256.update(buffer, 0, n);
                }
                output.getFD().sync();
            }
            if (bytes != asset.size ||
                    !ReleaseAssetPolicy.isExpectedDigest(asset.digest,
                            ReleaseAssetPolicy.digestHex(sha256.digest()))) {
                throw new IllegalStateException("APK download integrity mismatch");
            }
            return downloaded;
        } catch (Exception error) {
            deleteSilently(downloaded);
            throw error;
        } finally {
            connection.disconnect();
        }
    }

    private void verifyPackageAndVersion(File downloaded) throws Exception {
        PackageManager packageManager = activity.getPackageManager();
        PackageInfo candidate = packageManager.getPackageArchiveInfo(
                downloaded.getAbsolutePath(), 0);
        PackageInfo installed = packageManager.getPackageInfo(activity.getPackageName(), 0);
        if (candidate == null || installed == null ||
                !activity.getPackageName().equals(candidate.packageName)) {
            throw new IllegalStateException("Wrong or unreadable Android application package");
        }
        long nextVersion = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? candidate.getLongVersionCode() : candidate.versionCode;
        long currentVersion = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? installed.getLongVersionCode() : installed.versionCode;
        if (nextVersion <= currentVersion) {
            throw new IllegalStateException("Downloaded APK is not a newer version");
        }
        // Android's system Package Installer verifies APK signing certificates.
        // Do not repeat the unreliable getPackageArchiveInfo(signingInfo) check
        // that blocked valid updates on some Android 10 devices.
    }

    private void offerSystemInstall(File file) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !activity.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity)
                    .setTitle("Allow installation")
                    .setMessage("To install this update, allow Smart Cooler to install "
                            + "apps from this source in Android settings.")
                    .setNegativeButton("Later", null)
                    .setNeutralButton("GitHub", (dialog, which) -> openGitHub())
                    .setPositiveButton("Settings", (dialog, which) -> {
                        awaitingInstallPermission = file;
                        try {
                            activity.startActivity(new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName())));
                        } catch (ActivityNotFoundException error) {
                            awaitingInstallPermission = null;
                            Toast.makeText(activity, "Open Android app settings to allow installs",
                                    Toast.LENGTH_LONG).show();
                        }
                    })
                    .show();
            return;
        }
        launchSystemInstaller(file);
    }

    private void launchSystemInstaller(File file) {
        try {
            Uri apkUri = ApkFileProvider.uri(activity.getPackageName());
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, APK_MIME);
            intent.setClipData(ClipData.newUri(activity.getContentResolver(),
                    "Smart Cooler update", apkUri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (RuntimeException error) {
            CrashReporter.recordIssue("UpdateInstallerFailure",
                    "Android installer unavailable", error);
            new AlertDialog.Builder(activity)
                    .setTitle("Installer unavailable")
                    .setMessage("Please install the update from GitHub instead.")
                    .setNegativeButton("Close", null)
                    .setPositiveButton("GitHub", (dialog, which) -> openGitHub())
                    .show();
        }
    }

    void onResume() {
        File pending = awaitingInstallPermission;
        if (pending == null) return;
        awaitingInstallPermission = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                activity.getPackageManager().canRequestPackageInstalls()) {
            if (pending.isFile()) launchSystemInstaller(pending);
        }
    }

    private static void deleteSilently(File file) {
        if (file != null && file.exists()) file.delete();
    }

    void close() {
        destroyed = true;
        awaitingInstallPermission = null;
        worker.shutdownNow();
    }
}
