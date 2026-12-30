package com.defha.voiceisolator;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Owns the on-device model file. The model is downloaded only when the
 * user explicitly taps download, with progress and cancel, and is
 * verified by SHA-256 before it is ever used. Audio files are never
 * uploaded anywhere; the only network use in the app is this download.
 */
public final class ModelManager {
    public interface DownloadListener {
        void onProgress(long downloaded, long total);
        void onDone();
        void onError(String message);
        void onCancelled();
    }

    private final File modelFile;
    private final File partFile;
    private volatile boolean cancelRequested;
    private volatile boolean downloading;
    private volatile boolean archiveBusy;
    private volatile boolean archiveCancel;

    public ModelManager(Context context) {
        File dir = new File(context.getFilesDir(), "model");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        modelFile = new File(dir, ModelInfo.MODEL_NAME);
        partFile = new File(dir, ModelInfo.MODEL_NAME + ".part");
    }

    public File modelFile() { return modelFile; }

    /** Present with the exact expected size (hash verified separately). */
    public boolean isPresent() {
        return modelFile.isFile() && modelFile.length() == ModelInfo.MODEL_SIZE;
    }

    public boolean isDownloading() { return downloading; }

    /** Bytes of a resumable partial download already on disk. */
    public long partSize() {
        return partFile.isFile() ? partFile.length() : 0;
    }

    /** Full SHA-256 verification. Call off the UI thread. */
    public boolean verify() {
        try {
            return isPresent()
                    && ModelInfo.MODEL_SHA256.equals(Sha256.ofFile(modelFile));
        } catch (IOException e) {
            return false;
        }
    }

    public void delete() {
        //noinspection ResultOfMethodCallIgnored
        modelFile.delete();
        //noinspection ResultOfMethodCallIgnored
        partFile.delete();
    }

    public void cancelDownload() {
        cancelRequested = true;
    }

    public boolean isArchiveBusy() { return archiveBusy; }

    public void cancelArchive() { archiveCancel = true; }

    private ModelArchive.Progress archiveProgress(
            final DownloadListener listener) {
        return new ModelArchive.Progress() {
            @Override public void onProgress(long done, long total) {
                listener.onProgress(done, total);
            }
            @Override public boolean isCancelled() { return archiveCancel; }
        };
    }

    /**
     * Exports the installed model as a ZIP (model + notices) so the user
     * can send it to a friend. Blocking; call on a background thread.
     */
    public void exportZip(File zipOut, DownloadListener listener) {
        archiveBusy = true;
        archiveCancel = false;
        try {
            if (!isPresent()) {
                listener.onError(Strings.t("النموذج غير موجود على الجهاز بعد."));
                return;
            }
            ModelArchive.exportZip(modelFile, zipOut, archiveProgress(listener));
            listener.onDone();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            zipOut.delete();
            if ("cancelled".equals(e.getMessage()) || archiveCancel) {
                listener.onCancelled();
            } else {
                listener.onError(Strings.t("تعذّر تجهيز ملف النموذج: ") + e.getMessage());
            }
        } finally {
            archiveBusy = false;
        }
    }

    /**
     * Imports/restores the model from a ZIP or bare ONNX file the user
     * picked. Verified by size + SHA-256, then swapped in atomically
     * (same folder rename), replacing any existing model only after
     * verification passes. Blocking; call on a background thread.
     */
    public void importModel(File source, DownloadListener listener) {
        archiveBusy = true;
        archiveCancel = false;
        File temp = new File(modelFile.getParentFile(),
                ModelInfo.MODEL_NAME + ".import");
        try {
            ModelArchive.importModel(source, temp, ModelInfo.MODEL_SIZE,
                    ModelInfo.MODEL_SHA256, archiveProgress(listener));
            // Atomic-ish swap within the same directory.
            File backup = new File(modelFile.getParentFile(),
                    ModelInfo.MODEL_NAME + ".old");
            //noinspection ResultOfMethodCallIgnored
            backup.delete();
            boolean hadOld = modelFile.isFile() && modelFile.renameTo(backup);
            if (!temp.renameTo(modelFile)) {
                if (hadOld) {
                    //noinspection ResultOfMethodCallIgnored
                    backup.renameTo(modelFile);
                }
                listener.onError(Strings.t("تعذّر تثبيت النموذج المستورد على الجهاز."));
                return;
            }
            //noinspection ResultOfMethodCallIgnored
            backup.delete();
            listener.onDone();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            if ("cancelled".equals(e.getMessage()) || archiveCancel) {
                listener.onCancelled();
            } else {
                listener.onError(e.getMessage());
            }
        } finally {
            archiveBusy = false;
        }
    }

    /**
     * Blocking, resumable download; call on a background thread.
     * A partial file is kept across network failures and cancellation,
     * and the next attempt resumes with a Range request when the
     * server supports it (otherwise it restarts cleanly). The finished
     * file is verified by size and SHA-256 before it is installed.
     */
    public void download(DownloadListener listener) {
        downloading = true;
        cancelRequested = false;
        try {
            if (partFile.length() > ModelInfo.MODEL_SIZE) {
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
            }
            String lastError = null;
            for (int attempt = 1; attempt <= DownloadPlan.MAX_ATTEMPTS;
                 attempt++) {
                if (cancelRequested) {
                    listener.onCancelled();
                    return;
                }
                if (partFile.length() == ModelInfo.MODEL_SIZE) break;
                int httpCode = 0;
                try {
                    httpCode = downloadAttempt(listener);
                    if (cancelRequested) {
                        listener.onCancelled();
                        return;
                    }
                    if (partFile.length() == ModelInfo.MODEL_SIZE) break;
                    lastError = Strings.t(Strings.t("لم يكتمل التنزيل. حاول مرة أخرى."));
                } catch (HttpFailure e) {
                    if (e.code == 416) {
                        // Partial file no longer matches the server copy:
                        // discard it and restart from zero on the retry.
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                        httpCode = 0;
                    } else {
                        httpCode = e.code;
                    }
                    lastError = Strings.t(Strings.t("ردّ الخادم بالرمز ")) + e.code + ".";
                } catch (IOException e) {
                    if (cancelRequested) {
                        listener.onCancelled();
                        return;
                    }
                    lastError = e.getMessage();
                }
                if (!DownloadPlan.shouldRetry(attempt, httpCode, false)) {
                    listener.onError(lastError != null ? lastError
                            : Strings.t(Strings.t("تعذّر التنزيل.")));
                    return;
                }
                if (!sleepInterruptibly(DownloadPlan.backoffMs(attempt))) {
                    listener.onCancelled();
                    return;
                }
            }
            if (partFile.length() != ModelInfo.MODEL_SIZE) {
                listener.onError(Strings.t(Strings.t("لم يكتمل التنزيل. حاول مرة أخرى.")));
                return;
            }
            listener.onProgress(ModelInfo.MODEL_SIZE, ModelInfo.MODEL_SIZE);
            String sha = Sha256.ofFile(partFile);
            if (!ModelInfo.MODEL_SHA256.equals(sha)) {
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
                listener.onError(Strings.t(
                        Strings.t("لم تتطابق بصمة الملف، فحُذف حفاظًا على السلامة. نزّله من جديد.")));
                return;
            }
            //noinspection ResultOfMethodCallIgnored
            modelFile.delete();
            if (!partFile.renameTo(modelFile)) {
                listener.onError(Strings.t(Strings.t("تعذّر حفظ النموذج على الجهاز.")));
                return;
            }
            listener.onDone();
        } catch (IOException e) {
            if (cancelRequested) listener.onCancelled();
            else listener.onError(Strings.t(Strings.t("تعذّر التنزيل: ")) + e.getMessage());
        } finally {
            downloading = false;
        }
    }

    /**
     * One download attempt. Returns the HTTP code (0 on plain I/O
     * failure, which is rethrown as IOException after recording it in
     * the return path of the caller via {@link DownloadAttemptException}
     * semantics: I/O failures throw, HTTP failures return their code).
     */
    private int downloadAttempt(DownloadListener listener) throws IOException {
        long existing = partFile.isFile() ? partFile.length() : 0;
        HttpURLConnection conn = null;
        try {
            URL url = new URL(ModelInfo.MODEL_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "VoiceIsolator/1.3 (Android)");
            String range = DownloadPlan.rangeHeader(existing);
            if (range != null) conn.setRequestProperty("Range", range);
            int code = conn.getResponseCode();
            DownloadPlan.Action action = DownloadPlan.decide(existing, code,
                    conn.getHeaderField("Content-Range"));
            if (action == DownloadPlan.Action.FAIL) {
                if (code >= 400) {
                    throw new HttpFailure(code);
                }
                throw new IOException(Strings.t(Strings.t("استجابة غير متوقعة من الخادم.")));
            }
            boolean append = action == DownloadPlan.Action.APPEND;
            long done = append ? existing : 0;
            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(partFile, append);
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
                                Math.min(done, ModelInfo.MODEL_SIZE),
                                ModelInfo.MODEL_SIZE);
                    }
                    if (done > ModelInfo.MODEL_SIZE) {
                        throw new IOException(Strings.t(
                                Strings.t("حجم الملف المنزّل أكبر من المتوقع.")));
                    }
                }
                out.flush();
            } finally {
                try { out.close(); } catch (IOException ignored) {}
                try { in.close(); } catch (IOException ignored) {}
            }
            listener.onProgress(Math.min(done, ModelInfo.MODEL_SIZE),
                    ModelInfo.MODEL_SIZE);
            return code;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static final class HttpFailure extends IOException {
        final int code;
        HttpFailure(int code) { super("http " + code); this.code = code; }
    }

    private boolean sleepInterruptibly(long ms) {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (cancelRequested) return false;
            try {
                Thread.sleep(Math.min(100, until - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancelRequested;
    }
}
