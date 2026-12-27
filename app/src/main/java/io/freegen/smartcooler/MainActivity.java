package io.freegen.smartcooler;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.HttpAuthHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class MainActivity extends Activity {
    private static final String KEY_LAST_IP = "last_ip";
    private static final String KEY_DEVICE_ID = "selected_device_id";
    private static final String KEY_INTERFACE_PREFIX = "interface_for_";
    private static final String KEY_AUTO_OPEN_DEVICE_ID = "auto_open_device_id";
    private static final long CHECK_EVERY_MS = 8000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService probes = Executors.newFixedThreadPool(32);
    private final ExecutorService manualWorker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean checking = new AtomicBoolean(false);
    private final AtomicBoolean manualLookupInProgress = new AtomicBoolean(false);
    private final AtomicInteger scanGeneration = new AtomicInteger();

    private ConnectivityManager connectivity;
    private UpdateChecker updateChecker;
    private ConnectivityManager.NetworkCallback networkCallback;
    private WebView web;
    private FrameLayout screenRoot;
    private final RendererRecoveryPolicy rendererRecoveryPolicy = new RendererRecoveryPolicy();
    private final WebViewLoadPolicy webViewLoadPolicy = new WebViewLoadPolicy();
    private volatile boolean activityResumed;
    private boolean rendererRecoveryPending;
    private boolean rendererRecoveryInProgress;
    private View statusOverlay;
    private TextView statusTitle;
    private TextView statusDetail;
    private View chooserOverlay;
    private LinearLayout chooserList;
    private ProgressBar chooserProgress;
    private TextView scanPercent;
    private TextView scanButton;
    private TextView scanReportButton;
    private SavedDeviceCatalog savedDevices;
    private volatile boolean scanRequested;
    private volatile String lastScanReport;
    private int wifiMissingCount;

    private volatile String currentIp;
    private volatile Network currentNetwork;
    private volatile String selectedDeviceId;
    private volatile InterfaceOption selectedInterface = InterfaceOption.V3;
    private volatile boolean chooserRequested;
    private volatile boolean pageFailed = true;
    private volatile boolean closing = false;
    private String lastStatusTitle = "";

    // HTTP Basic authentication credentials for the current app session.
    private volatile HttpCredentials httpCredentials;
    private final AtomicBoolean authDialogOpen = new AtomicBoolean(false);
    private boolean webAuthAttempted;

    private final Runnable periodicCheck = new Runnable() {
        @Override public void run() {
            if (closing) return;
            // Only verify the selected device. NEVER start a subnet scan automatically.
            if (activityResumed && !chooserRequested && selectedDeviceId != null) checkConnection();
            main.postDelayed(this, CHECK_EVERY_MS);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashReporter.stage("main-create");
        CrashReporter.log("MainActivity.onCreate start");
        connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        CrashReporter.stage("webview-create");
        CrashReporter.log("Creating Android WebView");
        createScreen();
        CrashReporter.log("WebView created");
        CrashReporter.stage("device-selector");
        savedDevices = SavedDeviceStore.load(getPreferences(MODE_PRIVATE));
        // One-time migration: never resurrect a device the user later deletes.
        if (!getPreferences(MODE_PRIVATE).getBoolean("inventory_migrated", false)) {
            String oldId = getPreferences(MODE_PRIVATE).getString(KEY_DEVICE_ID, null);
            String oldIp = getPreferences(MODE_PRIVATE).getString(KEY_LAST_IP, null);
            if (oldId != null && savedDevices.find(oldId) == null
                    && savedDevices.upsert(oldId, oldIp, false)) {
                savedDevices.setInterface(oldId, savedInterface(oldId).path);
                SavedDeviceStore.save(getPreferences(MODE_PRIVATE), savedDevices);
            }
            getPreferences(MODE_PRIVATE).edit().putBoolean("inventory_migrated", true).apply();
        }
        // Always show the inventory. Scan ONLY after a deliberate tap.
        chooserRequested = true;
        showChooserUi(false);
        // Wait for the decor view to attach before hiding system bars.
        getWindow().getDecorView().post(this::enableImmersiveMode);

        configureWebView();

        registerWifiObserver();
        CrashReporter.log("Start selected-device connection checks (manual subnet scans only)");
        updateChecker = new UpdateChecker(this);
        updateChecker.checkOnce(); // GitHub is checked once per launch, never periodically.

        openPreferredDeviceAtStartup();
    }

    /** Configure only the WebView wrapper; the HTML/CSS still comes from the ESP32. */
    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true); // JS использует localStorage.
        settings.setSupportMultipleWindows(true); // target="_blank" открываем снаружи.
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        // Themes (Light / Dark / PlayStation) are selected by CSS data-theme on ESP32.
        // Never let Android/WebView recolor that page using Force Dark.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            web.setForceDarkAllowed(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            settings.setAlgorithmicDarkeningAllowed(false);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            settings.setForceDark(WebSettings.FORCE_DARK_OFF);
        }

        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage message) {
                if (message.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR
                        && !WebViewConsolePolicy.isExpectedNoise(
                                message.message(), chooserRequested, activityResumed)) {
                    // Keep unexpected JavaScript errors, but not known touch warnings or
                    // expected fetch failures while the WebView is hidden / in the selector.
                    // Never include page source code or URL in the report.
                    CrashReporter.recordIssue("WebViewJavaScriptError",
                            "JavaScript console error at line " + message.lineNumber()
                                    + ": " + message.message(), null);
                }
                return false;
            }
            @Override public boolean onCreateWindow(WebView view, boolean isDialog,
                                                    boolean isUserGesture, Message resultMsg) {
                if (!isUserGesture) return false;
                // Внешние ссылки из HTML с target="_blank" открываем в браузере.
                WebView popup = new WebView(MainActivity.this);
                popup.setWebViewClient(new WebViewClient() {
                    private boolean handled;
                    private void launchOnce(WebView view, Uri uri) {
                        if (handled || "about".equalsIgnoreCase(uri.getScheme())) return;
                        handled = true;
                        openExternal(uri);
                        view.stopLoading();
                        view.post(view::destroy);
                    }
                    @Override public boolean shouldOverrideUrlLoading(WebView view,
                                                                       WebResourceRequest request) {
                        launchOnce(view, request.getUrl());
                        return true;
                    }
                    @Override public void onPageStarted(WebView view, String url,
                                                         android.graphics.Bitmap favicon) {
                        launchOnce(view, Uri.parse(url));
                    }
                    @Override public boolean onRenderProcessGone(WebView view,
                                                                  RenderProcessGoneDetail detail) {
                        CrashReporter.recordIssue("PopupWebViewRendererExit",
                                "External popup renderer ended; didCrash=" + detail.didCrash()
                                        + "; rendererPriorityAtExit=" + detail.rendererPriorityAtExit(), null);
                        view.destroy();
                        return true;
                    }
                });
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
                @Override
                public void onReceivedHttpAuthRequest(
                        WebView view, HttpAuthHandler handler,
                        String host, String realm) {

                    CrashReporter.log("WEBVIEW_AUTH_CHALLENGE");
                    if (view != web) {
                        handler.cancel();
                        return;
                    }
                    if (closing || chooserRequested || currentIp == null
                            || !currentIp.equals(host)) {
                        handler.cancel();
                        return;
                    }

                    HttpCredentials credentials = httpCredentials;

                    // Reuse credentials already verified through /data once.
                    if (!webAuthAttempted && credentials != null
                            && host.equals(credentials.ip)) {
                        webAuthAttempted = true;
                        handler.proceed(credentials.username, credentials.password);
                        return;
                    }

                    // If credentials are rejected, allow another attempt.
                    if (authDialogOpen.get()) {
                        handler.cancel();
                        return;
                    }

                    requestHttpCredentials(
                            host,
                            () -> {
                                HttpCredentials entered = httpCredentials;
                                webAuthAttempted = true;
                                handler.proceed(entered.username, entered.password);
                            },
                            () -> {
                                handler.cancel();
                                returnToChooserAfterAuthCancel();
                            }
                    );
                }
            @Override public void onPageStarted(WebView view, String url,
                                                 android.graphics.Bitmap favicon) {
                if (closing || view != web) return;
                CrashReporter.stage("webview-main-frame-loading");
                CrashReporter.log("WebView main page started: " + url);
                // Some WebView versions deliver an HTTP 404 callback before onPageStarted.
                // Do NOT clear pageFailed here: openInterface() resets it for a new attempt.
                if (!chooserRequested && !pageFailed) {
                    showStatus("Connecting to Smart Cooler", "Loading " + selectedInterface.path + "...");
                }
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (closing || view != web) return;
                CrashReporter.log("WebView main page finished: " + url);
                if (!closing && !chooserRequested && !pageFailed
                        && currentIp != null && isDeviceUrl(url, currentIp)) {
                    // Use an offline iro.js dialog instead of Chromium's native color dialog.
                    WebColorPickerInstaller.install(MainActivity.this, view);
                    statusOverlay.setVisibility(View.GONE);
                    webViewLoadPolicy.ready();
                    CrashReporter.stage("webview-interface-visible");
                    if (rendererRecoveryInProgress) {
                        rendererRecoveryInProgress = false;
                        CrashReporter.log("WEBVIEW_AUTO_RECOVERY_READY");
                    }
                }
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                                                   WebResourceError error) {
                if (view != web || !request.isForMainFrame() || chooserRequested) return;
                pageFailed = true;
                webViewLoadPolicy.failed();
                CrashReporter.recordIssue("WebViewMainFrameError",
                        "WebView main frame failed; errorCode=" + error.getErrorCode()
                                + "; description=" + error.getDescription(), null);
                showStatus("Interface unavailable", "Unable to open "
                        + selectedInterface.path + ". Retrying...");
            }

            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                                       WebResourceResponse response) {
                if (view != web || !request.isForMainFrame() || chooserRequested) return;
                int statusCode = response.getStatusCode();
                if (statusCode == HttpURLConnection.HTTP_UNAUTHORIZED) return;
                pageFailed = true;
                if (statusCode == HttpURLConnection.HTTP_NOT_FOUND) {
                    // An older ESP32 firmware may simply not have /v3 (or another UI).
                    // Keep this visible locally, but do not flood automatic crash reports
                    // or repeatedly download a page that the server says does not exist.
                    webViewLoadPolicy.notFound();
                    CrashReporter.log("WebView main frame HTTP 404; interface=" + selectedInterface.path);
                    showStatus("Interface unavailable",
                            "Page " + selectedInterface.path
                                    + " is not available on this ESP32 firmware. Press Back to choose another interface.");
                    return;
                }
                webViewLoadPolicy.failed();
                CrashReporter.recordIssue("WebViewMainFrameHttpError",
                        "WebView main frame HTTP status=" + statusCode, null);
                showStatus("HTTP error " + statusCode,
                        "ESP32 responded, but page " + selectedInterface.path
                                + " failed to load. Retrying...");
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view,
                                                               WebResourceRequest request) {
                if (view != web) return true;
                Uri uri = request.getUrl();
                if (currentIp != null && "http".equalsIgnoreCase(uri.getScheme())
                        && currentIp.equals(uri.getHost())) {
                    return false; // Только страницы текущего ESP32 внутри оболочки.
                }
                openExternal(uri);
                return true;
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // A dead WebView must be removed and destroyed. Never load into it again.
                if (view != web) {
                    CrashReporter.log("Ignoring a late renderer callback from an obsolete WebView");
                    if (view.getParent() instanceof ViewGroup) {
                        ((ViewGroup) view.getParent()).removeView(view);
                    }
                    view.destroy();
                    return true;
                }

                if (closing) {
                    // Ignore renderer notifications during normal Activity teardown.
                    web = null;
                    if (view.getParent() instanceof ViewGroup) {
                        ((ViewGroup) view.getParent()).removeView(view);
                    }
                    view.destroy();
                    return true;
                }
                boolean autoRecover = rendererRecoveryPolicy.allow(SystemClock.elapsedRealtime());
                CrashReporter.log("WEBVIEW_RENDERER_EXIT; didCrash=" + detail.didCrash()
                        + "; foreground=" + activityResumed
                        + "; autoRecover=" + autoRecover);
                // An auto-recoverable WebView exit is diagnostic, not a fatal marker.
                // The report is queued before trying to rebuild the view.
                CrashReporter.recordRendererExit("MainWebView", detail.didCrash(),
                        detail.rendererPriorityAtExit(), autoRecover);
                pageFailed = true;
                webViewLoadPolicy.reset();
                web = null;
                if (view.getParent() instanceof ViewGroup) {
                    ((ViewGroup) view.getParent()).removeView(view);
                }
                view.destroy();

                if (autoRecover) {
                    rendererRecoveryPending = true;
                    rendererRecoveryInProgress = true;
                    CrashReporter.stage("webview-recovery-pending");
                    if (!chooserRequested) {
                        showStatus("Restoring Smart Cooler", "Reconnecting to the device...");
                    }
                    // Avoid allocating a new renderer while MIUI is reclaiming background RAM.
                    if (activityResumed) main.post(MainActivity.this::restoreWebViewAfterRendererExit);
                } else if (!closing) {
                    CrashReporter.log("WEBVIEW_RECOVERY_LIMIT_REACHED; opening native recovery screen");
                    openNativeRecoveryScreen();
                }
                return true;
            }
        });

    }

    /**
     * Recreate the renderer only when the Activity is visible. Retain the selected
     * device, interface and session-only HTTP credentials, with no subnet scan.
     */
    private void restoreWebViewAfterRendererExit() {
        if (closing || !activityResumed || !rendererRecoveryPending || web != null) return;
        rendererRecoveryPending = false;
        CrashReporter.stage("webview-recovery-start");
        CrashReporter.log("WEBVIEW_AUTO_RECOVERY_START");
        try {
            attachNewWebView();
            configureWebView();
            webAuthAttempted = false; // Reuse credentials already verified in this app session.
            pageFailed = true;
            CrashReporter.log("WEBVIEW_AUTO_RECOVERY_CREATED");

            if (chooserRequested || selectedDeviceId == null) {
                rendererRecoveryInProgress = false;
                chooserRequested = true;
                showChooserUi(scanRequested);
                CrashReporter.stage("device-selector");
            } else {
                showStatus("Restoring Smart Cooler", "Reconnecting to the device...");
                // Reverify the saved IP and deviceId using the normal connection path.
                // If another check is busy, the next periodic check also retries.
                checkConnection();
                main.postDelayed(() -> {
                    if (!closing && !chooserRequested && web != null && pageFailed) {
                        checkConnection();
                    }
                }, 2500);
            }
        } catch (RuntimeException error) {
            CrashReporter.recordIssue("WebViewRecoveryFailure",
                    "Unable to create or configure replacement WebView", error);
            CrashReporter.recordCrash("Automatic WebView recovery failed", error);
            if (web != null) {
                WebView broken = web;
                web = null;
                if (broken.getParent() instanceof ViewGroup) {
                    ((ViewGroup) broken.getParent()).removeView(broken);
                }
                try { broken.destroy(); } catch (RuntimeException ignored) { }
            }
            openNativeRecoveryScreen();
        }
    }

    /** Last-resort safeguard for a renderer crash loop or failed WebView creation. */
    private void openNativeRecoveryScreen() {
        if (closing) return;
        rendererRecoveryPending = false;
        Intent recovery = new Intent(this, StartupActivity.class);
        recovery.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(recovery);
        finish();
    }

    /** Observe Wi-Fi route changes without initiating an automatic subnet scan. */
    private void registerWifiObserver() {
        // Отслеживаем смену Wi-Fi без разрешения на определение местоположения.
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                CrashReporter.log("WI_FI_NETWORK_AVAILABLE");
                if (activityResumed && !chooserRequested && selectedDeviceId != null) checkConnection();
            }
            @Override public void onLost(Network network) {
                // A network callback can be transient or refer to an unrelated Wi-Fi.
                // Recheck actual LinkProperties before declaring the connection lost.
                CrashReporter.log("Wi-Fi callback: network lost; verifying current route");
                if (activityResumed && !chooserRequested && selectedDeviceId != null) checkConnection();
            }
        };
        try {
            connectivity.registerNetworkCallback(request, networkCallback);
            CrashReporter.log("Wi-Fi network callback registered");
        } catch (RuntimeException e) {
            CrashReporter.recordIssue("NetworkObserverFailure", "Wi-Fi callback registration failed", e);
            networkCallback = null;
        }
    }

    /** Reuse the same selection path as a tap on a saved device card. */
    private void openPreferredDeviceAtStartup() {
        // Open the preferred device automatically, if configured.
        main.post(() -> {
            if (closing) return;

            String autoId = getPreferences(MODE_PRIVATE)
                    .getString(KEY_AUTO_OPEN_DEVICE_ID, null);

            if (autoId == null) return;

            SavedDeviceCatalog.Entry device = savedDevices.find(autoId);
            if (device == null || ManualIpAddress.normalize(device.ip) == null) return;

            selectDevice(
                    new DeviceInfo(device.ip, device.id),
                    InterfaceOption.fromPath(device.interfacePath)
            );
        });
    }

    private void openExternal(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException ignored) {
            showStatus("Unable to open link", uri.toString());
        }
    }

    /** Native fullscreen inventory styled after the agreed minimal device cards. */
    private void createScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(getColor(R.color.sc_bg_fill));
        screenRoot = root;
        attachNewWebView();

        LinearLayout chooser = new LinearLayout(this);
        chooser.setOrientation(LinearLayout.VERTICAL);
        chooser.setPadding(dp(UiDimensions.CHOOSER_SIDE_PADDING_DP),
                dp(UiDimensions.CHOOSER_TOP_PADDING_DP),
                dp(UiDimensions.CHOOSER_SIDE_PADDING_DP),
                dp(UiDimensions.CHOOSER_BOTTOM_PADDING_DP));
        chooser.setBackgroundColor(getColor(R.color.sc_bg_fill));
        createChooserHeader(chooser);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        chooserList = new LinearLayout(this);
        chooserList.setOrientation(LinearLayout.VERTICAL);
        chooserList.setPadding(0, dp(UiDimensions.LIST_TOP_PADDING_DP),
                0, dp(UiDimensions.LIST_BOTTOM_PADDING_DP));
        scroll.addView(chooserList);
        chooser.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        View separator = new View(this);
        separator.setBackgroundColor(getColor(R.color.sc_border_color));
        LinearLayout.LayoutParams separatorLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(UiDimensions.SEPARATOR_HEIGHT_DP));
        separatorLp.topMargin = dp(UiDimensions.FOOTER_DIVIDER_MARGIN_TOP_DP);
        chooser.addView(separator, separatorLp);

        createChooserFooter(chooser);
        root.addView(chooser, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chooserOverlay = chooser;

        createStatusPanel(root);
        setContentView(root);
    }

    /**
     * Add only the WebView layer, leaving the native chooser/status overlays intact.
     * The view is inserted behind both overlays (index 0) on first launch and recovery.
     */
    private void attachNewWebView() {
        if (screenRoot == null || web != null) {
            throw new IllegalStateException("WebView host not ready for recreation");
        }
        WebView replacement = new WebView(this);
        try {
            replacement.setBackgroundColor(getColor(R.color.sc_bg_fill));
            screenRoot.addView(replacement, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            web = replacement;
        } catch (RuntimeException error) {
            try { replacement.destroy(); } catch (RuntimeException ignored) { }
            throw error;
        }
    }

    /** Header: title, explicit scan action, progress ring and divider. */
    private void createChooserHeader(LinearLayout chooser) {
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Smart Cooler Devices");
        title.setTextSize(UiDimensions.TEXT_HEADER_SP);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(getColor(R.color.sc_text_primary));
        heading.addView(title, new LinearLayout.LayoutParams(0, dp(UiDimensions.HEADER_TITLE_HEIGHT_DP), 1));
        title.setGravity(Gravity.CENTER_VERTICAL);

        // Scan progress percentage.
        scanPercent = new TextView(this);
        scanPercent.setText("0%");
        scanPercent.setTextSize(UiDimensions.TEXT_BODY_SP);
        scanPercent.setTextColor(getColor(R.color.sc_text_secondary));
        scanPercent.setGravity(Gravity.CENTER);
        scanPercent.setVisibility(View.GONE);
        heading.addView(scanPercent, new LinearLayout.LayoutParams(
                dp(UiDimensions.HEADER_PROGRESS_WIDTH_DP), dp(UiDimensions.HEADER_ACTION_SIZE_DP)));

        // Same corner: refresh when idle, rotating progress ring while scanning.
        FrameLayout refreshContainer = new FrameLayout(this);
        LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(
                dp(UiDimensions.HEADER_ACTION_SIZE_DP), dp(UiDimensions.HEADER_ACTION_SIZE_DP));
        heading.addView(refreshContainer, refreshLp);
        scanButton = new TextView(this);
        scanButton.setText("SCAN");
        scanButton.setTextSize(UiDimensions.TEXT_BODY_SP);
        scanButton.setTextColor(getColor(R.color.sc_text_secondary));
        scanButton.setGravity(Gravity.CENTER);
        scanButton.setContentDescription("Device search");
        scanButton.setOnClickListener(v -> requestChooserScan());
        refreshContainer.addView(scanButton, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chooserProgress = new ProgressBar(this);
        chooserProgress.setIndeterminate(true);
        chooserProgress.setIndeterminateTintList(
                android.content.res.ColorStateList.valueOf(getColor(R.color.sc_accent)));
        chooserProgress.setVisibility(View.GONE);
        FrameLayout.LayoutParams progressLp = new FrameLayout.LayoutParams(
                dp(UiDimensions.HEADER_RING_SIZE_DP), dp(UiDimensions.HEADER_RING_SIZE_DP), Gravity.CENTER);
        refreshContainer.addView(chooserProgress, progressLp);
        chooser.addView(heading);

        // Separator below the header.
        View topSeparator = new View(this);
        topSeparator.setBackgroundColor(getColor(R.color.sc_border_color));

        LinearLayout.LayoutParams topSeparatorLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(UiDimensions.SEPARATOR_HEIGHT_DP));
        topSeparatorLp.topMargin = dp(UiDimensions.HEADER_DIVIDER_MARGIN_TOP_DP);

        chooser.addView(topSeparator, topSeparatorLp);
    }

    /** Bottom actions: manual IP input and explicit report submission. */
    private void createChooserFooter(LinearLayout chooser) {
        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(0, dp(UiDimensions.FOOTER_TOP_PADDING_DP), 0, 0);

        // Manual IP action.
        TextView manual = new TextView(this);
        manual.setText("+ ADD BY IP");
        manual.setTextSize(UiDimensions.TEXT_BODY_SP);
        manual.setTextColor(getColor(R.color.sc_accent));

        manual.setPadding(
                dp(UiDimensions.FOOTER_ACTION_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_VERTICAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_VERTICAL_DP)
        );

        manual.setOnClickListener(v -> showManualAddressDialog());
        footer.addView(manual);

        View spacer = new View(this);
        footer.addView(spacer, new LinearLayout.LayoutParams(0, dp(UiDimensions.FOOTER_SPACER_HEIGHT_DP), 1));
        scanReportButton = new TextView(this);
        scanReportButton.setText("SAVE SCAN REPORT");
        scanReportButton.setTextSize(UiDimensions.TEXT_BODY_SP);
        scanReportButton.setTextColor(getColor(R.color.sc_text_secondary));
        scanReportButton.setPadding(dp(UiDimensions.FOOTER_ACTION_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_VERTICAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_VERTICAL_DP));
        scanReportButton.setVisibility(View.GONE);
        scanReportButton.setOnClickListener(v -> confirmScanReport());
        footer.addView(scanReportButton);

        TextView diagnosticReportButton = new TextView(this);
        diagnosticReportButton.setText("SAVE LOG");
        diagnosticReportButton.setTextSize(UiDimensions.TEXT_BODY_SP);
        diagnosticReportButton.setTextColor(getColor(R.color.sc_text_secondary));
        diagnosticReportButton.setPadding(dp(UiDimensions.FOOTER_ACTION_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_VERTICAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.FOOTER_ACTION_PADDING_VERTICAL_DP));
        diagnosticReportButton.setOnClickListener(v -> LocalReportSaver.start(this,
                LocalReportSaver.REQ_DIAGNOSTIC, "smartcooler-diagnostic.txt", CrashReporter.readLog()));
        footer.addView(diagnosticReportButton);
        chooser.addView(footer);
    }

    /** Connection and error overlay, shown only outside the device chooser. */
    private void createStatusPanel(FrameLayout root) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(UiDimensions.STATUS_PANEL_HORIZONTAL_PADDING_DP),
                dp(UiDimensions.STATUS_PANEL_VERTICAL_PADDING_DP),
                dp(UiDimensions.STATUS_PANEL_HORIZONTAL_PADDING_DP),
                dp(UiDimensions.STATUS_PANEL_VERTICAL_PADDING_DP));
        panel.setBackgroundColor(getColor(R.color.sc_bg_fill));
        ProgressBar progress = new ProgressBar(this);
        progress.setIndeterminateTintList(
                android.content.res.ColorStateList.valueOf(getColor(R.color.sc_accent)));
        LinearLayout.LayoutParams statusProgressLp = new LinearLayout.LayoutParams(
                dp(UiDimensions.STATUS_PROGRESS_SIZE_DP), dp(UiDimensions.STATUS_PROGRESS_SIZE_DP));
        statusProgressLp.bottomMargin = dp(UiDimensions.STATUS_PROGRESS_MARGIN_BOTTOM_DP);
        panel.addView(progress, statusProgressLp);
        statusTitle = new TextView(this);
        statusTitle.setTextColor(getColor(R.color.sc_text_primary));
        statusTitle.setTextSize(UiDimensions.TEXT_STATUS_TITLE_SP);
        statusTitle.setGravity(Gravity.CENTER);
        statusTitle.setText("Smart Cooler");
        panel.addView(statusTitle);
        statusDetail = new TextView(this);
        statusDetail.setTextColor(getColor(R.color.sc_text_secondary));
        statusDetail.setTextSize(UiDimensions.TEXT_BODY_SP);
        statusDetail.setGravity(Gravity.CENTER);
        statusDetail.setPadding(0, dp(UiDimensions.STATUS_DETAIL_PADDING_TOP_DP), 0, 0);
        panel.addView(statusDetail);
        root.addView(panel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        statusOverlay = panel;
        statusOverlay.setVisibility(View.GONE);
    }

    /** Shared shape for a saved-device card. */
    private GradientDrawable cardBackground() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.sc_bg_gradient_mid));
        bg.setCornerRadius(dp(UiDimensions.CARD_CORNER_RADIUS_DP));
        bg.setStroke(dp(UiDimensions.CARD_BORDER_WIDTH_DP), getColor(R.color.sc_border_color));
        return bg;
    }

    private void showChooserUi(boolean scanning) {
        if (closing || !chooserRequested || savedDevices == null) return;
        statusOverlay.setVisibility(View.GONE);
        chooserOverlay.setVisibility(View.VISIBLE);
        if (web != null) web.setVisibility(View.GONE);
        scanButton.setVisibility(scanning ? View.GONE : View.VISIBLE);
        chooserProgress.setVisibility(scanning ? View.VISIBLE : View.GONE);
        scanPercent.setVisibility(scanning ? View.VISIBLE : View.GONE);
        scanReportButton.setVisibility(!scanning && lastScanReport != null
                ? View.VISIBLE : View.GONE);
        chooserList.removeAllViews();
        List<SavedDeviceCatalog.Entry> devices = savedDevices.snapshot();
        if (devices.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(scanning ? "Searching for Smart Cooler devices…"
                    : "No devices found.\nTap SCAN to find devices or add one by IP.");
            empty.setTextColor(getColor(R.color.sc_text_primary));
            empty.setTextSize(UiDimensions.TEXT_BODY_SP);
            empty.setGravity(Gravity.START);
            empty.setPadding(dp(UiDimensions.EMPTY_HORIZONTAL_PADDING_DP),
                    dp(UiDimensions.EMPTY_TOP_PADDING_DP),
                    dp(UiDimensions.EMPTY_HORIZONTAL_PADDING_DP),
                    dp(UiDimensions.EMPTY_BOTTOM_PADDING_DP));
            chooserList.addView(empty);

            // Connection requirements hint.
            if (!scanning) {
                TextView hint = new TextView(this);
                hint.setText(
                        "Make sure your phone is connected to your home Wi-Fi network\n"
                        + "or directly to Smart Cooler Wi-Fi in AP mode.\n\n"
                        + "An active VPN may interfere with device scanning."
                );

                hint.setTextColor(getColor(R.color.sc_text_secondary));
                hint.setTextSize(UiDimensions.TEXT_EMPTY_HINT_SP);
                hint.setGravity(Gravity.START);
                hint.setPadding(
                        dp(UiDimensions.EMPTY_HORIZONTAL_PADDING_DP),
                        0,
                        dp(UiDimensions.EMPTY_HORIZONTAL_PADDING_DP),
                        0
                );

                LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);

                hintLp.topMargin = dp(UiDimensions.EMPTY_HINT_MARGIN_TOP_DP);

                chooserList.addView(hint, hintLp);
            }
        }
        for (SavedDeviceCatalog.Entry device : devices) {
            createDeviceCard(device);
        }
    }

    /** An inventory card with optional primary-device label and settings action. */
    private void createDeviceCard(SavedDeviceCatalog.Entry device) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(UiDimensions.CARD_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.CARD_PADDING_VERTICAL_DP),
                dp(UiDimensions.CARD_PADDING_HORIZONTAL_DP),
                dp(UiDimensions.CARD_PADDING_VERTICAL_DP));
        card.setBackground(cardBackground());
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(UiDimensions.CARD_GAP_BOTTOM_DP);

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText(device.displayName());
        name.setTextSize(UiDimensions.TEXT_CARD_NAME_SP);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setTextColor(getColor(R.color.sc_text_primary));
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(name);

        // IP address and optional auto-start label.
        LinearLayout ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        ipRow.setGravity(Gravity.CENTER_VERTICAL);
        ipRow.setPadding(0, dp(UiDimensions.CARD_IP_MARGIN_TOP_DP), 0, 0);

        TextView ip = new TextView(this);
        ip.setText(device.ip);
        ip.setTextSize(UiDimensions.TEXT_IP_SP);
        ip.setTextColor(getColor(R.color.sc_text_secondary));
        ipRow.addView(ip);

        // Show label only for the auto-start device.
        String autoId = getPreferences(MODE_PRIVATE)
                .getString(KEY_AUTO_OPEN_DEVICE_ID, null);

        if (device.id.equals(autoId)) {
            TextView autoLabel = new TextView(this);
            autoLabel.setText("DEFAULT");
            autoLabel.setTextSize(UiDimensions.TEXT_CARD_BADGE_SP);
            autoLabel.setTypeface(null, android.graphics.Typeface.BOLD);
            autoLabel.setTextColor(getColor(R.color.sc_accent));

            LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            autoLp.leftMargin = dp(UiDimensions.CARD_BADGE_MARGIN_START_DP);

            ipRow.addView(autoLabel, autoLp);
        }

        labels.addView(ipRow);

        card.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Settings button.
        ImageView settingsButton = new ImageView(this);
        settingsButton.setImageResource(R.drawable.ic_settings);
        settingsButton.setColorFilter(getColor(R.color.sc_text_primary));
        settingsButton.setPadding(dp(UiDimensions.SETTINGS_BUTTON_ICON_PADDING_DP),
                dp(UiDimensions.SETTINGS_BUTTON_ICON_PADDING_DP),
                dp(UiDimensions.SETTINGS_BUTTON_ICON_PADDING_DP),
                dp(UiDimensions.SETTINGS_BUTTON_ICON_PADDING_DP));
        settingsButton.setContentDescription("Device settings");

        GradientDrawable settingsBg = new GradientDrawable();
        settingsButton.setBackground(settingsBg);

        card.addView(settingsButton,
                new LinearLayout.LayoutParams(
                        dp(UiDimensions.SETTINGS_BUTTON_SIZE_DP),
                        dp(UiDimensions.SETTINGS_BUTTON_SIZE_DP)));

        // Settings button opens device editor.
        settingsButton.setOnClickListener(v -> showDeviceEditor(device.id));

        // Tapping the card opens the saved web interface.
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> selectDevice(
                new DeviceInfo(device.ip, device.id),
                InterfaceOption.fromPath(device.interfacePath)
        ));

        chooserList.addView(card, cardLp);
    }

    /** Identical active/inactive colors for native radio and check controls. */
    private android.content.res.ColorStateList selectionTint() {
        return new android.content.res.ColorStateList(
                new int[][] {
                        new int[] { android.R.attr.state_checked },
                        new int[] {}
                },
                new int[] {
                        getColor(R.color.sc_accent),
                        getColor(R.color.sc_text_secondary)
                });
    }

    /** All native dialogs share the same dark UI theme. */
    private AlertDialog.Builder newDialog() {
        return new AlertDialog.Builder(this, R.style.SmartCoolerDialogTheme);
    }

    /** Edit a saved device: nickname, interface path, and unique startup preference. */
    private void showDeviceEditor(String id) {
        SavedDeviceCatalog.Entry device = savedDevices.find(id);
        if (device == null || closing) return;

        // Dedicated theme for the device editor.
        AlertDialog.Builder editorBuilder =
                newDialog();

        android.content.Context editorContext = editorBuilder.getContext();

        LinearLayout form = new LinearLayout(editorContext);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(UiDimensions.DIALOG_CONTENT_HORIZONTAL_DP),
                dp(UiDimensions.DIALOG_CONTENT_TOP_DP),
                dp(UiDimensions.DIALOG_CONTENT_HORIZONTAL_DP), 0);
        TextView nameLabel = new TextView(editorContext);
        nameLabel.setText("Device name");
        nameLabel.setTextSize(UiDimensions.TEXT_BODY_SP);
        nameLabel.setTextColor(getColor(R.color.sc_text_secondary));
        form.addView(nameLabel);
        EditText name = new EditText(editorContext);
        name.setSingleLine(true);
        name.setMaxLines(1);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setHint(device.displayName());
        name.setText(device.name);
        name.setTextColor(getColor(R.color.sc_text_primary));
        name.setHintTextColor(getColor(R.color.sc_text_secondary));
        form.addView(name);
        TextView versionLabel = new TextView(editorContext);
        versionLabel.setText("Default UI");
        versionLabel.setTextSize(UiDimensions.TEXT_BODY_SP);
        versionLabel.setTextColor(getColor(R.color.sc_text_secondary));
        versionLabel.setPadding(0, dp(UiDimensions.DIALOG_VERSION_LABEL_TOP_DP),
                0, dp(UiDimensions.DIALOG_VERSION_LABEL_BOTTOM_DP));
        form.addView(versionLabel);
        RadioGroup versions = new RadioGroup(editorContext);
        versions.setOrientation(RadioGroup.HORIZONTAL);
        InterfaceOption[] options = InterfaceOption.values();
        for (InterfaceOption option : options) {
            RadioButton radio = new RadioButton(editorContext);
            radio.setText(option == InterfaceOption.ROOT ? "Main" :
                    option == InterfaceOption.V2 ? "V2" : "Web App");
            radio.setTextSize(UiDimensions.TEXT_BODY_SP);
            radio.setTextColor(getColor(R.color.sc_text_primary));

            radio.setButtonTintList(selectionTint());

            int viewId = View.generateViewId();
            radio.setId(viewId);
            radio.setTag(option.path);
            radio.setPadding(0, 0, dp(UiDimensions.DIALOG_RADIO_OPTION_END_DP), 0);
            versions.addView(radio);
            if (device.interfacePath.equals(option.path)) versions.check(viewId);
        }
        form.addView(versions);

        // Automatic device opening on app startup.
        CheckBox autoOpen = new CheckBox(editorContext);
        autoOpen.setText("Open automatically on startup");
        autoOpen.setTextSize(UiDimensions.TEXT_BODY_SP);
        autoOpen.setTextColor(getColor(R.color.sc_text_primary));

        autoOpen.setButtonTintList(selectionTint());

        String autoOpenId = getPreferences(MODE_PRIVATE)
                .getString(KEY_AUTO_OPEN_DEVICE_ID, null);

        autoOpen.setChecked(id.equals(autoOpenId));
        autoOpen.setGravity(Gravity.CENTER_VERTICAL);
        autoOpen.setMinHeight(dp(UiDimensions.DIALOG_CHECKBOX_MIN_HEIGHT_DP));

        LinearLayout.LayoutParams autoOpenLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);

        autoOpenLp.topMargin = dp(UiDimensions.DIALOG_CHECKBOX_MARGIN_TOP_DP);
        form.addView(autoOpen, autoOpenLp);

        // Clear cached WebView resources without removing saved data.
        TextView clearCacheAction = new TextView(editorContext);
        clearCacheAction.setText("CLEAR WEB CACHE");
        clearCacheAction.setTextSize(UiDimensions.TEXT_BODY_SP);
        clearCacheAction.setTextColor(getColor(R.color.sc_accent));
        clearCacheAction.setGravity(Gravity.CENTER_VERTICAL);
        clearCacheAction.setMinHeight(
                dp(UiDimensions.DIALOG_CLEAR_CACHE_MIN_HEIGHT_DP));

        LinearLayout.LayoutParams clearCacheLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);

        clearCacheLp.topMargin =
                dp(UiDimensions.DIALOG_CLEAR_CACHE_MARGIN_TOP_DP);

        clearCacheAction.setOnClickListener(v ->
                newDialog()
                        .setTitle("Clear web cache?")
                        .setMessage(
                                "Cached web resources for all Smart Cooler devices "
                                + "will be cleared. Saved devices and preferences "
                                + "will remain unchanged.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Clear", (dialog, which) -> {
                            if (web != null) {
                                web.clearCache(true);
                                Toast.makeText(this,
                                        "Web cache cleared",
                                        Toast.LENGTH_SHORT).show();
                            }
                        })
                        .show()
        );

        form.addView(clearCacheAction, clearCacheLp);

        AlertDialog dialog = editorBuilder
                .setView(form)
                .setNegativeButton("Close", null)
                .setPositiveButton("Save", (d, which) ->
                        saveDeviceEdits(id, name, versions, autoOpen))
                .setNeutralButton("Remove", (d, which) -> {
                    newDialog()
                            .setTitle("Remove device?")
                            .setMessage("This device will be removed from your list. You can find it again during the next scan.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Remove", (confirmDialog, confirmWhich) -> {
                                savedDevices.remove(id);

                                // Disable auto-start if this device was selected.
                                String autoId = getPreferences(MODE_PRIVATE)
                                        .getString(KEY_AUTO_OPEN_DEVICE_ID, null);

                                if (id.equals(autoId)) {
                                    getPreferences(MODE_PRIVATE).edit()
                                            .remove(KEY_AUTO_OPEN_DEVICE_ID)
                                            .apply();
                                }

                                if (id.equals(selectedDeviceId)) {
                                    selectedDeviceId = null;
                                    getPreferences(MODE_PRIVATE).edit()
                                            .remove(KEY_DEVICE_ID)
                                            .remove(KEY_LAST_IP)
                                            .apply();
                                }

                                SavedDeviceStore.save(
                                        getPreferences(MODE_PRIVATE), savedDevices);

                                showChooserUi(scanRequested);
                            })
                            .show();
                })
                .create();

        dialog.show();

        // Dialog action colors.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                .setTextColor(getColor(R.color.sc_text_secondary));

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setTextColor(getColor(R.color.sc_accent));

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setTextColor(getColor(R.color.sc_text_secondary));
    }

    private void saveDeviceEdits(String id, EditText name,
                                RadioGroup versions, CheckBox autoOpen) {

        String newName = name.getText().toString();
        if (newName.length() > 80) newName = newName.substring(0, 80);

        savedDevices.rename(id, newName);

        RadioButton selected = versions.findViewById(
                versions.getCheckedRadioButtonId());

        if (selected != null) {
            savedDevices.setInterface(id, (String) selected.getTag());
        }

        // Only one device can be selected for automatic opening.
        String currentAutoId = getPreferences(MODE_PRIVATE)
                .getString(KEY_AUTO_OPEN_DEVICE_ID, null);

        if (autoOpen.isChecked()) {
            getPreferences(MODE_PRIVATE).edit()
                    .putString(KEY_AUTO_OPEN_DEVICE_ID, id)
                    .apply();
        } else if (id.equals(currentAutoId)) {
            getPreferences(MODE_PRIVATE).edit()
                    .remove(KEY_AUTO_OPEN_DEVICE_ID)
                    .apply();
        }

        SavedDeviceStore.save(getPreferences(MODE_PRIVATE), savedDevices);
        showChooserUi(scanRequested);
    }

    /** Manual device entry (only performed after pressing Add by IP). */
    /** Let a user connect to an ESP32 outside the /24 automatic scan range. */
    private void showManualAddressDialog() {
        if (closing || !chooserRequested || manualLookupInProgress.get()) return;

        EditText field = new EditText(
                new android.view.ContextThemeWrapper(this, R.style.SmartCoolerDialogTheme));
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setHint("192.168.1.50");
        field.setTextColor(getColor(R.color.sc_text_primary));
        field.setHintTextColor(getColor(R.color.sc_text_secondary));
        field.setSelectAllOnFocus(true);

        String saved = getPreferences(MODE_PRIVATE).getString(KEY_LAST_IP, "");
        if (ManualIpAddress.normalize(saved) != null) field.setText(saved);

        // Horizontal margins for the entire input field, including underline.
        LinearLayout inputContainer = new LinearLayout(this);
        inputContainer.setOrientation(LinearLayout.VERTICAL);
        inputContainer.setPadding(dp(UiDimensions.MANUAL_IP_FIELD_SIDE_PADDING_DP),
                0, dp(UiDimensions.MANUAL_IP_FIELD_SIDE_PADDING_DP), 0);

        inputContainer.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = newDialog()
                .setTitle("Add by IP")
                .setMessage("Enter the IPv4 address of your Smart Cooler (without http:// or port).")
                .setView(inputContainer)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Connect", null)
                .create();

        dialog.setOnShowListener(ignored ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    String ip = ManualIpAddress.normalize(field.getText().toString());
                    if (ip == null) {
                        field.setError("Enter a valid IPv4 address");
                        return;
                    }
                    dialog.dismiss();
                    startManualLookup(ip);
                }));
        dialog.show();
    }

    /** Verify /data on the Wi-Fi network before offering the interface picker. */
    private void startManualLookup(String ip) {
        if (closing || !chooserRequested || !manualLookupInProgress.compareAndSet(false, true)) {
            return;
        }
        int generation = scanGeneration.incrementAndGet(); // Cancel old subnet scan.
        scanButton.setEnabled(false);
        scanButton.setVisibility(View.GONE);
        chooserProgress.setVisibility(View.VISIBLE);
        scanPercent.setVisibility(View.GONE);
        CrashReporter.log("Manual device lookup: " + ip);

        try {
            manualWorker.execute(() -> {
                WifiLink wifi = null;
                DeviceInfo device = null;
                try {
                    wifi = getWifiLink();
                    if (wifi != null) device = probeDevice(wifi.network, ip, 2500);
                } catch (RuntimeException e) {
                    CrashReporter.error("Manual device lookup failed", e);
                }

                final WifiLink verifiedWifi = wifi;
                final DeviceInfo verifiedDevice = device;
                final boolean authenticationRequired = wifi != null && device == null
                        && requiresHttpBasicAuth(wifi.network, ip);

                main.post(() -> {
                    if (closing || generation != scanGeneration.get() || !chooserRequested) return;
                    manualLookupInProgress.set(false);
                    scanButton.setEnabled(true);
                    showChooserUi(false);
                    if (verifiedWifi == null) {
                        newDialog()
                                .setTitle("Wi-Fi unavailable")
                                .setMessage("Connect to your home Wi-Fi or Smart Cooler AP and try again.")
                                .setPositiveButton("OK", null)
                                .show();
                        return;
                    }
                    if (verifiedDevice == null) {
                        if (authenticationRequired) {
                            requestHttpCredentials(
                                    ip,
                                    () -> startManualLookup(ip),
                                    null
                            );
                            return;
                        }

                        newDialog()
                                .setTitle("Device not found")
                                .setMessage("Unable to verify http://" + ip + "/data. "
                                        + "Check the IP address, device and Wi-Fi connection.")
                                .setPositiveButton("OK", null)
                                .show();
                        return;
                    }

                    // Merge by deviceId, preserving nickname and interface preferences.
                    savedDevices.upsert(verifiedDevice.id, verifiedDevice.ip, true);
                    SavedDeviceStore.save(getPreferences(MODE_PRIVATE), savedDevices);
                    showChooserUi(false);
                    showDeviceEditor(verifiedDevice.id);
                });
            });
        } catch (RejectedExecutionException e) {
            manualLookupInProgress.set(false);
            CrashReporter.error("Manual device lookup rejected", e);
            showChooserUi(false);
            Toast.makeText(this, "Unable to start connection", Toast.LENGTH_SHORT).show();
        }
    }

    private InterfaceOption savedInterface(String deviceId) {
        String path = getPreferences(MODE_PRIVATE)
                .getString(KEY_INTERFACE_PREFIX + deviceId, InterfaceOption.V3.path);
        return InterfaceOption.fromPath(path);
    }

    private void selectDevice(DeviceInfo device, InterfaceOption version) {
        CrashReporter.stage("device-selected");
        CrashReporter.log("User opened device ID=" + device.id + ", IP=" + device.ip
                + ", interface=" + version.path);
        selectedDeviceId = device.id;
        selectedInterface = version;
        // A deliberate card tap must always be allowed to reopen its interface.
        webViewLoadPolicy.reset();
        chooserRequested = false;
        scanRequested = false;
        scanGeneration.incrementAndGet();
        manualLookupInProgress.set(false);
        currentIp = null;
        currentNetwork = null;
        getPreferences(MODE_PRIVATE).edit()
                .putString(KEY_DEVICE_ID, device.id)
                .putString(KEY_INTERFACE_PREFIX + device.id, version.path)
                .putString(KEY_LAST_IP, device.ip)
                .apply();
        chooserOverlay.setVisibility(View.GONE);
        if (web != null) web.setVisibility(View.VISIBLE);
        showStatus("Connecting to Smart Cooler", device.ip);
        // Only verify the selected IP, without scanning the subnet.
        checkConnection();
    }

    /** The ONLY entry point for a full subnet scan: tapping the top-right icon. */
    private void requestChooserScan() {
        if (closing || scanRequested || manualLookupInProgress.get()) return;
        CrashReporter.stage("subnet-scan-started");
        chooserRequested = true;
        scanRequested = true;
        scanGeneration.incrementAndGet();
        lastScanReport = null;
        scanPercent.setText("0%");
        showChooserUi(true); // Keep saved cards visible during discovery.
        checkConnection();
    }

    private void confirmScanReport() {
        String report = lastScanReport;
        if (report == null) report = ScanReportStore.readLatest(this);
        if (report == null) {
            Toast.makeText(this, "No scan report available", Toast.LENGTH_SHORT).show();
            return;
        }
        LocalReportSaver.start(this, LocalReportSaver.REQ_SCAN,
                "smartcooler-scan.txt", report);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        LocalReportSaver.finish(this, requestCode, resultCode, data);
    }

    /** Offer local saving after a failed scan. */
    private void displayFailedScan(String diagnostic, int generation) {
        main.post(() -> {
            if (closing || generation != scanGeneration.get() || !chooserRequested) return;
            String report = "Smart Cooler Wi-Fi discovery diagnostics\n"
                    + "Report format: 4\n"
                    + "Stage: SCAN_INITIALIZATION\n"
                    + "Result: Scan could not start or complete\n"
                    + "Failure: " + diagnostic + "\n\n"
                    + "Android network context\n" + describeScanEnvironment(null);
            lastScanReport = report;
            ScanReportStore.saveLatest(this, report);
            scanRequested = false;
            showChooserUi(false);
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void showStatus(String title, String detail) {
        Runnable update = () -> {
            if (closing) return;
            if (!title.equals(lastStatusTitle)) {
                lastStatusTitle = title;
                CrashReporter.log("UI_STATUS " + title);
            }
            statusOverlay.setVisibility(View.VISIBLE);
            statusTitle.setText(title);
            statusDetail.setText(detail);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) update.run();
        else main.post(update);
    }

    /** Queue a single discovery or selected-device verification at a time. */
    private void checkConnection() {
        if ((!activityResumed && !scanRequested) || closing
                || authDialogOpen.get() || manualLookupInProgress.get()
                || (chooserRequested && !scanRequested)
                || !checking.compareAndSet(false, true)) return;
        final int generation = scanGeneration.get();
        try {
            worker.execute(() -> {
                try {
                    discoverOrVerify(generation);
                } catch (Exception e) {
                    CrashReporter.recordIssue("DiscoveryInternalFailure", "Unexpected discovery exception", e);
                    if (chooserRequested) {
                        displayFailedScan("Scan failed at discovery:\n"
                                + Log.getStackTraceString(e), generation);
                    }
                    if (!chooserRequested) {
                        showStatus("Device search error", "Retrying connection...");
                    }
                } finally {
                    checking.set(false);
                    if (!closing && generation != scanGeneration.get()) {
                        main.post(this::checkConnection);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            checking.set(false);
            if (!closing) CrashReporter.recordIssue("ExecutorRejectedWork",
                    "Connection-check worker rejected a task", e);
        }
    }

    // Network discovery and verification.
    /** Select Wi-Fi by Android LinkProperties, including the actual IPv4 prefix. */
    private WifiLink getWifiLink() {
        WifiLink best = null;
        int bestScore = -1;
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            LinkProperties props = connectivity.getLinkProperties(network);
            if (props == null) continue;
            String gateway = null;
            boolean defaultRoute = false;
            for (RouteInfo route : props.getRoutes()) {
                if (route.getGateway() instanceof Inet4Address) {
                    if (gateway == null) gateway = route.getGateway().getHostAddress();
                    if (route.isDefaultRoute()) {
                        defaultRoute = true;
                        gateway = route.getGateway().getHostAddress();
                    }
                }
            }
            for (LinkAddress address : props.getLinkAddresses()) {
                InetAddress ip = address.getAddress();
                if (ip instanceof Inet4Address && !ip.isLoopbackAddress()
                        && !ip.isLinkLocalAddress()) {
                    int score = (defaultRoute ? 2 : 0)
                            + (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? 1 : 0);
                    if (score > bestScore) {
                        best = new WifiLink(network, ip.getHostAddress(),
                                address.getPrefixLength(), gateway);
                        bestScore = score;
                    }
                }
            }
        }
        return best;
    }

    /**
     * Network context is captured without extra probes or location permissions.
     * Android may route the process through another network, so record both the
     * selected Wi-Fi Network used by openConnection() and the process/default ones.
     */
    private String describeScanEnvironment(WifiLink selected) {
        StringBuilder result = new StringBuilder();
        result.append("App version: ").append(BuildConfig.VERSION_NAME)
                .append(" (code ").append(BuildConfig.VERSION_CODE).append(")\n")
                .append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                .append("Device: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append('\n');
        try {
            result.append("Selected probe network: ")
                    .append(selected == null ? "none" : selected.network).append('\n')
                    .append("Android active/default network: ")
                    .append(connectivity.getActiveNetwork()).append('\n')
                    .append("Process-bound network: ")
                    .append(connectivity.getBoundNetworkForProcess()).append('\n');
            if (selected != null) {
                NetworkCapabilities caps = connectivity.getNetworkCapabilities(selected.network);
                result.append("Selected network capabilities: ");
                if (caps == null) {
                    result.append("unavailable\n");
                } else {
                    result.append("Wi-Fi=")
                            .append(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                            .append(" internet=")
                            .append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                            .append(" validated=")
                            .append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                            .append(" VPN=")
                            .append(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                            .append('\n');
                }
            }
        } catch (RuntimeException error) {
            result.append("Unable to inspect network binding: ")
                    .append(error.getClass().getSimpleName()).append('\n');
        }
        result.append("Note: Wi-Fi without Internet (such as ESP32 AP) may be unvalidated "
                + "without preventing local HTTP connections.\n");
        result.append(describeAvailableNetworks());
        return result.toString();
    }

    /** Describes routes and network transports without requesting SSID or Wi-Fi passwords. */
    private String describeAvailableNetworks() {
        StringBuilder result = new StringBuilder("Android network selection diagnostics:\n");
        try {
            Network[] networks = connectivity.getAllNetworks();
            result.append("Network count: ").append(networks.length).append('\n');
            for (Network net : networks) {
                NetworkCapabilities caps = connectivity.getNetworkCapabilities(net);
                LinkProperties props = connectivity.getLinkProperties(net);
                result.append("Network ").append(net)
                        .append(" Wi-Fi=").append(caps != null
                                && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                        .append(" VPN=").append(caps != null
                                && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                        .append(" validated=").append(caps != null
                                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                        .append('\n');
                if (props != null) {
                    for (LinkAddress addr : props.getLinkAddresses()) {
                        if (addr.getAddress() instanceof Inet4Address) {
                            result.append(" IPv4: ").append(addr).append('\n');
                        }
                    }
                    for (RouteInfo route : props.getRoutes()) {
                        if (route.isDefaultRoute()) {
                            result.append(" Default route: ").append(route).append('\n');
                        }
                    }
                }
            }
        } catch (RuntimeException error) {
            result.append("Error reading networks: ").append(error.getClass().getSimpleName());
        }
        return result.toString();
    }

    private void discoverOrVerify(int generation) {
        if (closing || generation != scanGeneration.get()) return;
        // No foreground device selected and no explicit scan request => no network IO.
        if (chooserRequested && !scanRequested) return;
        WifiLink wifi = getWifiLink();
        if (wifi == null) {
            wifiMissingCount++;
            if (chooserRequested && scanRequested) {
                displayFailedScan("Wi-Fi selection failed: No IPv4 Wi-Fi network is available.",
                        generation);
            } else if (wifiMissingCount >= 2) {
                showStatus("Wi-Fi unavailable", "Check your Wi-Fi connection.");
            }
            return;
        }
        wifiMissingCount = 0;
        if (chooserRequested) {
            if (scanRequested) {
                CrashReporter.log("Manual Wi-Fi scan: " + wifi.ip + "/" + wifi.prefix);
                scanSubnet(wifi, generation);
            }
            return;
        }

        String preferredId = selectedDeviceId;
        if (preferredId == null) return;
        SavedDeviceCatalog.Entry saved = savedDevices.find(preferredId);
        if (saved == null) {
            showStatus("Device removed", "Press Back to return to the device list.");
            return;
        }
        // Verify ID as well as IP: stale DHCP addresses must never open a different ESP32.
        DeviceInfo match = probeDevice(wifi.network, saved.ip);
        if (closing || generation != scanGeneration.get() || chooserRequested
                || !activityResumed) return;

        if (match != null && preferredId.equals(match.id)) {
            savedDevices.upsert(match.id, match.ip, true);

            if (currentIp == null || !wifi.network.equals(currentNetwork) || pageFailed
                    || webViewLoadPolicy.loadingTimedOut(SystemClock.elapsedRealtime())) {
                openInterface(wifi.network, match);
            }

        } else if (match == null && requiresHttpBasicAuth(wifi.network, saved.ip)) {
            // The device responded, but /data requires authentication.
            currentIp = null;
            currentNetwork = null;
            pageFailed = true;

            showStatus("Authentication required", "Enter credentials for " + saved.ip);

            main.post(() -> {
                if (closing || chooserRequested
                        || !preferredId.equals(selectedDeviceId)) return;

                requestHttpCredentials(
                        saved.ip,
                        this::checkConnection,
                        this::returnToChooserAfterAuthCancel
                );
            });

        } else {
            currentIp = null;
            currentNetwork = null;
            pageFailed = true;

            showStatus("Smart Cooler unavailable",
                    "The device is not responding at its saved IP. Press Back and scan again.");
        }
    }

    /** HTTP 200 and a nonempty deviceId identify a Smart Cooler. */
    private DeviceInfo probeDevice(Network network, String ip) {
        return probeDevice(network, ip, 1500);
    }

    private DeviceInfo probeDevice(Network network, String ip, int timeoutMs) {
        return probeDevice(network, ip, timeoutMs, null);
    }

    private DeviceInfo probeDevice(Network network, String ip, int timeoutMs, ScanTrace trace) {
        return probeDevice(network, ip, timeoutMs, trace, "DIRECT");
    }

    /** All HTTP checks are identical; origin identifies the discovery stage in reports. */
    private DeviceInfo probeDevice(Network network, String ip, int timeoutMs,
                                   ScanTrace trace, String origin) {
        HttpProbePolicy policy = HttpProbePolicy.forRequest(origin, timeoutMs, trace != null);
        for (int attempt = 0; attempt < policy.maxAttempts(); attempt++) {
            long started = SystemClock.elapsedRealtime();
            HttpURLConnection conn = null;
            // getResponseCode() may open the socket itself; retain the current stage
            // so a failure is not mistaken for a server's HTTP response.
            String stage = "OPEN_CONNECTION";
            try {
                conn = (HttpURLConnection) network.openConnection(new URL("http://" + ip + "/data"));
                stage = "CONFIGURE_REQUEST";
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(policy.connectTimeoutMs(attempt));
                conn.setReadTimeout(policy.readTimeoutMs(attempt));
                conn.setInstanceFollowRedirects(false);
                attachHttpAuth(conn, ip);

                stage = "HTTP_STATUS";
                int status = conn.getResponseCode();
                if (status != 200) {
                    if (trace != null) trace.note(ip, "HTTP_" + status,
                            SystemClock.elapsedRealtime() - started, stage, attempt + 1, true, null, origin);
                    return null;
                }

                stage = "READ_BODY";
                StringBuilder body = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        conn.getInputStream(), StandardCharsets.UTF_8))) {
                    char[] buffer = new char[4096];
                    int count;
                    while ((count = reader.read(buffer)) != -1) {
                        body.append(buffer, 0, count);
                        if (body.length() > 262144) {
                            if (trace != null) trace.note(ip, "RESPONSE_TOO_LARGE",
                                    SystemClock.elapsedRealtime() - started, stage, attempt + 1, true, null, origin);
                            return null;
                        }
                    }
                }

                stage = "PARSE_JSON";
                JSONObject json;
                try { json = new JSONObject(body.toString()); }
                catch (Exception jsonError) {
                    // Do not include a JSON parser exception message: it can reveal
                    // fragments of the ESP32 response body.
                    if (trace != null) trace.note(ip, "INVALID_JSON",
                            SystemClock.elapsedRealtime() - started, stage, attempt + 1, true, null, origin);
                    return null;
                }

                stage = "CHECK_DEVICE_ID";
                String deviceId = json.optString("deviceId", "").trim();
                if (deviceId.isEmpty()) {
                    if (trace != null) trace.note(ip, "MISSING_DEVICE_ID",
                            SystemClock.elapsedRealtime() - started, stage, attempt + 1, true, null, origin);
                    return null;
                }
                if (trace != null) trace.note(ip, "FOUND",
                        SystemClock.elapsedRealtime() - started, stage, attempt + 1, true, null, origin);
                return new DeviceInfo(ip, deviceId);
            } catch (IOException error) {
                String outcome = ProbeError.classify(error);
                boolean retry = "TIMEOUT".equals(outcome) && policy.retryOnTimeout(attempt);
                if (trace != null) trace.note(ip, outcome,
                        SystemClock.elapsedRealtime() - started, stage, attempt + 1, !retry, error, origin);
                if (!retry) return null;
                // Only FAST /data verification retains the former timeout retry.
                // Fallback IPs have already been checked by TCP/ICMP. Their lone
                // HTTP attempt must not make an unanswered subnet take minutes.
            } catch (Exception error) {
                if (trace != null) trace.note(ip, "ERROR_" + error.getClass().getSimpleName(),
                        SystemClock.elapsedRealtime() - started, stage, attempt + 1, true, error, origin);
                return null;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    /**
     * Full cold scan of the selected Wi-Fi subnet. Existing saved devices do not
     * remove targets. Two stages: quick TCP/ICMP with immediate /data validation,
     * then authoritative /data verification of ALL remaining IPs.
     */
    private void scanSubnet(WifiLink wifi, int generation) {
        final int MAX_HOSTS = 1024;
        Set<String> hosts = new LinkedHashSet<>();
        // Preserve the usual AP-mode/gateway targets but never omit saved addresses.
        if (wifi.ip.startsWith("192.168.4.")) hosts.add("192.168.4.1");
        List<String> subnetHosts = SubnetHosts.fromAddressAndPrefix(wifi.ip, wifi.prefix,
                wifi.gateway, MAX_HOSTS);
        // Prioritize the gateway only when it belongs to the selected Wi-Fi subnet.
        if (wifi.gateway != null && subnetHosts.contains(wifi.gateway)) {
            hosts.add(wifi.gateway);
        }
        hosts.addAll(subnetHosts);
        hosts.remove(wifi.ip);
        if (hosts.size() > MAX_HOSTS) {
            // SubnetHosts is capped already; the leading AP/gateway candidate may
            // add one more address on unusually large Wi-Fi ranges.
            Set<String> capped = new LinkedHashSet<>();
            for (String host : hosts) {
                if (capped.size() >= MAX_HOSTS) break;
                capped.add(host);
            }
            hosts = capped;
        }

        final Set<String> probeHosts = hosts;
        ScanTrace trace = new ScanTrace(wifi.ip, wifi.prefix, wifi.gateway,
                probeHosts.size(), MAX_HOSTS);
        trace.setNetworkContext(describeScanEnvironment(wifi));
        NetworkInterface wifiInterface = FastHostProbe.wifiInterface(wifi.ip, trace);
        DeviceCatalog catalog = new DeviceCatalog();
        String outcome = "Scan completed";
        long started = SystemClock.elapsedRealtime();
        final long[] fastFinished = {-1};
        final int[] fastProgress = {0};
        final int[] fallbackProgress = {0};
        final AtomicInteger candidatesObserved = new AtomicInteger();
        int fastCompleted = 0;
        int fastCandidates = 0;
        int fallbackCompleted = 0;

        try {
            DiscoveryScheduler.Result result = DiscoveryScheduler.run(
                    probeHosts, probes,
                    () -> closing || generation != scanGeneration.get()
                            || !chooserRequested || !scanRequested,
                    host -> {
                        String signal = FastHostProbe.candidateSignal(
                                wifi.network, wifiInterface, host, trace);
                        if (signal == null) return DiscoveryScheduler.FastResult.notCandidate();
                        trace.noteFastCandidate(host, signal);
                        candidatesObserved.incrementAndGet();
                        // Display actual Smart Cooler devices as soon as verified;
                        // no need to wait for the rest of the LAN to finish.
                        DeviceInfo device = probeDevice(wifi.network, host, 1500, trace, "FAST");
                        return DiscoveryScheduler.FastResult.candidate(device);
                    },
                    host -> probeDevice(wifi.network, host, 1500, trace, "FALLBACK"),
                    new DiscoveryScheduler.Listener<DeviceInfo>() {
                        @Override public void found(String host, DeviceInfo device, String phase) {
                            if (closing || generation != scanGeneration.get()) return;
                            if (!catalog.put(device.ip, device.id)) return;
                            CrashReporter.log("Found ESP32 via " + phase + " ID=" + device.id
                                    + " IP=" + device.ip);
                            savedDevices.upsert(device.id, device.ip, true);
                            SavedDeviceStore.save(getPreferences(MODE_PRIVATE), savedDevices);
                            main.post(() -> {
                                if (generation == scanGeneration.get() && chooserRequested) {
                                    showChooserUi(true);
                                }
                            });
                        }

                        @Override public void progress(String phase, int completed, int total) {
                            // Fast discovery owns 0..50%, fallback verification 50..100%.
                            if ("FAST".equals(phase)) {
                                fastProgress[0] = completed;
                                if (completed == total) {
                                    fastFinished[0] = SystemClock.elapsedRealtime();
                                }
                            } else {
                                fallbackProgress[0] = completed;
                            }
                            final int percent = "FAST".equals(phase)
                                    ? (total == 0 ? 50 : completed * 50 / total)
                                    : (total == 0 ? 100 : 50 + completed * 50 / total);
                            main.post(() -> {
                                if (generation == scanGeneration.get()
                                        && chooserRequested && scanRequested) {
                                    scanPercent.setText(percent + "%");
                                }
                            });
                        }

                        @Override public void failure(String host, String phase, Exception error) {
                            if ("FAST".equals(phase)) {
                                trace.noteFast(host, "FAST_WORKER", "ERROR", 0, error);
                            } else {
                                trace.note(host, "WORKER_ERROR", 0, "FALLBACK_WORKER",
                                        1, true, error, "FALLBACK");
                            }
                            CrashReporter.error("Discovery " + phase + " worker failed at " + host,
                                    error);
                        }
                    });
            fastCompleted = result.fastCompleted;
            fastCandidates = result.fastCandidates;
            fallbackCompleted = result.fallbackCompleted;
            if (result.cancelled) outcome = "Scan cancelled by user or network change";
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            outcome = "InterruptedException while collecting scan results";
        } catch (Exception error) {
            outcome = "Scan error: " + error.getClass().getSimpleName();
            CrashReporter.recordIssue("SubnetScanInternalFailure", "Scan scheduler failed", error);
        }

        // Keep accurate partial phase counts even if a worker/scheduler fails.
        fastCompleted = Math.max(fastCompleted, fastProgress[0]);
        fastCandidates = Math.max(fastCandidates, candidatesObserved.get());
        fallbackCompleted = Math.max(fallbackCompleted, fallbackProgress[0]);
        long ended = SystemClock.elapsedRealtime();
        long fastTime = fastFinished[0] < 0 ? ended - started : fastFinished[0] - started;
        long fallbackTime = fastFinished[0] < 0 ? -1 : ended - fastFinished[0];
        trace.setDiscoveryPhases(fastTime, fallbackTime,
                fastCompleted, fastCandidates, fallbackCompleted);
        try {
            WifiLink after = getWifiLink();
            if (after == null) {
                outcome += "; Wi-Fi IPv4 unavailable after scan";
            } else if (!after.network.equals(wifi.network) || !after.ip.equals(wifi.ip)) {
                outcome += "; Wi-Fi changed during scan to " + after.ip + "/" + after.prefix;
            }
        } catch (RuntimeException error) {
            outcome += "; could not read Wi-Fi status after scan: "
                    + error.getClass().getSimpleName();
        }
        if (generation == scanGeneration.get()) {
            String diagnostic = trace.render(outcome);
            lastScanReport = diagnostic;
            ScanReportStore.saveLatest(this, diagnostic);
            CrashReporter.stage("subnet-scan-complete");
            CrashReporter.log("Scan finished: " + catalog.snapshot().size()
                    + " device(s), " + probeHosts.size() + " targets, "
                    + wifi.ip + "/" + wifi.prefix);
            main.post(() -> {
                if (generation == scanGeneration.get() && chooserRequested) {
                    scanRequested = false;
                    scanPercent.setText("100%");
                    showChooserUi(false);
                }
            });
        }
    }

    private void openInterface(Network network, DeviceInfo device) {
        if (closing || chooserRequested || !activityResumed
                || !device.id.equals(selectedDeviceId)) return;
        String ip = device.ip;
        InterfaceOption version = selectedInterface;
        // A network probe may complete after the user has switched interfaces,
        // minimized the app or selected a different device. Re-check on the UI thread.
        main.post(() -> {
            if (closing || chooserRequested || !activityResumed || web == null
                    || !device.id.equals(selectedDeviceId)
                    || selectedInterface != version) return;

            boolean networkChanged = currentNetwork == null || !network.equals(currentNetwork)
                    || currentIp == null || !ip.equals(currentIp);
            if (networkChanged) webViewLoadPolicy.reset();
            String url = version.url(ip);
            if (!webViewLoadPolicy.begin(url, SystemClock.elapsedRealtime())) return;

            CrashReporter.stage("connecting-device");
            CrashReporter.log("Connecting to Smart Cooler: ID=" + device.id + " IP=" + ip
                    + " page=" + version.path);
            currentIp = ip;
            currentNetwork = network;
            getPreferences(MODE_PRIVATE).edit().putString(KEY_LAST_IP, ip).apply();
            showStatus("Smart Cooler found", "Connecting to " + ip + version.path + "...");

            // ESP32 AP without internet still needs the process bound to its Wi-Fi.
            boolean bound;
            try {
                bound = connectivity.bindProcessToNetwork(network);
            } catch (RuntimeException e) {
                webViewLoadPolicy.failed();
                pageFailed = true;
                CrashReporter.recordIssue("WifiBindingFailure", "Failed to bind selected Wi-Fi", e);
                showStatus("Wi-Fi connection error", "Retrying connection...");
                return;
            }
            if (!bound) {
                webViewLoadPolicy.failed();
                pageFailed = true;
                CrashReporter.recordIssue("WifiBindingFailure", "bindProcessToNetwork returned false", null);
                showStatus("Unable to select Wi-Fi", "Retrying connection...");
                return;
            }
            web.setVisibility(View.VISIBLE);
            chooserOverlay.setVisibility(View.GONE);
            pageFailed = false;
            CrashReporter.log("Loading ESP32 page " + url);
            CrashReporter.stage("webview-load-url");
            webAuthAttempted = false;
            try {
                web.loadUrl(url);
            } catch (RuntimeException error) {
                webViewLoadPolicy.failed();
                pageFailed = true;
                CrashReporter.recordIssue("WebViewLoadFailure",
                        "Unable to start loading selected Smart Cooler page", error);
                showStatus("Interface unavailable", "Retrying the page...");
            }
        });
    }

    private static boolean isDeviceUrl(String address, String ip) {
        try {
            Uri uri = Uri.parse(address);
            return "http".equalsIgnoreCase(uri.getScheme()) && ip.equals(uri.getHost());
        } catch (Exception ignored) {
            return false;
        }
    }

    private void enableImmersiveMode() {
        // Fullscreen is nonessential: a vendor-specific failure must not crash the app.
        try {
            View decor = getWindow().getDecorView();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // View.getWindowInsetsController() returns null until the view is attached.
                // Window.getInsetsController() can throw on some Android 16 devices here.
                WindowInsetsController controller = decor.getWindowInsetsController();
                if (controller == null) return;

                getWindow().setDecorFitsSystemWindows(false);
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            } else {
                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        } catch (RuntimeException e) {
            CrashReporter.error("Immersive mode initialization failed", e);
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enableImmersiveMode();
    }

    @Override public void onBackPressed() {
        if (chooserRequested) {
            CrashReporter.log("User exited device selector");
            super.onBackPressed();
        } else {
            // Android Back always opens the device selector, regardless of WebView history.
            // Back returns to the saved inventory; it NEVER starts scanning.
            chooserRequested = true;
            scanRequested = false;
            scanGeneration.incrementAndGet();
            CrashReporter.stage("device-selector");
            showChooserUi(false);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        activityResumed = true;
        CrashReporter.foreground(true);
        CrashReporter.log("MainActivity.onResume");
        // Only poll a selected device while the UI is visible. One immediate check
        // refreshes stale IP/network state after returning from the lock screen.
        main.removeCallbacks(periodicCheck);
        main.postDelayed(periodicCheck, CHECK_EVERY_MS);
        if (rendererRecoveryPending) main.post(this::restoreWebViewAfterRendererExit);
        else if (!chooserRequested && selectedDeviceId != null) checkConnection();
        if (updateChecker != null) updateChecker.onResume();
    }

    @Override protected void onPause() {
        activityResumed = false;
        main.removeCallbacks(periodicCheck);
        CrashReporter.log("MainActivity.onPause");
        CrashReporter.foreground(false);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (updateChecker != null) updateChecker.close();
        closing = true;
        rendererRecoveryPending = false;
        CrashReporter.stage("main-destroy");
        CrashReporter.log("MainActivity.onDestroy");
        main.removeCallbacks(periodicCheck);
        try {
            if (networkCallback != null) connectivity.unregisterNetworkCallback(networkCallback);
        } catch (RuntimeException e) {
            CrashReporter.error("Unregister Wi-Fi callback failed", e);
        }
        try {
            if (connectivity != null) connectivity.bindProcessToNetwork(null);
        } catch (RuntimeException e) {
            CrashReporter.error("Unbind Wi-Fi failed", e);
        }
        probes.shutdownNow();
        manualWorker.shutdownNow();
        worker.shutdownNow();
        if (web != null) {
            web.stopLoading();
            web.destroy();
        }
        super.onDestroy();
    }

    /** Attach HTTP Basic credentials only to the matching device IP. */
    private void attachHttpAuth(HttpURLConnection conn, String ip) {
        HttpCredentials credentials = httpCredentials;
        if (credentials == null || !ip.equals(credentials.ip)) return;

        String value = credentials.username + ":" + credentials.password;
        String encoded = android.util.Base64.encodeToString(
                value.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP
        );

        conn.setRequestProperty("Authorization", "Basic " + encoded);
    }

    /** Detect a standard HTTP Basic authentication challenge. */
    private boolean requiresHttpBasicAuth(Network network, String ip) {
        HttpURLConnection conn = null;

        try {
            conn = (HttpURLConnection) network.openConnection(
                    new URL("http://" + ip + "/data"));

            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1500);
            conn.setInstanceFollowRedirects(false);
            attachHttpAuth(conn, ip);

            if (conn.getResponseCode()
                    != HttpURLConnection.HTTP_UNAUTHORIZED) {
                return false;
            }

            String challenge = conn.getHeaderField("WWW-Authenticate");
            return challenge != null
                    && challenge.trim().regionMatches(
                            true, 0, "Basic", 0, 5);

        } catch (IOException error) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Request credentials without saving passwords to preferences. */
    private void requestHttpCredentials(
            String ip, Runnable onLogin, Runnable onCancel) {

        if (closing || !authDialogOpen.compareAndSet(false, true)) return;

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(
                dp(UiDimensions.DIALOG_CONTENT_HORIZONTAL_DP),
                dp(UiDimensions.DIALOG_CONTENT_TOP_DP),
                dp(UiDimensions.DIALOG_CONTENT_HORIZONTAL_DP),
                0
        );

        EditText password = new EditText(this);
        password.setSingleLine(true);
        password.setHint("Password");
        password.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setTextColor(getColor(R.color.sc_text_primary));
        password.setHintTextColor(getColor(R.color.sc_text_secondary));

        form.addView(password);

        newDialog()
                .setTitle("Web access")
                .setMessage("Enter the password for Smart Cooler")
                .setView(form)
                .setNegativeButton("Cancel", (dialog, which) -> {
                    authDialogOpen.set(false);
                    if (onCancel != null) onCancel.run();
                })
                .setPositiveButton("Login", (dialog, which) -> {
                    httpCredentials = new HttpCredentials(
                            ip,
                            "",
                            password.getText().toString()
                    );

                    authDialogOpen.set(false);
                    onLogin.run();
                })
                .setOnCancelListener(dialog -> {
                    authDialogOpen.set(false);
                    if (onCancel != null) onCancel.run();
                })
                .show();
    }

    /** Return to the chooser after an authentication cancellation. */
    private void returnToChooserAfterAuthCancel() {
        chooserRequested = true;
        scanRequested = false;
        scanGeneration.incrementAndGet();
        showChooserUi(false);
    }

    /** Session-only HTTP credentials, never written to disk. */
    private static final class HttpCredentials {
        final String ip;
        final String username;
        final String password;

        HttpCredentials(String ip, String username, String password) {
            this.ip = ip;
            this.username = username;
            this.password = password;
        }
    }

    private static final class WifiLink {
        final Network network;
        final String ip;
        final int prefix;
        final String gateway;
        WifiLink(Network network, String ip, int prefix, String gateway) {
            this.network = network;
            this.ip = ip;
            this.prefix = prefix;
            this.gateway = gateway;
        }
    }
}
