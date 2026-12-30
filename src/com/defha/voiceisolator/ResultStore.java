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

/** Separated results kept in the app's private folder. */
public final class ResultStore {
    public static final class Item {
        public String id;
        public String name;
        public long createdAt;
        public long durationMs;
        /** Download/عزل الصوت/... paths once saved; "" until then. */
        public String savedVocalPath = "";
        public String savedInstrPath = "";
        /** Original source (for video export / lyrics), may be "". */
        public String sourceUri = "";
        public boolean hasVideo;
        public long trimStartMs;
        public long trimEndMs;
        /** Vocal enhancement settings for this result (v1.6). */
        public Enhance.Settings enhance = new Enhance.Settings();
        /** Saved balance for this result (v1.9). */
        public int vocalPercent = 100;
        public int instrPercent = 100;
        /** Burned-lyrics style, encoded (v1.9). */
        public String burnStyle = "";
        /** Normalize the mix level on save (v1.9, off default). */
        public boolean normalizeOnSave;
        public File dir;
        public File vocalFile() { return new File(dir, "vocal.wav"); }
        public File enhancedVocalFile() {
            return new File(dir, "vocal-enhanced.wav");
        }
        public File instrFile() { return new File(dir, "instr.wav"); }
        public long sizeBytes() {
            return vocalFile().length() + instrFile().length();
        }
    }

    private final File root;

    public ResultStore(Context context) {
        root = new File(context.getFilesDir(), "results");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
    }

    public File root() { return root; }

    /** Creates a fresh result folder; write vocal.wav/instr.wav into it. */
    public Item create(String name, long durationMs) throws IOException {
        String id = String.valueOf(System.currentTimeMillis());
        File dir = new File(root, id);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException(Strings.t("تعذّر إنشاء مجلد النتيجة."));
        }
        Item item = new Item();
        item.id = id;
        item.name = name;
        item.createdAt = System.currentTimeMillis();
        item.durationMs = durationMs;
        item.dir = dir;
        saveMeta(item);
        return item;
    }

    public void saveMeta(Item item) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", item.name);
        p.setProperty("createdAt", String.valueOf(item.createdAt));
        p.setProperty("durationMs", String.valueOf(item.durationMs));
        p.setProperty("savedVocalPath",
                item.savedVocalPath == null ? "" : item.savedVocalPath);
        p.setProperty("savedInstrPath",
                item.savedInstrPath == null ? "" : item.savedInstrPath);
        p.setProperty("sourceUri",
                item.sourceUri != null ? item.sourceUri : "");
        p.setProperty("hasVideo", item.hasVideo ? "1" : "0");
        p.setProperty("trimStartMs", String.valueOf(item.trimStartMs));
        p.setProperty("trimEndMs", String.valueOf(item.trimEndMs));
        p.setProperty("enhance", item.enhance != null
                ? item.enhance.encode() : new Enhance.Settings().encode());
        p.setProperty("vocalPercent",
                String.valueOf(clampPercent(item.vocalPercent)));
        p.setProperty("instrPercent",
                String.valueOf(clampPercent(item.instrPercent)));
        p.setProperty("burnStyle",
                item.burnStyle != null ? item.burnStyle : "");
        p.setProperty("normalizeOnSave",
                item.normalizeOnSave ? "1" : "0");
        FileOutputStream out = new FileOutputStream(new File(item.dir, "meta.properties"));
        try {
            p.store(out, "voice isolator result");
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
            File vocal = new File(dir, "vocal.wav");
            File instr = new File(dir, "instr.wav");
            if (!vocal.isFile() || !instr.isFile()) continue;
            Item item = new Item();
            item.id = dir.getName();
            item.dir = dir;
            item.name = Strings.t("بدون اسم");
            item.createdAt = dir.lastModified();
            item.durationMs = 0;
            File meta = new File(dir, "meta.properties");
            if (meta.isFile()) {
                Properties p = new Properties();
                try {
                    FileInputStream in = new FileInputStream(meta);
                    try { p.load(in); } finally { in.close(); }
                    item.name = p.getProperty("name", item.name);
                    item.createdAt = parseLong(p.getProperty("createdAt"), item.createdAt);
                    item.durationMs = parseLong(p.getProperty("durationMs"), 0);
                    item.savedVocalPath = p.getProperty("savedVocalPath", "");
                    item.savedInstrPath = p.getProperty("savedInstrPath", "");
                    item.sourceUri = p.getProperty("sourceUri", "");
                    item.hasVideo = "1".equals(p.getProperty("hasVideo", "0"));
                    item.trimStartMs = parseLong(p.getProperty("trimStartMs"), 0);
                    item.trimEndMs = parseLong(p.getProperty("trimEndMs"), 0);
                    item.enhance = Enhance.Settings.decode(
                            p.getProperty("enhance", ""));
                    item.vocalPercent = clampPercent((int) parseLong(
                            p.getProperty("vocalPercent"), 100));
                    item.instrPercent = clampPercent((int) parseLong(
                            p.getProperty("instrPercent"), 100));
                    item.burnStyle = p.getProperty("burnStyle", "");
                    item.normalizeOnSave = "1".equals(
                            p.getProperty("normalizeOnSave", "0"));
                } catch (IOException ignored) {
                }
            }
            items.add(item);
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
        deleteRecursively(item.dir);
    }

    public static void deleteRecursively(File f) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    static int clampPercent(int value) {
        return Math.max(0, Math.min(100, value));
    }

    private static long parseLong(String s, long fallback) {
        try {
            return s == null ? fallback : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
