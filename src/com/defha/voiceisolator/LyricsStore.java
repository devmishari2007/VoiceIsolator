package com.defha.voiceisolator;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/** Lyrics projects kept in the app's private folder. */
public final class LyricsStore {
    public static final class Item {
        public String id;
        public String name;
        public String sourceUri = "";
        public boolean hasVideo;
        public long durationMs;
        public long createdAt;
        /** Language the lines were recognized in: ar / en / auto. */
        public String language = "auto";
        public File dir;
        public List<Lyrics.Line> lines = new ArrayList<Lyrics.Line>();
        // v1.6.1 partial/resume state. Old items default complete.
        public boolean complete = true;
        public int nextWindow;
        public int totalWindows;
        public String variant = "";
        public String recognitionUri = "";
        public String errorStage = "";
        public String errorCause = "";
        public String errorMessage = "";
        public String errorDetail = "";
        public String errorTech = "";
        // v1.7: language actually detected/used, isolate-first.
        public String detectedLanguage = "";
        public boolean isolateFirst;
        public boolean isolatedDone;
        // v1.7.1: manual sync offset and calibration flag.
        public long syncOffsetMs;
        public boolean syncCalibrated;

        public long sizeBytes() {
            File f = new File(dir, "lines.txt");
            return f.isFile() ? f.length() : 0;
        }
    }

    private final File root;

    public LyricsStore(Context context) {
        root = new File(context.getFilesDir(), "lyrics");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
    }

    public Item create(String name, String sourceUri, boolean hasVideo,
                       long durationMs, String language,
                       List<Lyrics.Line> lines) throws IOException {
        String id = String.valueOf(System.currentTimeMillis());
        File dir = new File(root, id);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException(Strings.t(
                    "تعذّر إنشاء مجلد الكلمات."));
        }
        Item item = new Item();
        item.id = id;
        item.name = name;
        item.sourceUri = sourceUri != null ? sourceUri : "";
        item.hasVideo = hasVideo;
        item.durationMs = durationMs;
        item.createdAt = System.currentTimeMillis();
        item.language = language != null ? language : "auto";
        item.dir = dir;
        item.lines = lines != null ? lines
                : new ArrayList<Lyrics.Line>();
        save(item);
        return item;
    }

    /** Creates an in-progress item so finished windows survive. */
    public Item createPartial(String name, String sourceUri,
                              String recognitionUri, boolean hasVideo,
                              long durationMs, String language,
                              String variant) throws IOException {
        Item item = create(name, sourceUri, hasVideo, durationMs,
                language, new ArrayList<Lyrics.Line>());
        item.complete = false;
        item.recognitionUri = recognitionUri != null
                ? recognitionUri : "";
        item.variant = variant != null ? variant : "";
        save(item);
        return item;
    }

    public void save(Item item) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", item.name);
        p.setProperty("sourceUri",
                item.sourceUri != null ? item.sourceUri : "");
        p.setProperty("hasVideo", item.hasVideo ? "1" : "0");
        p.setProperty("durationMs", String.valueOf(item.durationMs));
        p.setProperty("createdAt", String.valueOf(item.createdAt));
        p.setProperty("language",
                item.language != null ? item.language : "auto");
        p.setProperty("complete", item.complete ? "1" : "0");
        p.setProperty("nextWindow", String.valueOf(item.nextWindow));
        p.setProperty("totalWindows",
                String.valueOf(item.totalWindows));
        p.setProperty("variant",
                item.variant != null ? item.variant : "");
        p.setProperty("recognitionUri",
                item.recognitionUri != null ? item.recognitionUri : "");
        p.setProperty("errorStage",
                item.errorStage != null ? item.errorStage : "");
        p.setProperty("errorCause",
                item.errorCause != null ? item.errorCause : "");
        p.setProperty("errorMessage",
                item.errorMessage != null ? item.errorMessage : "");
        p.setProperty("errorDetail",
                item.errorDetail != null ? item.errorDetail : "");
        p.setProperty("errorTech",
                item.errorTech != null ? item.errorTech : "");
        p.setProperty("detectedLanguage",
                item.detectedLanguage != null
                        ? item.detectedLanguage : "");
        p.setProperty("isolateFirst", item.isolateFirst ? "1" : "0");
        p.setProperty("isolatedDone", item.isolatedDone ? "1" : "0");
        p.setProperty("syncOffsetMs",
                String.valueOf(item.syncOffsetMs));
        p.setProperty("syncCalibrated",
                item.syncCalibrated ? "1" : "0");
        // Write-then-rename so a kill mid-save keeps the old copy.
        File metaTmp = new File(item.dir, "meta.properties.tmp");
        FileOutputStream out = new FileOutputStream(metaTmp);
        try {
            p.store(out, "voice isolator lyrics");
            out.flush();
        } finally {
            out.close();
        }
        File linesTmp = new File(item.dir, "lines.txt.tmp");
        FileOutputStream linesOut = new FileOutputStream(linesTmp);
        try {
            linesOut.write(Lyrics.serialize(item.lines)
                    .getBytes(Charset.forName("UTF-8")));
            linesOut.flush();
        } finally {
            linesOut.close();
        }
        renameOver(linesTmp, new File(item.dir, "lines.txt"));
        renameOver(metaTmp, new File(item.dir, "meta.properties"));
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
            item.createdAt = dir.lastModified();
            Properties p = new Properties();
            try {
                FileInputStream in = new FileInputStream(meta);
                try { p.load(in); } finally { in.close(); }
            } catch (IOException ignored) {
            }
            item.name = p.getProperty("name", item.name);
            item.sourceUri = p.getProperty("sourceUri", "");
            item.hasVideo = "1".equals(p.getProperty("hasVideo", "0"));
            item.durationMs = parseLong(p.getProperty("durationMs"), 0);
            item.createdAt = parseLong(p.getProperty("createdAt"),
                    item.createdAt);
            item.language = p.getProperty("language", "auto");
            item.complete = !"0".equals(
                    p.getProperty("complete", "1"));
            item.nextWindow = (int) parseLong(
                    p.getProperty("nextWindow"), 0);
            item.totalWindows = (int) parseLong(
                    p.getProperty("totalWindows"), 0);
            item.variant = p.getProperty("variant", "");
            item.recognitionUri = p.getProperty("recognitionUri", "");
            item.errorStage = p.getProperty("errorStage", "");
            item.errorCause = p.getProperty("errorCause", "");
            item.errorMessage = p.getProperty("errorMessage", "");
            item.errorDetail = p.getProperty("errorDetail", "");
            item.errorTech = p.getProperty("errorTech", "");
            item.detectedLanguage =
                    p.getProperty("detectedLanguage", "");
            item.isolateFirst =
                    "1".equals(p.getProperty("isolateFirst", "0"));
            item.isolatedDone =
                    "1".equals(p.getProperty("isolatedDone", "0"));
            item.syncOffsetMs = Lyrics.clampOffsetMs(
                    parseLong(p.getProperty("syncOffsetMs"), 0));
            item.syncCalibrated =
                    "1".equals(p.getProperty("syncCalibrated", "0"));
            File linesFile = new File(dir, "lines.txt");
            if (linesFile.isFile()) {
                try {
                    item.lines = Lyrics.deserialize(readText(linesFile));
                } catch (IOException ignored) {
                }
            }
            items.add(item);
        }
        Collections.sort(items, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                return Long.compare(b.createdAt, a.createdAt);
            }
        });
        return items;
    }

    public void delete(Item item) {
        ResultStore.deleteRecursively(item.dir);
    }

    private static String readText(File file) throws IOException {
        FileInputStream in = new FileInputStream(file);
        try {
            java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(),
                    Charset.forName("UTF-8"));
        } finally {
            in.close();
        }
    }

    private static void renameOver(File from, File to)
            throws IOException {
        if (from.renameTo(to)) return;
        // Some filesystems refuse rename over an existing file.
        //noinspection ResultOfMethodCallIgnored
        to.delete();
        if (!from.renameTo(to)) {
            throw new IOException(Strings.t(
                    "تعذّر حفظ الكلمات على الجهاز."));
        }
    }

    private static long parseLong(String s, long fallback) {
        try {
            return s == null ? fallback : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
