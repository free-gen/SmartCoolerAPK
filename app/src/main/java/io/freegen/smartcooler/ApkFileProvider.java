package io.freegen.smartcooler;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Read-only content URI for ONE verified APK in private cache. No extra libraries. */
public final class ApkFileProvider extends ContentProvider {
    private static final String ROUTE = "/release";
    private static final String FILE_NAME = "SmartCooler.apk";

    static Uri uri(String packageName) {
        return Uri.parse("content://" + packageName + ".apk" + ROUTE);
    }

    private File checkedFile(Uri uri) throws FileNotFoundException {
        if (!ROUTE.equals(uri.getPath()) || getContext() == null
                || !(getContext().getPackageName() + ".apk").equals(uri.getAuthority())) {
            throw new FileNotFoundException("Unsupported APK URI");
        }
        File apk = new File(new File(getContext().getCacheDir(), "updates"), FILE_NAME);
        if (!apk.isFile()) throw new FileNotFoundException("No verified update APK");
        return apk;
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) {
        return ROUTE.equals(uri.getPath()) ? "application/vnd.android.package-archive" : null;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read-only");
        return ParcelFileDescriptor.open(checkedFile(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        try {
            File file = checkedFile(uri);
            String[] columns = projection == null ? new String[] {
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
            MatrixCursor cursor = new MatrixCursor(columns);
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = FILE_NAME;
                if (OpenableColumns.SIZE.equals(columns[i])) row[i] = file.length();
            }
            cursor.addRow(row);
            return cursor;
        } catch (FileNotFoundException error) { return null; }
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] args) { throw new UnsupportedOperationException(); }
}
