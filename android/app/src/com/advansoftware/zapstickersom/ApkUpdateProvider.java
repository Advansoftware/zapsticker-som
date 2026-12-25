package com.advansoftware.zapstickersom;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Pure-framework (zero-AndroidX) read-only ContentProvider that exposes only the
 * verified downloaded APK update to Android's package installer via temporary URI grant.
 */
public class ApkUpdateProvider extends ContentProvider {
    public static final String AUTHORITY = "com.advansoftware.zapstickersom.apkprovider";
    public static final String APK_PATH = "/apk/update.apk";
    private static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String DISPLAY_NAME = "ZapStickerSom-update.apk";

    public static Uri getApkUri() {
        return Uri.parse("content://" + AUTHORITY + APK_PATH);
    }

    public static File getUpdateDir(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "updates");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static File getUpdateApkFile(Context ctx) {
        return new File(getUpdateDir(ctx), "update.apk");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        if (uri != null && APK_PATH.equals(uri.getPath())) {
            return APK_MIME;
        }
        return null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        Context ctx = getContext();
        if (ctx == null || uri == null || !APK_PATH.equals(uri.getPath())) {
            return null;
        }
        File file = getUpdateApkFile(ctx);
        if (!file.exists() || !file.isFile()) {
            return null;
        }

        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};

        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            String col = cols[i];
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                row[i] = DISPLAY_NAME;
            } else if (OpenableColumns.SIZE.equals(col)) {
                row[i] = file.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null || uri == null || !APK_PATH.equals(uri.getPath())) {
            throw new FileNotFoundException("APK de atualização não encontrado.");
        }
        if (!"r".equals(mode)) {
            throw new SecurityException("Read-only APK provider");
        }
        File file = getUpdateApkFile(ctx);
        if (!file.exists() || !file.isFile()) {
            throw new FileNotFoundException("Arquivo APK de atualização não disponível.");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
