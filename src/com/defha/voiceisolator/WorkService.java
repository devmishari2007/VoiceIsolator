package com.defha.voiceisolator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;

/**
 * Foreground service that keeps one long job (model download,
 * separation, extraction, encoding, model file export/import) running
 * while the user leaves the app or turns the screen off.
 *
 * Guarantees the user asked for:
 * - a progress notification with a real percentage, the operation and
 *   file name, and a working cancel action;
 * - a separate, dismissible heads-up notification when the job
 *   finishes, fails, or is cancelled (never ongoing, never stuck);
 * - the progress notification is removed on every exit path
 *   (success, error, cancel, service destruction);
 * - a partial wake lock only while work is actually running.
 *
 * The job body itself is supplied by MainActivity (same process). If
 * the process is killed outright the job does not resume mid-way; the
 * model download instead resumes from its partial file next time.
 */
public final class WorkService extends Service {
    public static final String ACTION_CANCEL =
            "com.defha.voiceisolator.action.CANCEL_WORK";
    public static final String EXTRA_OPEN_KIND = "openKind";
    public static final String EXTRA_OPEN_ID = "openId";
    public static final String EXTRA_SHARE_PATH = "sharePath";
    public static final String EXTRA_SHARE_MIME = "shareMime";
    /** "vocal" | "instr": open the result and show its save dialog. */
    public static final String EXTRA_SAVE_TRACK = "saveTrack";

    private static final String CHANNEL_PROGRESS = "work_progress";
    private static final String CHANNEL_DONE = "work_done";
    private static final int NOTIF_PROGRESS = 4101;
    private static final int NOTIF_DONE = 4102;
    private static final long WAKE_LOCK_TIMEOUT_MS = 6L * 60 * 60 * 1000;

    public interface Progress {
        void report(float fraction, String stage);
        /** Detail line shown under the stage, e.g. segment counters. */
        void reportDetail(String detail);
        boolean isCancelled();
    }

    public interface Body {
        Result run(Progress progress) throws Exception;
        /** Called when cancellation is requested (stop native work fast). */
        void onCancel();
    }

    /** Terminal outcome of a job, shown in-app or as a notification. */
    public static final class Result {
        public WorkState.Status status;
        public String title;
        public String message;
        /** result | extract | settings | home — where a tap should land. */
        public String openKind = "home";
        public String openId;
        /** Separation finished: notification offers save actions. */
        public boolean separationReady;
        /** When set, opening the app immediately offers this file to share. */
        public String sharePath;
        public String shareMime;

        public static Result done(String title, String message) {
            Result r = new Result();
            r.status = WorkState.Status.DONE;
            r.title = title;
            r.message = message;
            return r;
        }

        public static Result error(String title, String message) {
            Result r = new Result();
            r.status = WorkState.Status.ERROR;
            r.title = title;
            r.message = message;
            return r;
        }

        public static Result cancelled(String title, String message) {
            Result r = new Result();
            r.status = WorkState.Status.CANCELLED;
            r.title = title;
            r.message = message;
            return r;
        }

        public Result open(String kind, String id) {
            openKind = kind;
            openId = id;
            return this;
        }
    }

    public static final class Job {
        public final WorkState.Kind kind;
        public final String title;
        public final String fileName;
        public final Body body;
        public final WorkState state;

        public Job(WorkState.Kind kind, String title, String fileName,
                   Body body) {
            this.kind = kind;
            this.title = title;
            this.fileName = fileName;
            this.body = body;
            this.state = new WorkState(kind);
        }
    }

    /** Activity-side observer; terminal returns true when consumed in-app. */
    public interface Listener {
        void onProgress(Job job);
        boolean onTerminal(Job job, Result result);
    }

    private static volatile Job current;
    private static volatile Listener listener;

    private PowerManager.WakeLock wakeLock;
    private boolean started;

    public static boolean isRunning() {
        Job job = current;
        return job != null && job.state.isRunning();
    }

    public static Job currentJob() {
        return current;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    /**
     * Submits a job and starts the foreground service. Must be called
     * from a user action while the app is in the foreground.
     * Returns null on success, or a user-facing error message.
     */
    public static String submit(Context context, Job job) {
        synchronized (WorkService.class) {
            if (isRunning()) {
                return Strings.t(Strings.t("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            }
            current = job;
        }
        Intent intent = new Intent(context, WorkService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception e) {
            synchronized (WorkService.class) {
                if (current == job) current = null;
            }
            return Strings.t(Strings.t("تعذّر بدء العمل في الخلفية. أبقِ التطبيق مفتوحًا وحاول مرة أخرى."));
        }
        return null;
    }

    public static void cancelCurrent() {
        Job job = current;
        if (job == null) return;
        if (job.state.requestCancel()) {
            try {
                job.body.onCancel();
            } catch (Exception ignored) {
            }
        }
    }

    /** Removes a stale progress notification when no job is running. */
    public static void clearStaleNotifications(Context context) {
        if (isRunning()) return;
        NotificationManager nm = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF_PROGRESS);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            cancelCurrent();
            return START_NOT_STICKY;
        }
        Job job = current;
        if (job == null || !job.state.isRunning()) {
            // Nothing to do (e.g. process restarted): never leave a
            // progress notification behind.
            NotificationManager nm = notificationManager();
            if (nm != null) nm.cancel(NOTIF_PROGRESS);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (started) return START_NOT_STICKY;
        started = true;
        createChannels();
        try {
            Notification notification = buildProgressNotification(job);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_PROGRESS, notification,
                        foregroundType(job));
            } else {
                startForeground(NOTIF_PROGRESS, notification);
            }
        } catch (Exception e) {
            finish(job, Result.error(job.title,
                    Strings.t(Strings.t("تعذّر بدء العمل في الخلفية. أبقِ التطبيق مفتوحًا وحاول مرة أخرى."))));
            return START_NOT_STICKY;
        }
        acquireWakeLock();
        job.state.markStarted(System.currentTimeMillis());
        Thread thread = new Thread(new Runnable() {
            @Override public void run() {
                // Foreground priority: background throttling by some
                // manufacturers made long work look frozen (v1.3
                // feedback). The wake lock plus this priority keep
                // the CPU actually working while the screen is off.
                try {
                    Process.setThreadPriority(
                            Process.THREAD_PRIORITY_FOREGROUND);
                } catch (Exception ignored) {
                }
                runJob(job);
            }
        }, "work-service");
        thread.start();
        startHeartbeat(job);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        Job job = current;
        if (job != null && job.state.isRunning()) {
            cancelCurrent();
        }
        releaseWakeLock();
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        NotificationManager nm = notificationManager();
        if (nm != null) nm.cancel(NOTIF_PROGRESS);
        super.onDestroy();
    }

    private int foregroundType(Job job) {
        // The app targets API 34, where dataSync is the available
        // foreground-service type for user-initiated download and
        // processing work (mediaProcessing arrived with API 35).
        return ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
    }

    /**
     * One-second ticker: refreshes the progress notification and the
     * in-app screen with elapsed / remaining time even inside one
     * long chunk, so work never looks stuck. Stops with the job.
     */
    private void startHeartbeat(final Job job) {
        Thread ticker = new Thread(new Runnable() {
            @Override public void run() {
                while (job.state.isRunning()) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!job.state.isRunning()) return;
                    if (job.state.heartbeat(System.currentTimeMillis())) {
                        NotificationManager nm = notificationManager();
                        if (nm != null && job.state.isRunning()) {
                            nm.notify(NOTIF_PROGRESS,
                                    buildProgressNotification(job));
                        }
                    }
                    Listener l = listener;
                    if (l != null) l.onProgress(job);
                }
            }
        }, "work-heartbeat");
        ticker.setDaemon(true);
        ticker.start();
    }

    /** "1:23" style duration for notifications and the work screen. */
    static String formatDuration(long ms) {
        long totalSec = Math.max(0, ms / 1000);
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long sec = totalSec % 60;
        if (h > 0) {
            return h + ":" + (m < 10 ? "0" : "") + m
                    + ":" + (sec < 10 ? "0" : "") + sec;
        }
        return m + ":" + (sec < 10 ? "0" : "") + sec;
    }

    /** Elapsed + ETA line shared by notification and work screen. */
    static String timingLine(WorkState state, long nowMs) {
        StringBuilder sb = new StringBuilder();
        sb.append(Strings.t("المنقضي ")).append(formatDuration(
                state.elapsedMs(nowMs)));
        long eta = state.etaMs(nowMs);
        if (eta >= 0) {
            sb.append("  •  ").append(Strings.t("المتبقي تقريبًا "))
                    .append(formatDuration(eta));
        }
        String detail = state.detail();
        if (detail != null && !detail.isEmpty()) {
            sb.append("  •  ").append(detail);
        }
        return sb.toString();
    }

    private void runJob(final Job job) {
        Result result;
        try {
            result = job.body.run(new Progress() {
                @Override public void report(float fraction, String stage) {
                    boolean due = job.state.report(fraction, stage,
                            System.currentTimeMillis());
                    if (due) {
                        NotificationManager nm = notificationManager();
                        if (nm != null && job.state.isRunning()) {
                            nm.notify(NOTIF_PROGRESS,
                                    buildProgressNotification(job));
                        }
                    }
                    Listener l = listener;
                    if (l != null) l.onProgress(job);
                }

                @Override public void reportDetail(String detail) {
                    job.state.setDetail(detail);
                }

                @Override public boolean isCancelled() {
                    return job.state.isCancelRequested();
                }
            });
            if (result == null) {
                result = Result.done(job.title,
                        Strings.t(Strings.t("اكتمل العمل بنجاح.")));
            }
        } catch (Throwable e) {
            // Throwable, not just Exception: an OutOfMemoryError in
            // native-heavy work must still reach finish() so the
            // progress notification is removed and the user sees a
            // reason instead of the job silently vanishing (v1.6.1).
            if (job.state.isCancelRequested()) {
                result = Result.cancelled(job.title,
                        Strings.t(Strings.t("أُلغي العمل.")));
            } else {
                String message = e.getMessage();
                result = Result.error(job.title,
                        message != null && !message.isEmpty()
                                ? message
                                : Strings.t(Strings.t("حدث خطأ غير متوقع.")));
            }
        }
        finish(job, result);
    }

    /** Single exit path: cleanup first, then tell the user exactly once. */
    private void finish(Job job, Result result) {
        if (!job.state.finish(result.status)) return;
        synchronized (WorkService.class) {
            if (current == job) current = null;
        }
        releaseWakeLock();
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        NotificationManager nm = notificationManager();
        if (nm != null) nm.cancel(NOTIF_PROGRESS);

        boolean consumed = false;
        Listener l = listener;
        if (l != null) {
            try {
                consumed = l.onTerminal(job, result);
            } catch (Exception ignored) {
                consumed = false;
            }
        }
        if (!consumed && nm != null) {
            nm.notify(NOTIF_DONE, buildDoneNotification(job, result));
        }
        stopSelf();
    }

    // ------------------------------------------------------------ wake lock
    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager)
                    getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "voiceisolator:work");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
        } catch (Exception ignored) {
            wakeLock = null;
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    // ------------------------------------------------------------ notifications
    private NotificationManager notificationManager() {
        return (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = notificationManager();
        if (nm == null) return;
        NotificationChannel progress = new NotificationChannel(
                CHANNEL_PROGRESS, Strings.t(Strings.t("تقدم العمل")),
                NotificationManager.IMPORTANCE_LOW);
        progress.setDescription(
                Strings.t(Strings.t("نسبة تقدم التنزيل والمعالجة أثناء العمل في الخلفية")));
        progress.setShowBadge(false);
        nm.createNotificationChannel(progress);
        NotificationChannel done = new NotificationChannel(
                CHANNEL_DONE, Strings.t(Strings.t("اكتمال العمل")),
                NotificationManager.IMPORTANCE_HIGH);
        done.setDescription(
                Strings.t(Strings.t("تنبيه عند اكتمال التنزيل أو المعالجة أو حدوث خطأ")));
        nm.createNotificationChannel(done);
    }

    private PendingIntent openAppIntent(Job job, Result result) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (result != null) {
            intent.putExtra(EXTRA_OPEN_KIND, result.openKind);
            intent.putExtra(EXTRA_OPEN_ID, result.openId);
            intent.putExtra(EXTRA_SHARE_PATH, result.sharePath);
            intent.putExtra(EXTRA_SHARE_MIME, result.shareMime);
        } else if (job != null) {
            intent.putExtra(EXTRA_OPEN_KIND,
                    job.kind == WorkState.Kind.DOWNLOAD
                            || job.kind == WorkState.Kind.MODEL_FILE
                            ? "settings" : "processing");
        }
        return PendingIntent.getActivity(this, 7, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * Opens the separation result and immediately shows the save
     * dialog for one track, so a name conflict is asked about in the
     * app instead of saving a silent duplicate from the notification.
     */
    private PendingIntent saveTrackIntent(Result result, boolean vocal) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setAction("com.defha.voiceisolator.action.SAVE_"
                + (vocal ? "VOCAL" : "INSTR"));
        intent.setData(android.net.Uri.parse("voiceisolator://save/"
                + (vocal ? "vocal" : "instr") + "/" + result.openId));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra(EXTRA_OPEN_KIND, "result");
        intent.putExtra(EXTRA_OPEN_ID, result.openId);
        intent.putExtra(EXTRA_SAVE_TRACK, vocal ? "vocal" : "instr");
        return PendingIntent.getActivity(this, vocal ? 11 : 12, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildProgressNotification(Job job) {
        int percent = job.state.percent();
        String stage = job.state.stage();
        StringBuilder text = new StringBuilder();
        if (stage != null && !stage.isEmpty()) text.append(stage).append("  ");
        text.append(percent).append(Strings.t("٪"));
        if (job.fileName != null && !job.fileName.isEmpty()) {
            text.append("  •  ").append(Names.baseName(job.fileName));
        }
        String timing = timingLine(job.state, System.currentTimeMillis());
        String bigText = text + "\n" + timing;
        Intent cancel = new Intent(this, WorkService.class);
        cancel.setAction(ACTION_CANCEL);
        PendingIntent cancelIntent = PendingIntent.getService(this, 8, cancel,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_PROGRESS)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(R.drawable.ic_stat_work)
                .setContentTitle(job.title)
                .setContentText(text.toString())
                .setStyle(new Notification.BigTextStyle().bigText(bigText))
                .setSubText(timing)
                .setProgress(100, percent, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(openAppIntent(job, null))
                .addAction(R.drawable.ic_stat_cancel,
                        Strings.t(Strings.t("إلغاء")), cancelIntent)
                .build();
    }

    private Notification buildDoneNotification(Job job, Result result) {
        String title = result.title != null ? result.title : job.title;
        String message = result.message != null ? result.message : "";
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_DONE)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_stat_work)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new Notification.BigTextStyle().bigText(message))
                .setAutoCancel(true)
                .setOngoing(false)
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setDefaults(Notification.DEFAULT_SOUND
                        | Notification.DEFAULT_VIBRATE)
                .setPriority(Notification.PRIORITY_HIGH)
                .setContentIntent(openAppIntent(job, result));
        if (result.separationReady
                && result.status == WorkState.Status.DONE
                && result.openId != null) {
            builder.addAction(R.drawable.ic_stat_work,
                    Strings.t("حفظ الصوت"), saveTrackIntent(result, true));
            builder.addAction(R.drawable.ic_stat_work,
                    Strings.t("حفظ الموسيقى"), saveTrackIntent(result, false));
        }
        return builder.build();
    }
}
