package io.freegen.smartcooler;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Minimal native launcher. No WebView is created here, so the user can export a
 * crash report on the NEXT launch even when the main page immediately crashes.
 */
public final class StartupActivity extends Activity {
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashReporter.stage("startup");
        CrashReporter.log("StartupActivity.onCreate");
        continueLaunch();
    }

    private void continueLaunch() {
        if (CrashReporter.hasPendingCrash()) {
            CrashReporter.stage("recovery-screen");
            showRecovery();
        } else launchMain();
    }

    private void launchMain() {
        CrashReporter.stage("launching-main");
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    @Override protected void onResume() {
        super.onResume();
        CrashReporter.foreground(true);
    }

    @Override protected void onPause() {
        CrashReporter.foreground(false);
        super.onPause();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        LocalReportSaver.finish(this, requestCode, resultCode, data);
    }

    private void showRecovery() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(Color.rgb(18, 18, 18));
        int pad = Math.round(UiDimensions.RECOVERY_CONTENT_PADDING_DP
                * getResources().getDisplayMetrics().density);
        panel.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Smart Cooler: crash detected");
        title.setTextColor(Color.WHITE);
        title.setTextSize(UiDimensions.TEXT_RECOVERY_TITLE_SP);
        title.setGravity(Gravity.CENTER);
        panel.addView(title);

        TextView detail = new TextView(this);
        detail.setText("The previous session ended unexpectedly. "
                + "You can save the diagnostic log locally or try opening the app again. "
                + "No ADB or storage permission is needed.");
        detail.setTextColor(Color.LTGRAY);
        detail.setTextSize(UiDimensions.TEXT_RECOVERY_DETAIL_SP);
        detail.setGravity(Gravity.CENTER);
        detail.setPadding(0, pad, 0, pad);
        panel.addView(detail);

        Button share = new Button(this);
        share.setText("Save diagnostic log");
        share.setOnClickListener(v -> {
            try {
                LocalReportSaver.start(this, LocalReportSaver.REQ_DIAGNOSTIC,
                        "smartcooler-diagnostic.txt", CrashReporter.readLog());
            } catch (Exception ex) {
                Toast.makeText(this, "Unable to start file save", Toast.LENGTH_LONG).show();
            }
        });
        panel.addView(share, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button retry = new Button(this);
        retry.setText("Try again");
        retry.setOnClickListener(v -> {
            CrashReporter.clearPendingCrash();
            CrashReporter.log("User chose to retry after crash");
            CrashReporter.stage("recovery-retry");
            launchMain();
        });
        panel.addView(retry, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(panel);
    }
}
