package com.defha.voiceisolator;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Serves app files for sharing, read-only, with per-URI grants. Only
 * files inside the results / extracted / share folders can ever be
 * served (canonical-path checked, so no traversal).
 */
public final class ShareProvider extends ContentProvider {
    public static final String AUTHORITY = "com.defha.voiceisolator.share";

    public static Uri uriFor(File file) {
        return buildUri("results", file);
    }

    public static Uri uriForExtracted(File file) {
        return buildUri("extracted", file);
    }

    /** Files staged in cacheDir/share (encoded saves, model ZIP). */
    public static Uri uriForShare(File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("share")
                .appendPath(file.getName())
                .build();
    }

    private static Uri buildUri(String root, File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(root)
                .appendPath(file.getParentFile().getName())
                .appendPath(file.getName())
                .build();
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        try {
            String path = uri.getPath();
            if (path == null) throw new FileNotFoundException("bad uri");
            File base;
            String rest;
            if (path.startsWith("/results/")) {
                base = new File(getContext().getFilesDir(), "results");
                rest = path.substring("/results/".length());
            } else if (path.startsWith("/extracted/")) {
                base = new File(getContext().getFilesDir(), "extracted");
                rest = path.substring("/extracted/".length());
            } else if (path.startsWith("/share/")) {
                base = new File(getContext().getCacheDir(), "share");
                rest = path.substring("/share/".length());
            } else {
                throw new FileNotFoundException("bad uri");
            }
            File root = base.getCanonicalFile();
            File file = new File(root, rest).getCanonicalFile();
            if (!file.getPath().startsWith(root.getPath() + File.separator)
                    || !file.isFile()) {
                throw new FileNotFoundException("not found");
            }
            return file;
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    @Override
    public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(resolve(uri),
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            File file = resolve(uri);
            cursor.addRow(new Object[]{displayName(file), file.length()});
        } catch (FileNotFoundException ignored) {
        }
        return cursor;
    }

    /** "vocal.wav" -> "<song> - <vocals>.wav" using the result metadata. */
    private String displayName(File file) {
        String kind = "vocal.wav".equals(file.getName()) ? Strings.t("الصوت")
                : "instr.wav".equals(file.getName()) ? Strings.t("الموسيقى") : null;
        if (kind == null) return file.getName();
        if (!new File(file.getParentFile(), "meta.properties").isFile()) {
            return file.getName();
        }
        java.util.Properties p = new java.util.Properties();
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(
                    new File(file.getParentFile(), "meta.properties"));
            try { p.load(in); } finally { in.close(); }
        } catch (IOException ignored) {
        }
        String name = p.getProperty("name", Strings.t("نتيجة العزل"));
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        return name + " - " + kind + ".wav";
    }

    @Override
    public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return "application/octet-stream";
        String lower = name.toLowerCase();
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".onnx")) return "application/octet-stream";
        return "application/octet-stream";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
