package com.defha.voiceisolator;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Saves files straight into Download/عزل الصوت/ via MediaStore
 * (Android 10+), no file picker and no storage permission.
 *
 * Name conflicts are never resolved silently (v1.5): the caller asks
 * the user first (replace / save with a new name / cancel, or a
 * standing preference from Settings) and passes the decision as a
 * {@link SavePlan.Action}. Replacement writes the new file fully
 * under a temporary name first and only then deletes the old row and
 * renames, so a failed encode/copy never destroys the existing file.
 * On Android 9 and older this returns null and the caller falls back
 * to the SAF picker instead of asking for broad storage permission.
 */
public final class DownloadsSaver {
    private DownloadsSaver() {}

    public static final String FOLDER = "عزل الصوت";
    public static final String RELATIVE_PATH =
            Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER;

    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    public static final class Saved {
        public Uri uri;
        public String displayName;
        /** Human path shown to the user. */
        public String displayPath;
    }

    /** An existing file in the app's Downloads folder. */
    public static final class Existing {
        public Uri uri;
        public String displayName;
    }

    /** True when a file with this exact name is already in the folder. */
    public static boolean exists(Context context, String displayName) {
        return isSupported() && findExisting(context, displayName) != null;
    }

    /** Finds a same-named file in Download/عزل الصوت/, or null. */
    public static Existing findExisting(Context context, String displayName) {
        if (!isSupported() || displayName == null) return null;
        ContentResolver resolver = context.getContentResolver();
        Cursor cursor = null;
        try {
            cursor = resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID,
                            MediaStore.Downloads.DISPLAY_NAME,
                            MediaStore.Downloads.RELATIVE_PATH},
                    MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                    new String[]{RELATIVE_PATH + "%"}, null);
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(1);
                    String path = cursor.getString(2);
                    if (name == null || !isOurFolder(path)) continue;
                    if (name.equalsIgnoreCase(displayName)) {
                        Existing existing = new Existing();
                        existing.uri = Uri.withAppendedPath(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                String.valueOf(cursor.getLong(0)));
                        existing.displayName = name;
                        return existing;
                    }
                }
            }
        } catch (Exception ignored) {
            // Best effort: save() re-checks before writing.
        } finally {
            if (cursor != null) cursor.close();
        }
        return null;
    }

    /** Lower-cased display names currently in the folder. */
    public static Set<String> existingNames(Context context) {
        Set<String> names = new HashSet<String>();
        if (!isSupported()) return names;
        ContentResolver resolver = context.getContentResolver();
        Cursor cursor = null;
        try {
            cursor = resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads.DISPLAY_NAME,
                            MediaStore.Downloads.RELATIVE_PATH},
                    MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                    new String[]{RELATIVE_PATH + "%"}, null);
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(0);
                    if (name != null && isOurFolder(cursor.getString(1))) {
                        names.add(name.toLowerCase(Locale.US));
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return names;
    }

    private static boolean isOurFolder(String relativePath) {
        if (relativePath == null) return false;
        String path = relativePath.trim();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return RELATIVE_PATH.equals(path);
    }

    /**
     * Copies {@code source} into Download/عزل الصوت/ as
     * {@code desiredName}, honoring the conflict decision: SAVE fails
     * if the name appeared in the meantime (so the user can be asked),
     * REPLACE swaps the old file only after the new one is fully
     * written, NEW_NAME keeps both with a numbered suffix. Returns
     * null when unsupported (pre-Android 10).
     */
    public static Saved save(Context context, File source, String desiredName,
                             String mimeType, SavePlan.Action action)
            throws IOException {
        if (!isSupported()) return null;
        if (action == null || action == SavePlan.Action.ASK) {
            throw new IllegalArgumentException("conflict decision required");
        }
        ContentResolver resolver = context.getContentResolver();
        Existing existing = findExisting(context, desiredName);
        if (existing != null && action == SavePlan.Action.SAVE) {
            throw new IOException(Strings.t(
                    "ظهر ملف بالاسم نفسه أثناء الحفظ. حاول مرة أخرى لاختيار الاستبدال أو اسم جديد."));
        }
        String finalName = desiredName;
        if (existing != null && action == SavePlan.Action.NEW_NAME) {
            finalName = Names.uniqueName(desiredName, existingNames(context));
        }
        boolean replacing = existing != null
                && action == SavePlan.Action.REPLACE;
        String writeName = replacing
                ? ".voiceisolator-" + System.currentTimeMillis()
                        + "-" + finalName
                : finalName;

        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, writeName);
        values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
        values.put(MediaStore.Downloads.RELATIVE_PATH, RELATIVE_PATH);
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException(Strings.t(
                    "تعذّر إنشاء الملف في مجلد التنزيلات."));
        }
        try {
            OutputStream out = resolver.openOutputStream(uri);
            if (out == null) {
                throw new IOException(Strings.t(
                        "تعذّرت الكتابة في مجلد التنزيلات."));
            }
            try {
                InputStream in = new FileInputStream(source);
                try {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } finally {
                    in.close();
                }
                out.flush();
            } finally {
                out.close();
            }
            if (replacing) {
                // New file is complete: now the old one may go.
                resolver.delete(existing.uri, null, null);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.DISPLAY_NAME, finalName);
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            throw e;
        }
        Saved saved = new Saved();
        saved.uri = uri;
        saved.displayName = queryDisplayName(resolver, uri, finalName);
        saved.displayPath = "Download/" + FOLDER + "/" + saved.displayName;
        return saved;
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri,
                                           String fallback) {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri,
                    new String[]{MediaStore.Downloads.DISPLAY_NAME},
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String n = cursor.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return fallback;
    }
}
