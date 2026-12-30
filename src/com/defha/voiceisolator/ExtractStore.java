package com.defha.voiceisolator;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/**
 * Audio extracted from videos, kept in the app's private folder so the
 * user can send it straight to separation without picking the file
 * again. A copy is also saved to Download/عزل الصوت/ at extraction time.
 */
public final class ExtractStore {
    public static final class Item {
        public String id;
        public String name;        // original video name
        public String fileName;    // extracted file inside dir
        public String savedPath;   // Download/... path, may be empty
        public long createdAt;
        public long durationMs;
        public File dir;
        public File file() { return new File(dir, fileName); }
        public long sizeBytes() { return file().length(); }
    }

    private final File root;

    public ExtractStore(Context context) {
        root = new File(context.getFilesDir(), "extracted");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
    }

    /** Creates a fresh folder; write the extracted file into it. */
    public Item create(String name, String fileName, long durationMs)
            throws IOException {
        String id = String.valueOf(System.currentTimeMillis());
        File dir = new File(root, id);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException(Strings.t("تعذّر إنشاء مجلد الاستخراج."));
        }
        Item item = new Item();
        item.id = id;
        item.name = name;
        item.fileName = fileName;
        item.savedPath = "";
        item.createdAt = System.currentTimeMillis();
        item.durationMs = durationMs;
        item.dir = dir;
        saveMeta(item);
        return item;
    }

    public void saveMeta(Item item) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", item.name);
        p.setProperty("fileName", item.fileName);
        p.setProperty("savedPath", item.savedPath == null ? "" : item.savedPath);
        p.setProperty("createdAt", String.valueOf(item.createdAt));
        p.setProperty("durationMs", String.valueOf(item.durationMs));
        FileOutputStream out = new FileOutputStream(new File(item.dir, "meta.properties"));
        try {
            p.store(out, "voice isolator extracted audio");
        } finally {
            out.close();
        }
    }

    public List<Item> list() {
        List<Item> items = new ArrayList<Item>();
        File[] dirs = root.listFiles();
        if (dirs == null) return items;
        for (File dir : dirs) {
            if (!dir.isDirectory()) continue;
            File meta = new File(dir, "meta.properties");
            if (!meta.isFile()) continue;
            Item item = new Item();
            item.id = dir.getName();
            item.dir = dir;
            item.name = Strings.t("بدون اسم");
            item.fileName = "";
            item.savedPath = "";
            item.createdAt = dir.lastModified();
            item.durationMs = 0;
            Properties p = new Properties();
            try {
                FileInputStream in = new FileInputStream(meta);
                try { p.load(in); } finally { in.close(); }
                item.name = p.getProperty("name", item.name);
                item.fileName = p.getProperty("fileName", "");
                item.savedPath = p.getProperty("savedPath", "");
                item.createdAt = parseLong(p.getProperty("createdAt"), item.createdAt);
                item.durationMs = parseLong(p.getProperty("durationMs"), 0);
            } catch (IOException ignored) {
            }
            if (!item.fileName.isEmpty() && item.file().isFile()) {
                items.add(item);
            }
        }
        Collections.sort(items, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return Long.compare(b.createdAt, a.createdAt);
            }
        });
        return items;
    }

    public void delete(Item item) {
        ResultStore.deleteRecursively(item.dir);
    }

    private static long parseLong(String s, long fallback) {
        try {
            return s == null ? fallback : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
