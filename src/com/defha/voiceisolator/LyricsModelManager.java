package com.defha.voiceisolator;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Owns the offline lyrics model files (encoder, decoder,
 * vocabulary) for one chosen size. Downloaded only when the user
 * taps download, resumable per file, SHA-256 verified before use,
 * deletable, and exportable/importable as one ZIP like the
 * separation model. Files never leave the phone; the only network
 * use is this manual download.
 */
public final class LyricsModelManager {
    public interface Listener {
        void onProgress(long downloaded, long total);
        void onDone();
        void onError(String message);
        void onCancelled();
    }

    private final File root;
    private volatile boolean cancelRequested;

    public LyricsModelManager(Context context) {
        root = new File(context.getFilesDir(), "lyrics-model");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
    }

    public File dirFor(LyricsModelInfo.Variant variant) {
        File dir = new File(root, variant.id);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public File fileFor(LyricsModelInfo.Variant variant,
                        LyricsModelInfo.ModelFile file) {
        return new File(dirFor(variant), file.localName);
    }

    /** All files present with exact sizes (hash checked separately). */
    public boolean isPresent(LyricsModelInfo.Variant variant) {
        for (LyricsModelInfo.ModelFile f : variant.files()) {
            File local = fileFor(variant, f);
            if (!local.isFile() || local.length() != f.size) return false;
        }
        return true;
    }

    /** Full SHA-256 verification. Call off the UI thread. */
    public boolean verify(LyricsModelInfo.Variant variant) {
        try {
            if (!isPresent(variant)) return false;
            for (LyricsModelInfo.ModelFile f : variant.files()) {
                if (!f.sha256.equals(Sha256.ofFile(fileFor(variant, f)))) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Bytes already downloaded (installed + resumable partials). */
    public long downloadedBytes(LyricsModelInfo.Variant variant) {
        long sum = 0;
        for (LyricsModelInfo.ModelFile f : variant.files()) {
            File local = fileFor(variant, f);
            if (local.isFile() && local.length() == f.size) {
                sum += f.size;
            } else {
                File part = partFor(variant, f);
                if (part.isFile()) {
                    sum += Math.min(part.length(), f.size);
                }
            }
        }
        return sum;
    }

    /**
     * Exact bytes a manual download still needs. Files already
     * verified on the phone are skipped by download(), so after
     * the v1.6.2 encoder change this is only the compatible
     * encoder, not the whole model again.
     */
    public long missingBytes(LyricsModelInfo.Variant variant) {
        return Math.max(0,
                variant.totalSize() - downloadedBytes(variant));
    }

    /**
     * True when an old, incompatible encoder is on the phone
     * (v1.6/v1.6.1 int8 encoder: different size) while the rest
     * of the model is present, so only that one file needs a
     * manual re-download.
     */
    public boolean encoderNeedsReplace(
            LyricsModelInfo.Variant variant) {
        File encoder = fileFor(variant, variant.encoder);
        if (!encoder.isFile()
                || encoder.length() == variant.encoder.size) {
            return false;
        }
        File decoder = fileFor(variant, variant.decoder);
        File vocab = fileFor(variant, variant.vocab);
        return decoder.isFile()
                && decoder.length() == variant.decoder.size
                && vocab.isFile()
                && vocab.length() == variant.vocab.size;
    }

    public void delete(LyricsModelInfo.Variant variant) {
        for (LyricsModelInfo.ModelFile f : variant.files()) {
            //noinspection ResultOfMethodCallIgnored
            fileFor(variant, f).delete();
            //noinspection ResultOfMethodCallIgnored
            partFor(variant, f).delete();
        }
    }

    public void cancel() {
        cancelRequested = true;
    }

    private File partFor(LyricsModelInfo.Variant variant,
                         LyricsModelInfo.ModelFile file) {
        return new File(dirFor(variant), file.localName + ".part");
    }

    /**
     * Blocking download of every missing file; call on a background
     * thread. Partial files are kept across failures and cancel, so
     * the next attempt resumes with Range when the server allows.
     */
    public void download(LyricsModelInfo.Variant variant,
                         Listener listener) {
        cancelRequested = false;
        long total = variant.totalSize();
        long base = 0;
        try {
            for (LyricsModelInfo.ModelFile f : variant.files()) {
                File local = fileFor(variant, f);
                if (local.isFile() && local.length() == f.size
                        && f.sha256.equals(Sha256.ofFile(local))) {
                    base += f.size;
                    listener.onProgress(base, total);
                    continue;
                }
                //noinspection ResultOfMethodCallIgnored
                local.delete();
                downloadOne(variant, f, base, total, listener);
                if (cancelRequested) {
                    listener.onCancelled();
                    return;
                }
                base += f.size;
                listener.onProgress(base, total);
            }
            if (!verify(variant)) {
                listener.onError(Strings.t(
                        "لم تتطابق بصمة نموذج الكلمات، فلم يتم اعتماده. نزّله من جديد."));
                return;
            }
            listener.onDone();
        } catch (IOException e) {
            if (cancelRequested) listener.onCancelled();
            else listener.onError(e.getMessage());
        }
    }

    private void downloadOne(LyricsModelInfo.Variant variant,
                             LyricsModelInfo.ModelFile file,
                             long base, long total, Listener listener)
            throws IOException {
        File part = partFor(variant, file);
        if (part.length() > file.size) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
        String lastError = null;
        for (int attempt = 1; attempt <= DownloadPlan.MAX_ATTEMPTS;
             attempt++) {
            if (cancelRequested) return;
            if (part.length() == file.size) break;
            int httpCode = 0;
            try {
                downloadAttempt(file, part, base, total, listener);
                if (cancelRequested) return;
                if (part.length() == file.size) break;
                lastError = Strings.t("لم يكتمل التنزيل. حاول مرة أخرى.");
            } catch (HttpFailure e) {
                if (e.code == 416) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    httpCode = 0;
                } else {
                    httpCode = e.code;
                }
                lastError = Strings.t("ردّ الخادم بالرمز ") + e.code + ".";
            } catch (IOException e) {
                if (cancelRequested) return;
                lastError = e.getMessage();
            }
            if (!DownloadPlan.shouldRetry(attempt, httpCode, false)) {
                throw new IOException(lastError != null ? lastError
                        : Strings.t("تعذّر التنزيل."));
            }
            if (!sleepInterruptibly(DownloadPlan.backoffMs(attempt))) {
                return;
            }
        }
        if (part.length() != file.size) {
            throw new IOException(Strings.t(
                    "لم يكتمل التنزيل. حاول مرة أخرى."));
        }
        if (!file.sha256.equals(Sha256.ofFile(part))) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IOException(Strings.t(
                    "لم تتطابق بصمة الملف، فحُذف حفاظًا على السلامة. نزّله من جديد."));
        }
        File local = fileFor(variant, file);
        //noinspection ResultOfMethodCallIgnored
        local.delete();
        if (!part.renameTo(local)) {
            throw new IOException(Strings.t(
                    "تعذّر حفظ النموذج على الجهاز."));
        }
    }

    private void downloadAttempt(LyricsModelInfo.ModelFile file,
                                 File part, long base, long total,
                                 Listener listener) throws IOException {
        long existing = part.isFile() ? part.length() : 0;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(file.url).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent",
                    "VoiceIsolator/1.6 (Android)");
            String range = DownloadPlan.rangeHeader(existing);
            if (range != null) conn.setRequestProperty("Range", range);
            int code = conn.getResponseCode();
            DownloadPlan.Action action = DownloadPlan.decide(existing,
                    code, conn.getHeaderField("Content-Range"));
            if (action == DownloadPlan.Action.FAIL) {
                if (code >= 400) throw new HttpFailure(code);
                throw new IOException(Strings.t(
                        "استجابة غير متوقعة من الخادم."));
            }
            boolean append = action == DownloadPlan.Action.APPEND;
            long done = append ? existing : 0;
            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(part, append);
            byte[] buf = new byte[1 << 16];
            long lastReport = 0;
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelRequested) break;
                    out.write(buf, 0, n);
                    done += n;
                    if (done - lastReport > 262144) {
                        lastReport = done;
                        listener.onProgress(
                                base + Math.min(done, file.size), total);
                    }
                    if (done > file.size) {
                        throw new IOException(Strings.t(
                                "حجم الملف المنزّل أكبر من المتوقع."));
                    }
                }
                out.flush();
            } finally {
                try { out.close(); } catch (IOException ignored) {}
                try { in.close(); } catch (IOException ignored) {}
            }
            listener.onProgress(base + Math.min(done, file.size), total);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ------------------------------------------------------- export/import

    /**
     * Exports the installed model as one ZIP (neutral entry names
     * plus the required notices) for backup or sharing. Blocking.
     */
    public void exportZip(LyricsModelInfo.Variant variant, File zipOut,
                          Listener listener) {
        cancelRequested = false;
        try {
            if (!isPresent(variant)) {
                listener.onError(Strings.t(
                        "نموذج الكلمات غير موجود على الجهاز بعد."));
                return;
            }
            long total = variant.totalSize();
            long done = 0;
            ZipOutputStream zip = new ZipOutputStream(
                    new FileOutputStream(zipOut));
            try {
                zip.putNextEntry(new ZipEntry("variant.txt"));
                zip.write(variant.id.getBytes("UTF-8"));
                zip.closeEntry();
                for (LyricsModelInfo.ModelFile f : variant.files()) {
                    zip.putNextEntry(new ZipEntry(f.localName));
                    InputStream in = new FileInputStream(
                            fileFor(variant, f));
                    try {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (cancelRequested) {
                                throw new IOException("cancelled");
                            }
                            zip.write(buf, 0, n);
                            done += n;
                            listener.onProgress(done, total);
                        }
                    } finally {
                        in.close();
                    }
                    zip.closeEntry();
                }
                zip.putNextEntry(new ZipEntry("notices.txt"));
                zip.write(LegalNotices.lyricsNoticesFileText()
                        .getBytes("UTF-8"));
                zip.closeEntry();
            } finally {
                zip.close();
            }
            listener.onDone();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            zipOut.delete();
            if (cancelRequested || "cancelled".equals(e.getMessage())) {
                listener.onCancelled();
            } else {
                listener.onError(e.getMessage());
            }
        }
    }

    /**
     * Imports a model ZIP, verifying every file's size and SHA-256
     * against the variant named inside before installing anything.
     * Returns the imported variant id through {@link #lastImported}.
     * Blocking; zip-slip and oversized entries are refused.
     */
    public volatile String lastImported;

    public void importZip(File source, Listener listener) {
        cancelRequested = false;
        File staging = new File(root, "import-staging");
        deleteRecursively(staging);
        //noinspection ResultOfMethodCallIgnored
        staging.mkdirs();
        try {
            String variantId = null;
            long totalRead = 0;
            ZipInputStream zip = new ZipInputStream(
                    new FileInputStream(source));
            try {
                ZipEntry entry;
                int entries = 0;
                while ((entry = zip.getNextEntry()) != null) {
                    entries++;
                    if (entries > 8) {
                        throw new IOException(Strings.t(
                                "يحتوي الملف المضغوط على ملفات كثيرة غير متوقعة."));
                    }
                    String name = entry.getName();
                    if (name.contains("..") || name.startsWith("/")
                            || name.contains("\\")) {
                        throw new IOException(Strings.t(
                                "يحتوي الملف المضغوط على مسار غير آمن، فتم رفضه."));
                    }
                    String base = name.substring(
                            name.lastIndexOf('/') + 1);
                    if ("variant.txt".equals(base)) {
                        variantId = readSmall(zip).trim();
                        continue;
                    }
                    if (!"encoder.onnx".equals(base)
                            && !"decoder.onnx".equals(base)
                            && !"vocab.json".equals(base)) {
                        continue; // notices.txt and anything else: skip
                    }
                    File out = new File(staging, base);
                    FileOutputStream fos = new FileOutputStream(out);
                    try {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = zip.read(buf)) > 0) {
                            if (cancelRequested) {
                                throw new IOException("cancelled");
                            }
                            totalRead += n;
                            if (totalRead > LyricsModelInfo.ACCURATE
                                    .totalSize() + 1048576) {
                                throw new IOException(Strings.t(
                                        "النموذج داخل الملف أكبر من المتوقع، فتم رفضه."));
                            }
                            fos.write(buf, 0, n);
                            listener.onProgress(totalRead,
                                    LyricsModelInfo.ACCURATE.totalSize());
                        }
                    } finally {
                        fos.close();
                    }
                }
            } finally {
                zip.close();
            }
            if (variantId == null) {
                throw new IOException(Strings.t(
                        "لم يتم العثور على نموذج الكلمات داخل هذا الملف المضغوط."));
            }
            LyricsModelInfo.Variant variant =
                    LyricsModelInfo.variant(
                            LyricsModelInfo.validVariant(variantId));
            if (!variant.id.equals(variantId)) {
                throw new IOException(Strings.t(
                        "لم يتم العثور على نموذج الكلمات داخل هذا الملف المضغوط."));
            }
            for (LyricsModelInfo.ModelFile f : variant.files()) {
                File staged = new File(staging, f.localName);
                if (!staged.isFile() || staged.length() != f.size
                        || !f.sha256.equals(Sha256.ofFile(staged))) {
                    throw new IOException(Strings.t(
                            "لم تتطابق بصمة نموذج الكلمات، فلم يتم اعتماده. تأكد من وصول الملف كاملًا وحاول من جديد."));
                }
            }
            for (LyricsModelInfo.ModelFile f : variant.files()) {
                File local = fileFor(variant, f);
                //noinspection ResultOfMethodCallIgnored
                local.delete();
                if (!new File(staging, f.localName).renameTo(local)) {
                    throw new IOException(Strings.t(
                            "تعذّر تثبيت النموذج المستورد على الجهاز."));
                }
            }
            lastImported = variant.id;
            listener.onDone();
        } catch (IOException e) {
            if (cancelRequested || "cancelled".equals(e.getMessage())) {
                listener.onCancelled();
            } else {
                listener.onError(e.getMessage());
            }
        } finally {
            deleteRecursively(staging);
        }
    }

    private static String readSmall(InputStream in) throws IOException {
        byte[] buf = new byte[256];
        int read = 0;
        int n;
        while (read < buf.length
                && (n = in.read(buf, read, buf.length - read)) > 0) {
            read += n;
        }
        return new String(buf, 0, read, "UTF-8");
    }

    private static void deleteRecursively(File f) {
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

    private boolean sleepInterruptibly(long ms) {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (cancelRequested) return false;
            try {
                Thread.sleep(Math.min(100,
                        until - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancelRequested;
    }

    private static final class HttpFailure extends IOException {
        final int code;
        HttpFailure(int code) { super("http " + code); this.code = code; }
    }
}
