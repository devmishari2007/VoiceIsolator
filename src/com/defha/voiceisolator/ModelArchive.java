package com.defha.voiceisolator;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Export/import of the separation model as a shareable ZIP (pure Java,
 * unit-testable) — the user's idea: send the model to a friend, who
 * restores it from the file instead of downloading it again.
 *
 * Safety: import accepts a ZIP containing the model (new neutral
 * name, or the v1.1 name/readme) or a bare .onnx file. Entries with absolute or ".." paths are
 * rejected (zip-slip), the extracted size is capped at the exact model
 * size (zip-bomb guard), and the result is accepted only when size and
 * SHA-256 match the known model fingerprint. Nothing is installed
 * until verification passes; the caller swaps files atomically.
 */
public final class ModelArchive {
    private ModelArchive() {}

    public interface Progress {
        void onProgress(long done, long total);
        boolean isCancelled();
    }

    /** Neutral model file name inside newly exported ZIPs. */
    public static final String EXPORT_MODEL_NAME = "voice-model.onnx";
    public static final String NOTICES_NAME = "notices.txt";
    /** v1.1 exports used this readme name; import still accepts them. */
    public static final String LEGACY_README_NAME = "اقرأني.txt";
    private static final int MAX_ENTRIES = 16;

    /** Writes model (neutral name) + legal notices into a ZIP. */
    public static void exportZip(File modelFile, File zipOut, Progress progress)
            throws IOException {
        ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(zipOut));
        try {
            zip.setLevel(1); // model weights barely compress; keep it fast
            zip.putNextEntry(new ZipEntry(EXPORT_MODEL_NAME));
            copyWithProgress(new FileInputStream(modelFile), zip,
                    modelFile.length(), progress, null, true);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(NOTICES_NAME));
            zip.write(LegalNotices.noticesFileText().getBytes("UTF-8"));
            zip.closeEntry();
        } finally {
            zip.close();
        }
    }

    /**
     * Imports a model from {@code source} (ZIP or bare ONNX) into
     * {@code destTemp}, verifying exact size and SHA-256.
     *
     * @throws IOException with an Arabic, user-facing message on any problem
     */
    public static void importModel(File source, File destTemp,
                                   long expectedSize, String expectedSha256,
                                   Progress progress) throws IOException {
        if (source == null || !source.isFile() || source.length() == 0) {
            throw new IOException(Strings.t("الملف فارغ أو تعذّرت قراءته."));
        }
        boolean isZip = hasZipMagic(source);
        MessageDigest md = Sha256.newDigest();
        long written;
        if (isZip) {
            written = extractFromZip(source, destTemp, expectedSize, progress, md);
        } else {
            OutputStream out = new FileOutputStream(destTemp);
            try {
                written = copyWithProgress(new FileInputStream(source), out,
                        expectedSize, progress, md, true);
            } finally {
                out.close();
            }
        }
        if (written != expectedSize) {
            deleteQuietly(destTemp);
            throw new IOException(Strings.t("الملف ناقص أو ليس نموذج العزل الصحيح (الحجم غير مطابق)."));
        }
        String sha = Sha256.toHex(md.digest());
        if (!expectedSha256.equals(sha)) {
            deleteQuietly(destTemp);
            throw new IOException(Strings.t("لم تتطابق بصمة النموذج، فلم يتم اعتماده. تأكد من وصول الملف كاملًا وحاول من جديد."));
        }
    }

    private static long extractFromZip(File source, File destTemp,
                                       long expectedSize, Progress progress,
                                       MessageDigest md) throws IOException {
        ZipInputStream zip = new ZipInputStream(new FileInputStream(source));
        try {
            ZipEntry entry;
            int entries = 0;
            boolean found = false;
            long written = 0;
            while ((entry = zip.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw new IOException(Strings.t("يحتوي الملف المضغوط على ملفات كثيرة غير متوقعة."));
                }
                String name = entry.getName();
                if (isUnsafePath(name)) {
                    throw new IOException(Strings.t("يحتوي الملف المضغوط على مسار غير آمن، فتم رفضه."));
                }
                if (entry.isDirectory()) continue;
                String base = name.substring(name.lastIndexOf('/') + 1);
                boolean isModel = ModelInfo.MODEL_NAME.equals(base)
                        || base.toLowerCase().endsWith(".onnx");
                if (!isModel) continue; // notices/readme are ignored
                if (found) {
                    throw new IOException(Strings.t("يحتوي الملف المضغوط على أكثر من نموذج واحد."));
                }
                found = true;
                OutputStream out = new FileOutputStream(destTemp);
                try {
                    written = copyWithProgress(zip, out, expectedSize, progress, md, false);
                } finally {
                    out.close();
                }
                if (written > expectedSize) {
                    deleteQuietly(destTemp);
                    throw new IOException(Strings.t("النموذج داخل الملف أكبر من المتوقع، فتم رفضه."));
                }
            }
            if (!found) {
                throw new IOException(Strings.t("لم يتم العثور على نموذج العزل داخل هذا الملف المضغوط."));
            }
            return written;
        } finally {
            zip.close();
        }
    }

    /** Zip-slip guard: absolute paths, drive letters, or ".." segments. */
    static boolean isUnsafePath(String name) {
        if (name == null || name.isEmpty()) return true;
        String n = name.replace('\\', '/');
        if (n.startsWith("/") || n.startsWith("../") || n.contains("/../")
                || n.endsWith("/..") || n.equals("..")) {
            return true;
        }
        // Windows drive letter like C:/...
        return n.length() >= 2 && n.charAt(1) == ':'
                && Character.isLetter(n.charAt(0));
    }

    private static boolean hasZipMagic(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            byte[] magic = new byte[4];
            int n = in.read(magic);
            return n == 4 && magic[0] == 'P' && magic[1] == 'K'
                    && magic[2] == 3 && magic[3] == 4;
        } finally {
            in.close();
        }
    }

    private static long copyWithProgress(InputStream in, OutputStream out,
                                         long totalForProgress, Progress progress,
                                         MessageDigest md, boolean closeIn) throws IOException {
        byte[] buf = new byte[1 << 16];
        long done = 0;
        long lastReport = 0;
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                if (progress != null && progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                out.write(buf, 0, n);
                if (md != null) md.update(buf, 0, n);
                done += n;
                if (done > totalForProgress && md != null) {
                    // Import path: stop early on oversized content.
                    return done;
                }
                if (progress != null && done - lastReport > 262144) {
                    lastReport = done;
                    progress.onProgress(Math.min(done, totalForProgress),
                            totalForProgress);
                }
            }
        } finally {
            if (closeIn) in.close();
        }
        if (progress != null) {
            progress.onProgress(Math.min(done, totalForProgress), totalForProgress);
        }
        return done;
    }

    private static void deleteQuietly(File f) {
        //noinspection ResultOfMethodCallIgnored
        if (f != null) f.delete();
    }
}
