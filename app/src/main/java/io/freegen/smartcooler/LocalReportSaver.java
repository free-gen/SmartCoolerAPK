package io.freegen.smartcooler;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** User-selected local TXT export. No Internet, storage permission or sharing action. */
final class LocalReportSaver {
    static final int REQ_SCAN = 7101;
    static final int REQ_DIAGNOSTIC = 7102;
    private LocalReportSaver() { }

    private static File staged(Activity activity, int requestCode) {
        return new File(activity.getFilesDir(), "pending-export-" + requestCode + ".txt");
    }

    static void start(Activity activity, int requestCode, String fileName, String content) {
        if (content == null || content.isEmpty()) return;
        try {
            File target = staged(activity, requestCode);
            try (FileOutputStream stream = new FileOutputStream(target)) {
                stream.write(DiagnosticQueue.redact(content).getBytes(StandardCharsets.UTF_8));
            }
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TITLE, fileName);
            activity.startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            Toast.makeText(activity, "Could not open Save dialog", Toast.LENGTH_LONG).show();
        }
    }

    static void finish(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_SCAN && requestCode != REQ_DIAGNOSTIC) return;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        File stagedFile = staged(activity, requestCode);
        if (!stagedFile.isFile()) {
            Toast.makeText(activity, "Report is no longer available", Toast.LENGTH_LONG).show();
            return;
        }
        try (FileInputStream input = new FileInputStream(stagedFile);
             OutputStream output = activity.getContentResolver().openOutputStream(data.getData())) {
            if (output == null) throw new IllegalStateException("No document output stream");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            output.flush();
            stagedFile.delete();
            Toast.makeText(activity, "Report saved", Toast.LENGTH_SHORT).show();
        } catch (Exception error) {
            Toast.makeText(activity, "Could not save report", Toast.LENGTH_LONG).show();
        }
    }
}
