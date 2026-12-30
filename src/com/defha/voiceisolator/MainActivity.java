package com.defha.voiceisolator;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * «عزل الصوت» — separates vocals from music and extracts audio from
 * video, entirely on the phone. Single activity, programmatic iOS-style
 * UI, Arabic RTL, no clutter: home (two actions + recent), prepare
 * (trim), processing, result mixer, extraction result, settings
 * (model management lives there, not on home).
 */
public final class MainActivity extends Activity {
    private static final int REQ_PICK_SEPARATE = 1;
    private static final int REQ_PICK_EXTRACT = 2;
    private static final int REQ_SAVE_SAF = 3;
    private static final int REQ_IMPORT_MODEL = 4;
    private static final int REQ_NOTIFICATIONS = 5;
    private static final int REQ_PICK_BATCH = 6;
    private static final int REQ_PICK_LYRICS = 7;
    private static final int REQ_IMPORT_LYRICS_MODEL = 8;
    private static final int REQ_RELINK_VIDEO = 9;

    private enum Screen { ONBOARDING, HOME, PREPARE, PROCESSING, RESULT,
            EXTRACT_RESULT, SETTINGS, LYRICS_HOME, LYRICS }
    private enum Mode { SEPARATE, EXTRACT }

    // palette
    private int cBg, cCard, cText, cSecondary, cAccent, cAccentButton, cSeparator, cDanger, cSuccess;
    private Appearance.Palette palette;
    private FrameLayout contentFrame;
    private ImageView backdropView;
    private TextView bannerView;
    private final Runnable bannerHide = new Runnable() {
        @Override public void run() {
            if (bannerView != null) bannerView.setVisibility(View.GONE);
        }
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private Screen screen = Screen.HOME;

    private ModelManager modelManager;
    private LyricsModelManager lyricsModelManager;
    private ResultStore resultStore;
    private ExtractStore extractStore;
    private LyricsStore lyricsStore;
    private Prefs prefs;
    private List<OutFormats.Format> availableFormats;

    // model state
    private volatile boolean modelVerified;
    private volatile boolean modelChecking;
    private volatile boolean lyricsModelVerified;
    private volatile boolean lyricsModelChecking;

    // pending file being prepared
    private Uri pendingUri;
    private String pendingName;
    private Mode pendingMode = Mode.SEPARATE;
    private AudioDecoder.Probe pendingProbe;
    private boolean probeLoading;

    // visual trim / preview (prepare screen)
    private TrimSelection selection;
    private Uri selectionUri;
    private MediaPlayer previewPlayer;
    private boolean previewReady;
    private boolean previewPlaying;
    private long lastPreviewSeekAt;
    private SurfaceView previewSurface;
    private WavePreviewView wavePreview;
    private TrimTimelineView timeline;
    private TextView trimTimesLabel;
    private TextView previewTimeLabel;
    private TextView prepareSummary;
    private Button prepareStartButton;
    private Button previewPlayButton;
    private LinearLayout modeSegmentBox;
    private LinearLayout modelWarnCard;
    private List<Bitmap> thumbBitmaps;
    private float[] wavePeaks;
    private Uri timelineMediaUri;
    private volatile int timelineMediaGen;
    private final Runnable previewTicker = new Runnable() {
        @Override public void run() {
            tickPreview();
        }
    };

    // background work (WorkService owns the job; this is only UI state)
    private volatile Separator activeSeparator;
    private boolean resumed;
    private Runnable pendingAfterPermission;
    private boolean sharedPendingAfterOnboarding;
    private Intent pendingOpenIntent;
    private TextView procPercent, procStage, procName, procDetail;
    private ProgressBar procBar;

    // result / player
    private ResultStore.Item currentItem;
    private ExtractStore.Item currentExtract;
    private MixerPlayer player;
    private ImageButton playButton;
    private SeekBar seekBar;
    private TextView timeCurrent, timeTotal;
    private SeekBar vocalSlider, instrSlider;
    private WavePreviewView vocalWave, instrWave;
    private volatile int resultWaveGen;
    private Button[] presetButtons;
    private boolean userSeeking;

    // live source-video preview inside the result (v1.8). The
    // MediaPlayer is muted picture only; the audible mix is the
    // MixerPlayer above, so the original audio never doubles.
    private MediaPlayer resultVideoPlayer;
    // TextureView, not SurfaceView (v1.8.1): it renders inside the
    // normal view hierarchy, so the elevated/glass card, the rounded
    // black box and the status overlay cannot composite over the
    // picture the way they could over a SurfaceView hole on the
    // user's phone (card shown, mix playing, picture black).
    private TextureView resultVideoTexture;
    private ImageView resultVideoPoster;
    private FrameLayout resultVideoBox;
    private LinearLayout resultVideoCard;
    private LinearLayout resultVideoRecoveryBox;
    private TextView resultVideoStatus;
    private boolean resultVideoFirstFrame;
    private boolean resultVideoSurfaceAttached;
    private int resultVideoWatchdogRetries;
    private String resultVideoErrorDetail;
    private TextView resultMixSummary;
    private Button resultVideoFullscreenButton;
    private boolean resultVideoReady;
    private boolean resultVideoUnavailable;
    private boolean resultVideoFullscreen;
    private long resultVideoSourceDurationMs;
    private int resultVideoWidth;
    private int resultVideoHeight;
    private int resultVideoRotation;
    private volatile int resultVideoGen;
    private ResultStore.Item relinkItem;
    private final Runnable resultVideoTicker = new Runnable() {
        @Override public void run() { tickResultVideo(); }
    };
    private final Runnable resultVideoWatchdog = new Runnable() {
        @Override public void run() { checkResultVideoFirstFrame(); }
    };

    // batch separation queue (v1.6)
    private BatchQueue batchQueue;
    private List<Uri> batchUris;
    private LinearLayout batchListBox;
    private volatile boolean batchCancelCurrent;

    // v1.9: burned-lyrics overlay/style, short clip, preview
    // speed, hold-to-compare. Balance itself lives on the item.
    private LyricsStore.Item resultLyrics;
    private boolean resultLyricsRelative;
    private TextView burnOverlay;
    private boolean burnOverlayOn = true;
    private boolean burnStyleExpanded;
    private java.util.List<Lyrics.Line> resultBurnLines;
    private boolean clipExpanded;
    private long clipStartMs;
    private long clipEndMs;
    private int clipFadeInSec;
    private int clipFadeOutSec;
    private boolean clipPlaying;
    private TextView clipRangeLabel;
    private float previewSpeed = 1f;

    // vocal enhancement preview state (v1.6)
    private boolean enhanceExpanded;
    private boolean enhancePreviewAfter = true;
    private volatile int enhanceGen;
    private TextView enhanceStatus;

    // lyrics player state (v1.6)
    private LyricsStore.Item currentLyrics;
    private MediaPlayer lyricsPlayer;
    private boolean lyricsPlaying;
    private boolean lyricsReady;
    private SurfaceView lyricsSurface;
    private ScrollView lyricsScroll;
    private LinearLayout lyricsLinesBox;
    private List<TextView> lyricsLineViews;
    private int lyricsActiveIndex = -2;
    private SeekBar lyricsSeek;
    private TextView lyricsTimeCurrent, lyricsTimeTotal;
    private ImageButton lyricsPlayButton;
    private boolean lyricsSeeking;
    private final Runnable lyricsTicker = new Runnable() {
        @Override public void run() { tickLyrics(); }
    };

    // SAF fallback queue (Android 9 and older)
    private final ArrayDeque<Object[]> safQueue = new ArrayDeque<Object[]>();
    private File safSource;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        Strings.setLanguage(prefs.language());
        setupPalette();
        modelManager = new ModelManager(this);
        lyricsModelManager = new LyricsModelManager(this);
        resultStore = new ResultStore(this);
        extractStore = new ExtractStore(this);
        lyricsStore = new LyricsStore(this);
        availableFormats = OutFormats.available(
                android.os.Build.VERSION.SDK_INT, AudioEncoder.encoderMimes());
        root = new FrameLayout(this);
        applyRootDirection();
        backdropView = new ImageView(this);
        backdropView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(backdropView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        contentFrame = new FrameLayout(this);
        root.addView(contentFrame, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        bannerView = new TextView(this);
        bannerView.setVisibility(View.GONE);
        bannerView.setTextSize(15);
        bannerView.setGravity(Gravity.CENTER);
        bannerView.setPadding(dp(18), dp(12), dp(18), dp(12));
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        bannerLp.setMargins(dp(16), 0, dp(16), dp(24));
        bannerView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ui.removeCallbacks(bannerHide);
                bannerView.setVisibility(View.GONE);
            }
        });
        root.addView(bannerView, bannerLp);
        applyBackdrop();
        setContentView(root);
        applyWindowColors();
        WorkService.clearStaleNotifications(this);
        boolean shared = handleShareIntent(getIntent());
        if (Appearance.needsOnboarding(prefs.onboarded())) {
            sharedPendingAfterOnboarding = shared;
            if (getIntent() != null
                    && getIntent().hasExtra(WorkService.EXTRA_OPEN_KIND)) {
                pendingOpenIntent = new Intent(getIntent());
            }
            showOnboarding();
        } else if (handleOpenIntent(getIntent())) {
            // Landed from a completion notification.
        } else if (shared) {
            showPrepare();
        } else if (isProcessingJobRunning()) {
            showProcessingForCurrentJob();
        } else {
            showHome();
        }
        checkModelInBackground();
        checkLyricsModelInBackground();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (Appearance.needsOnboarding(prefs.onboarded())) {
            if (intent.hasExtra(WorkService.EXTRA_OPEN_KIND)) {
                pendingOpenIntent = new Intent(intent);
            }
            if (handleShareIntent(intent)) {
                sharedPendingAfterOnboarding = true;
            }
            return;
        }
        if (handleOpenIntent(intent)) return;
        if (handleShareIntent(intent) && !WorkService.isRunning()) {
            showPrepare();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        WorkService.setListener(workListener);
        WorkService.clearStaleNotifications(this);
        // Reflect a job that kept running while we were away.
        if (screen == Screen.HOME || screen == Screen.SETTINGS) {
            refreshForWorkState();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (player != null && player.isPlaying()) {
            player.pause();
            updatePlayButton();
        }
        pauseResultVideo();
        exitResultVideoFullscreen();
        pausePreview();
        pauseLyrics();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        WorkService.setListener(null);
        releaseResultVideo();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        switch (screen) {
            case ONBOARDING:
                // Mandatory first-run setup: no skipping.
                break;
            case RESULT:
            case EXTRACT_RESULT:
            case SETTINGS:
            case PREPARE:
            case LYRICS_HOME:
                stopPlayer();
                releaseLyricsPlayer();
                showHome();
                break;
            case LYRICS:
                releaseLyricsPlayer();
                showLyricsHome();
                break;
            case PROCESSING:
                // Work continues in the background; back just goes home.
                showHome();
                break;
            default:
                super.onBackPressed();
        }
    }

    /** Opens the right screen from a completion-notification tap. */
    private boolean handleOpenIntent(Intent intent) {
        if (intent == null) return false;
        String kind = intent.getStringExtra(WorkService.EXTRA_OPEN_KIND);
        if (kind == null) return false;
        String id = intent.getStringExtra(WorkService.EXTRA_OPEN_ID);
        String sharePath = intent.getStringExtra(WorkService.EXTRA_SHARE_PATH);
        String shareMime = intent.getStringExtra(WorkService.EXTRA_SHARE_MIME);
        final String saveTrack =
                intent.getStringExtra(WorkService.EXTRA_SAVE_TRACK);
        // Consume so a later resume does not re-open it.
        intent.removeExtra(WorkService.EXTRA_OPEN_KIND);
        intent.removeExtra(WorkService.EXTRA_SHARE_PATH);
        intent.removeExtra(WorkService.EXTRA_SAVE_TRACK);
        if ("result".equals(kind) && id != null) {
            for (final ResultStore.Item item : resultStore.list()) {
                if (id.equals(item.id)) {
                    showResult(item);
                    maybeShareFromIntent(sharePath, shareMime);
                    if (saveTrack != null) {
                        // Notification save action: open the save
                        // dialog so conflicts are asked, never silent.
                        final boolean vocal = "vocal".equals(saveTrack);
                        ui.post(new Runnable() {
                            @Override public void run() {
                                saveResultTrack(item, vocal);
                            }
                        });
                    }
                    return true;
                }
            }
        } else if ("extract".equals(kind) && id != null) {
            for (ExtractStore.Item item : extractStore.list()) {
                if (id.equals(item.id)) {
                    showExtractResult(item, null);
                    maybeShareFromIntent(sharePath, shareMime);
                    return true;
                }
            }
        } else if ("lyrics".equals(kind) && id != null) {
            for (LyricsStore.Item item : lyricsStore.list()) {
                if (id.equals(item.id)) {
                    showLyricsPlayer(item);
                    maybeShareFromIntent(sharePath, shareMime);
                    return true;
                }
            }
            showLyricsHome();
            return true;
        } else if ("lyrics_home".equals(kind)) {
            showLyricsHome();
            maybeShareFromIntent(sharePath, shareMime);
            return true;
        } else if ("settings".equals(kind)) {
            showSettings();
            maybeShareFromIntent(sharePath, shareMime);
            return true;
        } else if ("processing".equals(kind) && isProcessingJobRunning()) {
            showProcessingForCurrentJob();
            return true;
        }
        showHome();
        maybeShareFromIntent(sharePath, shareMime);
        return true;
    }

    private void maybeShareFromIntent(final String sharePath,
                                      final String shareMime) {
        if (sharePath == null) return;
        final File file = new File(sharePath);
        if (!file.isFile()) return;
        ui.post(new Runnable() {
            @Override public void run() {
                shareFile(file, ShareProvider.uriForShare(file),
                        shareMime != null ? shareMime : mimeForName(file.getName()));
            }
        });
    }

    // ------------------------------------------------------------- palette
    private boolean systemNight() {
        int mode = getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Effective darkness: user theme choice wins over the system. */
    private boolean isNight() {
        return Appearance.isDark(prefs.themeMode(), systemNight());
    }

    private void setupPalette() {
        Appearance.Accent accent = Appearance.accent(prefs.accentId());
        boolean night = isNight();
        palette = Appearance.palette(prefs.styleId(), night);
        cBg = Color.parseColor(palette.bgTop);
        cCard = Color.parseColor(palette.cardEffective);
        cText = Color.parseColor(palette.text);
        cSecondary = Color.parseColor(palette.secondary);
        cAccent = Color.parseColor(night ? accent.dark : accent.light);
        cAccentButton = Color.parseColor(
                night ? accent.buttonDark : accent.buttonLight);
        cSeparator = Color.parseColor(palette.separator);
        cDanger = Color.parseColor(palette.danger);
        cSuccess = Color.parseColor(palette.success);
    }

    private boolean isGlass() {
        return Appearance.STYLE_GLASS.equals(prefs.styleId());
    }

    private boolean isElectronic() {
        return Appearance.STYLE_ELECTRONIC.equals(prefs.styleId());
    }

    /**
     * Backdrop behind every screen: solid for formal, a soft gradient
     * with blurred color blobs for glass (real RenderEffect blur on
     * Android 12+, the pre-softened bitmap elsewhere), and a faint
     * technical grid for electronic.
     */
    private void applyBackdrop() {
        if (backdropView == null) return;
        root.setBackgroundColor(cBg);
        if (!isGlass() && !isElectronic()) {
            backdropView.setImageDrawable(null);
            backdropView.setBackgroundColor(cBg);
            if (Build.VERSION.SDK_INT >= 31) {
                backdropView.setRenderEffect(null);
            }
            return;
        }
        int w = 540, h = 960;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        GradientDrawable grad = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor(palette.bgTop),
                        Color.parseColor(palette.bgBottom)});
        grad.setBounds(0, 0, w, h);
        grad.draw(canvas);
        if (isGlass()) {
            int[] blobs = {cAccent, cAccentButton,
                    Color.parseColor(isNight() ? "#7A4DFF" : "#FFB3C7")};
            float[][] spots = {{0.18f, 0.14f, 0.42f}, {0.88f, 0.34f, 0.36f},
                    {0.30f, 0.86f, 0.46f}};
            for (int i = 0; i < blobs.length; i++) {
                int c = blobs[i];
                paint.setColor(Color.argb(isNight() ? 90 : 70,
                        Color.red(c), Color.green(c), Color.blue(c)));
                canvas.drawCircle(spots[i][0] * w, spots[i][1] * h,
                        spots[i][2] * w, paint);
            }
        } else {
            paint.setColor(Color.argb(isNight() ? 46 : 34,
                    Color.red(cAccent), Color.green(cAccent),
                    Color.blue(cAccent)));
            paint.setStrokeWidth(1.5f);
            for (int x = 0; x <= w; x += 45) {
                canvas.drawLine(x, 0, x, h, paint);
            }
            for (int y = 0; y <= h; y += 45) {
                canvas.drawLine(0, y, w, y, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3f);
            paint.setColor(Color.argb(isNight() ? 110 : 80,
                    Color.red(cAccent), Color.green(cAccent),
                    Color.blue(cAccent)));
            android.graphics.Path wave = new android.graphics.Path();
            for (int x = 0; x <= w; x += 6) {
                float y = h * 0.82f + (float) Math.sin(x / 38.0) * 26f;
                if (x == 0) wave.moveTo(x, y); else wave.lineTo(x, y);
            }
            canvas.drawPath(wave, paint);
        }
        backdropView.setBackgroundColor(Color.TRANSPARENT);
        backdropView.setImageBitmap(bmp);
        if (Build.VERSION.SDK_INT >= 31) {
            backdropView.setRenderEffect(isGlass()
                    ? android.graphics.RenderEffect.createBlurEffect(
                            60f, 60f, android.graphics.Shader.TileMode.CLAMP)
                    : null);
        }
    }

    /** Card background for the current style (glass/electronic/formal). */
    private Drawable cardBackground() {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(palette.cardRadiusDp));
        if (isGlass()) {
            d.setColors(new int[]{
                    Color.parseColor(isNight() ? "#66FFFFFF" : "#CCFFFFFF"),
                    Color.parseColor(palette.cardFill)});
            d.setOrientation(GradientDrawable.Orientation.TL_BR);
            d.setStroke(dp(1), Color.parseColor(
                    isNight() ? "#8CFFFFFF" : "#E6FFFFFF"));
        } else if (isElectronic()) {
            d.setColor(Color.parseColor(palette.cardFill));
            d.setStroke(dp(1), Color.argb(isNight() ? 160 : 110,
                    Color.red(cAccent), Color.green(cAccent),
                    Color.blue(cAccent)));
        } else {
            d.setColor(Color.parseColor(palette.cardFill));
        }
        return d;
    }

    private void applyRootDirection() {
        root.setLayoutDirection(Strings.isEnglish()
                ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_RTL);
    }

    private void applyWindowColors() {
        getWindow().setStatusBarColor(cBg);
        getWindow().setNavigationBarColor(cBg);
        int flags = getWindow().getDecorView().getSystemUiVisibility();
        if (isNight()) {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    /** Re-applies language/theme/accent everywhere, then rebuilds a screen. */
    private void applyAppearance(Runnable rebuild) {
        Strings.setLanguage(prefs.language());
        setupPalette();
        applyRootDirection();
        applyBackdrop();
        if (bannerView != null) {
            bannerView.setTextColor(cText);
            bannerView.setBackground(cardBackground());
        }
        applyWindowColors();
        if (rebuild != null) rebuild.run();
    }

    private AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(this,
                isNight() ? R.style.AppDialogDark : R.style.AppDialogLight);
    }

    private String backArrow() {
        return Strings.isEnglish() ? "\u2039 " : "\u203a ";
    }

    private String forwardChevron() {
        return Strings.isEnglish() ? "\u203a" : "\u2039";
    }

    // ------------------------------------------------------------- helpers
    private static String tr(String arabic) {
        return Strings.t(arabic);
    }

    private static String tr(String arabic, Object... args) {
        return Strings.t(arabic, args);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView text(String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams lpMargins(int w, int h, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout.LayoutParams weightLp() {
        LinearLayout.LayoutParams p = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.weight = 1;
        return p;
    }

    private Button primaryButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setBackground(rounded(cAccentButton, palette.buttonRadiusDp));
        b.setAllCaps(false);
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        return b;
    }

    private Button plainButton(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(16);
        b.setTextColor(color);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setAllCaps(false);
        return b;
    }

    private LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(cardBackground());
        if (isGlass()) c.setElevation(dp(6));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        return c;
    }

    private View separator() {
        View sep = new View(this);
        sep.setBackgroundColor(cSeparator);
        LinearLayout.LayoutParams sp = lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        sp.setMarginStart(dp(16));
        sp.topMargin = dp(8);
        sp.bottomMargin = dp(8);
        sep.setLayoutParams(sp);
        return sep;
    }

    private ScrollView scrollable(LinearLayout content) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.TRANSPARENT);
        content.setPadding(dp(20), dp(16), dp(20), dp(32));
        sv.addView(content);
        return sv;
    }

    private void setContent(LinearLayout content) {
        contentFrame.removeAllViews();
        contentFrame.addView(scrollable(content));
    }

    /**
     * In-app message bar (no Toast: some manufacturers render it with
     * a distorted app icon in the corner, which the user asked to
     * remove). Clean card, no icon, tap or timeout to dismiss.
     */
    private void toast(String s) {
        if (s == null || bannerView == null) return;
        bannerView.setText(s);
        bannerView.setTextColor(cText);
        bannerView.setBackground(cardBackground());
        if (isGlass()) bannerView.setElevation(dp(10));
        bannerView.setVisibility(View.VISIBLE);
        bannerView.bringToFront();
        ui.removeCallbacks(bannerHide);
        ui.postDelayed(bannerHide, 3500);
    }

    private static String formatTime(long ms) {
        return Trim.formatMs(ms);
    }

    private static String formatSize(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 100) return String.format(Locale.US, Strings.t("%.0f ميغابايت"), mb);
        if (mb >= 1) return String.format(Locale.US, Strings.t("%.1f ميغابايت"), mb);
        return String.format(Locale.US, Strings.t("%.0f كيلوبايت"), bytes / 1024.0);
    }

    private String displayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        String seg = uri.getLastPathSegment();
        return seg != null ? seg : Strings.t("ملف صوت");
    }

    private long querySize(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri,
                    new String[]{OpenableColumns.SIZE}, null, null, null);
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getLong(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return -1;
    }

    /** The save format from settings, if this device can write it. */
    private OutFormats.Format chosenFormat() {
        String id = prefs.formatId();
        for (OutFormats.Format f : availableFormats) {
            if (f.id.equals(id)) return f;
        }
        return OutFormats.FORMAT_WAV;
    }

    private String formatSummary() {
        OutFormats.Format f = chosenFormat();
        String s = f.ext.toUpperCase(Locale.US);
        int br = OutFormats.bitRate(f.id, prefs.bitrateQuality());
        if (br > 0) s += " • " + (br / 1000) + Strings.t(" كيلوبت/ثانية");
        return s;
    }

    private static String codecLabel(String mime) {
        if (mime == null) return Strings.t("ملف صوت");
        if (mime.contains("mpeg") || mime.contains("mp3")) return "MP3";
        if (mime.contains("mp4a") || mime.contains("aac")) return "AAC";
        if (mime.contains("opus")) return "Opus";
        if (mime.contains("vorbis")) return "Vorbis";
        if (mime.contains("flac")) return "FLAC";
        if (mime.contains("amr")) return "AMR";
        if (mime.contains("wav") || mime.contains("raw")) return "WAV";
        if (mime.contains("ac3")) return "AC3";
        return mime.replace("audio/", "").toUpperCase(Locale.US);
    }

    /** iOS-style segmented control; onPick receives the chosen index. */
    private interface SegmentPick { void onPick(int index); }

    private LinearLayout segmented(String[] labels, final int active,
                                   final SegmentPick pick) {
        LinearLayout seg = row();
        seg.setBackground(rounded(isGlass()
                ? Color.parseColor(isNight() ? "#40FFFFFF" : "#8CFFFFFF")
                : isNight() ? Color.parseColor("#2C2C2E")
                : Color.parseColor("#E9E9EA"), palette.buttonRadiusDp));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setTextSize(15);
            b.setAllCaps(false);
            if (i == active) {
                b.setBackground(cardBackground());
                b.setTextColor(cText);
                b.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                b.setBackgroundColor(Color.TRANSPARENT);
                b.setTextColor(cSecondary);
            }
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { pick.onPick(idx); }
            });
            seg.addView(b, weightLp());
        }
        return seg;
    }

    private LinearLayout headerWithBack(String backLabel, String title) {
        return headerWithBack(backLabel, title, 28, 0);
    }

    /**
     * Header with a bounded title: long file names (v1.6.2 lyrics
     * screen) shrink and ellipsize instead of filling the screen
     * and pushing the error card over the content.
     */
    private LinearLayout headerWithBack(String backLabel, String title,
                                        float titleSp, int maxLines) {
        LinearLayout content = column();
        Button back = plainButton(backArrow() + backLabel, cAccent);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stopPlayer();
                showHome();
            }
        });
        LinearLayout header = row();
        header.addView(back);
        content.addView(header);
        TextView titleView = text(title, titleSp, cText, true);
        if (maxLines > 0) {
            titleView.setMaxLines(maxLines);
            titleView.setEllipsize(
                    android.text.TextUtils.TruncateAt.END);
        }
        content.addView(titleView, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        return content;
    }

    // ------------------------------------------------- first-run setup
    /**
     * Mandatory one-time setup: language, theme, accent. No skip and
     * no back; every choice previews immediately. Shown on first open
     * (including the first open after updating to v1.3) and never again.
     */
    private void showOnboarding() {
        screen = Screen.ONBOARDING;
        stopPlayer();
        leavePrepare();
        LinearLayout content = column();
        content.addView(text(tr("عزل الصوت"), 34, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        content.addView(text(tr("اختر لغتك ومظهر التطبيق للبدء. يمكنك تغييرهما لاحقًا من الإعدادات."),
                15, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));

        LinearLayout card = card();
        card.addView(text(tr("اللغة"), 16, cText, true));
        card.addView(languageSelector(new Runnable() {
            @Override public void run() { showOnboarding(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        card.addView(text(tr("المظهر"), 16, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        card.addView(themeSelector(new Runnable() {
            @Override public void run() { showOnboarding(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        card.addView(text(tr("الثيمات"), 16, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        card.addView(styleSelector(new Runnable() {
            @Override public void run() { showOnboarding(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        card.addView(text(tr("اللون المميز"), 16, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        card.addView(accentSelector(new Runnable() {
            @Override public void run() { showOnboarding(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        content.addView(card, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 20));

        Button start = primaryButton(tr("ابدأ"));
        start.setTextSize(18);
        start.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs.setOnboarded(true);
                if (pendingOpenIntent != null) {
                    Intent open = pendingOpenIntent;
                    pendingOpenIntent = null;
                    if (handleOpenIntent(open)) return;
                }
                if (sharedPendingAfterOnboarding && pendingUri != null) {
                    sharedPendingAfterOnboarding = false;
                    showPrepare();
                } else if (isProcessingJobRunning()) {
                    showProcessingForCurrentJob();
                } else {
                    showHome();
                }
            }
        });
        content.addView(start, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        setContent(content);
    }

    private LinearLayout languageSelector(final Runnable afterChange) {
        return segmented(new String[]{"العربية", "English"},
                Strings.isEnglish() ? 1 : 0, new SegmentPick() {
                    @Override public void onPick(int index) {
                        prefs.setLanguage(index == 1
                                ? Appearance.LANG_EN : Appearance.LANG_AR);
                        applyAppearance(afterChange);
                    }
                });
    }

    private LinearLayout themeSelector(final Runnable afterChange) {
        String mode = prefs.themeMode();
        int active = Appearance.THEME_LIGHT.equals(mode) ? 0
                : Appearance.THEME_DARK.equals(mode) ? 1 : 2;
        return segmented(new String[]{tr("فاتح"), tr("داكن"), tr("حسب النظام")},
                active, new SegmentPick() {
                    @Override public void onPick(int index) {
                        prefs.setThemeMode(index == 0 ? Appearance.THEME_LIGHT
                                : index == 1 ? Appearance.THEME_DARK
                                : Appearance.THEME_SYSTEM);
                        applyAppearance(afterChange);
                    }
                });
    }

    /**
     * Horizontally scrollable accent picker: every color is fully
     * reachable by swiping, none is clipped at the edge in either
     * layout direction, and the selected color carries a clear ring.
     */
    private View accentSelector(final Runnable afterChange) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(2), dp(4), dp(2), dp(4));
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (final Appearance.Accent accent : Appearance.ACCENTS) {
            boolean selected = accent.id.equals(prefs.accentId());
            Button dot = new Button(this);
            dot.setText("");
            dot.setAllCaps(false);
            dot.setContentDescription(tr(accent.nameKey));
            int fill = Color.parseColor(
                    isNight() ? accent.buttonDark : accent.buttonLight);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(fill);
            if (selected) {
                GradientDrawable ring = new GradientDrawable();
                ring.setShape(GradientDrawable.OVAL);
                ring.setColor(Color.TRANSPARENT);
                ring.setStroke(dp(3), cText);
                LayerDrawable layers = new LayerDrawable(
                        new Drawable[]{circle, ring});
                layers.setLayerInset(0, dp(5), dp(5), dp(5), dp(5));
                dot.setBackground(layers);
            } else {
                dot.setBackground(circle);
            }
            dot.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs.setAccentId(accent.id);
                    applyAppearance(afterChange);
                }
            });
            LinearLayout.LayoutParams lp = lp(dp(48), dp(48));
            lp.setMarginEnd(dp(8));
            row.addView(dot, lp);
        }
        scroll.addView(row);
        return scroll;
    }

    /** Style picker: formal / glass / electronic, applies at once. */
    private LinearLayout styleSelector(final Runnable afterChange) {
        String[] labels = new String[Appearance.STYLES.length];
        int active = 0;
        for (int i = 0; i < Appearance.STYLES.length; i++) {
            labels[i] = tr(Appearance.STYLE_NAME_KEYS[i]);
            if (Appearance.STYLES[i].equals(prefs.styleId())) active = i;
        }
        return segmented(labels, active, new SegmentPick() {
            @Override public void onPick(int index) {
                prefs.setStyleId(Appearance.STYLES[index]);
                applyAppearance(afterChange);
            }
        });
    }

    // ------------------------------------------------- background work
    private boolean isProcessingJobRunning() {
        WorkService.Job job = WorkService.currentJob();
        return job != null && job.state.isRunning()
                && (job.kind == WorkState.Kind.SEPARATE
                || job.kind == WorkState.Kind.EXTRACT
                || job.kind == WorkState.Kind.BATCH
                || job.kind == WorkState.Kind.LYRICS
                || job.kind == WorkState.Kind.VIDEO);
    }

    private boolean isModelJobRunning() {
        WorkService.Job job = WorkService.currentJob();
        return job != null && job.state.isRunning()
                && (job.kind == WorkState.Kind.DOWNLOAD
                || job.kind == WorkState.Kind.MODEL_FILE);
    }

    private void refreshForWorkState() {
        if (screen == Screen.HOME) showHome();
        else if (screen == Screen.SETTINGS) showSettings();
        else if (screen == Screen.LYRICS_HOME) showLyricsHome();
        else if (screen == Screen.PROCESSING && !isProcessingJobRunning()) {
            showHome();
        }
    }

    private final WorkService.Listener workListener =
            new WorkService.Listener() {
        @Override public void onProgress(final WorkService.Job job) {
            ui.post(new Runnable() {
                @Override public void run() {
                    if (screen == Screen.PROCESSING
                            && isProcessingJobRunning()) {
                        updateProcessingUi(job);
                        if (job.kind == WorkState.Kind.BATCH) {
                            refreshBatchList();
                        }
                    } else if (screen == Screen.SETTINGS
                            && (job.kind == WorkState.Kind.DOWNLOAD
                            || job.kind == WorkState.Kind.MODEL_FILE)) {
                        updateModelProgress(
                                Math.round(job.state.fraction() * 1000), 1000);
                    } else if (screen == Screen.HOME) {
                        refreshHomeWorkStrip(job);
                    }
                }
            });
        }

        @Override public boolean onTerminal(final WorkService.Job job,
                                            final WorkService.Result result) {
            if (!resumed) return false;
            ui.post(new Runnable() {
                @Override public void run() {
                    handleWorkTerminal(job, result);
                }
            });
            return true;
        }
    };

    /** In-app completion: navigate + message, no duplicate notification. */
    private void handleWorkTerminal(WorkService.Job job,
                                    WorkService.Result result) {
        boolean wasProcessingScreen = screen == Screen.PROCESSING;
        if (job.kind == WorkState.Kind.DOWNLOAD
                || job.kind == WorkState.Kind.MODEL_FILE) {
            if (result.status == WorkState.Status.DONE) {
                modelVerified = modelManager.isPresent();
                lyricsModelVerified = lyricsModelManager.isPresent(
                        LyricsModelInfo.variant(prefs.lyricsVariant()));
            }
            if (result.message != null) toast(result.message);
            if (screen == Screen.LYRICS_HOME) showLyricsHome();
            else refreshModelUi();
            if (result.sharePath != null
                    && result.status == WorkState.Status.DONE) {
                maybeShareFromIntent(result.sharePath, result.shareMime);
            }
            return;
        }
        if (job.kind == WorkState.Kind.SEPARATE
                && result.status == WorkState.Status.DONE
                && "result".equals(result.openKind)) {
            clearPending();
            for (ResultStore.Item item : resultStore.list()) {
                if (item.id.equals(result.openId)) {
                    showResult(item);
                    if (!wasProcessingScreen) showDoneDialog(result);
                    return;
                }
            }
            showHome();
            toast(result.message);
        } else if (job.kind == WorkState.Kind.BATCH) {
            showHome();
            if (result.message != null) {
                dialogBuilder()
                        .setTitle(result.title)
                        .setMessage(result.message)
                        .setPositiveButton(tr("حسنًا"), null)
                        .show();
            }
        } else if (job.kind == WorkState.Kind.LYRICS
                && "lyrics".equals(result.openKind)
                && result.openId != null) {
            for (LyricsStore.Item item : lyricsStore.list()) {
                if (item.id.equals(result.openId)) {
                    showLyricsPlayer(item);
                    if (!wasProcessingScreen
                            && result.status
                                    == WorkState.Status.DONE) {
                        showDoneDialog(result);
                    }
                    return;
                }
            }
            showLyricsHome();
            toast(result.message);
        } else if (job.kind == WorkState.Kind.EXTRACT
                && result.status == WorkState.Status.DONE
                && "extract".equals(result.openKind)) {
            clearPending();
            for (ExtractStore.Item item : extractStore.list()) {
                if (item.id.equals(result.openId)) {
                    showExtractResult(item, result.message);
                    return;
                }
            }
            showHome();
            toast(result.message);
        } else {
            if (wasProcessingScreen || screen == Screen.HOME) showHome();
            if (result.message != null) toast(result.message);
            if (result.sharePath != null
                    && result.status == WorkState.Status.DONE) {
                maybeShareFromIntent(result.sharePath, result.shareMime);
            }
        }
    }

    private void showDoneDialog(WorkService.Result result) {
        dialogBuilder()
                .setTitle(result.title)
                .setMessage(result.message)
                .setPositiveButton(tr("حسنًا"), null)
                .show();
    }

    private TextView homeWorkStrip;

    private void refreshHomeWorkStrip(WorkService.Job job) {
        if (homeWorkStrip == null || screen != Screen.HOME) return;
        homeWorkStrip.setText(job.title + "  •  " + job.state.percent()
                + tr("٪") + "  —  " + tr("اضغط للمتابعة"));
    }

    /**
     * Explains and requests notification permission at the first long
     * job (never at app launch), then runs {@code action} regardless:
     * work continues even when notifications are refused.
     */
    private void withNotificationPermission(final Runnable action) {
        if (Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED
                || prefs.notificationAsked()) {
            action.run();
            return;
        }
        dialogBuilder()
                .setTitle(tr("إشعارات التقدم والاكتمال"))
                .setMessage(tr("يعمل التنزيل والمعالجة في الخلفية حتى لو غادرت التطبيق أو أطفأت الشاشة. اسمح بالإشعارات لتصلك نسبة التقدم وتنبيه عند الاكتمال، ويمكنك حذف الإشعار في أي وقت."))
                .setPositiveButton(tr("السماح بالإشعارات"),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                prefs.setNotificationAsked(true);
                                pendingAfterPermission = action;
                                requestPermissions(new String[]{
                                        Manifest.permission.POST_NOTIFICATIONS},
                                        REQ_NOTIFICATIONS);
                            }
                        })
                .setNegativeButton(tr("المتابعة دون إشعارات"),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                prefs.setNotificationAsked(true);
                                toast(tr("سيستمر العمل في الخلفية، لكن لن تظهر إشعارات التقدم والاكتمال."));
                                action.run();
                            }
                        })
                .setCancelable(false)
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_NOTIFICATIONS) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            toast(tr("سيستمر العمل في الخلفية، لكن لن تظهر إشعارات التقدم والاكتمال."));
        }
        Runnable action = pendingAfterPermission;
        pendingAfterPermission = null;
        if (action != null) action.run();
    }

    /** Submits a job to the foreground service after the permission step. */
    private void submitWork(final WorkService.Job job,
                            final Runnable afterSubmit) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        withNotificationPermission(new Runnable() {
            @Override public void run() {
                String error = WorkService.submit(
                        getApplicationContext(), job);
                if (error != null) {
                    toast(error);
                    refreshForWorkState();
                    return;
                }
                if (afterSubmit != null) afterSubmit.run();
            }
        });
    }

    // ------------------------------------------------------------- home
    private void showHome() {
        screen = Screen.HOME;
        stopPlayer();
        leavePrepare();
        LinearLayout content = column();

        LinearLayout header = row();
        header.addView(text(Strings.t("عزل الصوت"), 34, cText, true), weightLp());
        Button settings = plainButton(Strings.t("الإعدادات"), cAccent);
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSettings(); }
        });
        header.addView(settings);
        content.addView(header);
        content.addView(text(Strings.t("افصل صوت المغني عن الموسيقى، أو استخرج صوت أي فيديو، كل ذلك على هاتفك نفسه."),
                15, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));

        homeWorkStrip = null;
        WorkService.Job runningJob = WorkService.currentJob();
        if (runningJob != null && runningJob.state.isRunning()) {
            homeWorkStrip = text("", 14, cAccent, true);
            homeWorkStrip.setBackground(cardBackground());
            homeWorkStrip.setPadding(dp(14), dp(10), dp(14), dp(10));
            homeWorkStrip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (isProcessingJobRunning()) {
                        showProcessingForCurrentJob();
                    } else if (screen == Screen.HOME
                            && WorkService.currentJob() != null
                            && (WorkService.currentJob().kind
                                    == WorkState.Kind.DOWNLOAD
                            || WorkService.currentJob().kind
                                    == WorkState.Kind.MODEL_FILE)) {
                        showSettings();
                    } else {
                        showSettings();
                    }
                }
            });
            content.addView(homeWorkStrip, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 16));
            refreshHomeWorkStrip(runningJob);
        } else if (!modelVerified) {
            // Thin model strip only when the model is not ready; once it
            // is downloaded, model management lives in Settings.
            String label;
            if (modelChecking) {
                label = Strings.t("جارٍ التحقق من نموذج العزل…");
            } else {
                label = Strings.t("نموذج العزل غير منزّل بعد — اضغط هنا لتنزيله أو استيراده");
            }
            TextView strip = text(label, 14, cAccent, true);
            strip.setBackground(cardBackground());
            strip.setPadding(dp(14), dp(10), dp(14), dp(10));
            strip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showSettings(); }
            });
            content.addView(strip, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 16));
        }

        if (pendingUri != null) {
            LinearLayout pendingCard = card();
            pendingCard.addView(text(Strings.t("ملف في الانتظار"), 13, cSecondary, false));
            TextView name = text(pendingName, 17, cText, true);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pendingCard.addView(name, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            Button resume = plainButton(Strings.t("المتابعة من حيث توقفت") + " " + forwardChevron(), cAccent);
            resume.setTypeface(Typeface.DEFAULT_BOLD);
            resume.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showPrepare(); }
            });
            pendingCard.addView(resume, lpMargins(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 6));
            content.addView(pendingCard, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 16));
        }

        Button separate = primaryButton(Strings.t("عزل الصوت عن الموسيقى"));
        separate.setTextSize(18);
        separate.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFile(Mode.SEPARATE); }
        });
        content.addView(separate, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 20));
        content.addView(text(Strings.t("اختر أغنية أو مقطع فيديو لتحصل على الصوت وحده والموسيقى وحدها."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        Button batch = plainButton(
                Strings.t("عزل عدة ملفات دفعة واحدة") + " "
                        + forwardChevron(), cAccent);
        batch.setTypeface(Typeface.DEFAULT_BOLD);
        batch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickBatchFiles(); }
        });
        content.addView(batch, lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));

        LinearLayout extractCard = card();
        LinearLayout extractRow = row();
        LinearLayout extractTexts = column();
        extractTexts.addView(text(Strings.t("استخراج الصوت من فيديو"), 17, cText, true));
        extractTexts.addView(text(Strings.t("يستخرج الصوت كاملًا ويحفظه في مجلد التنزيلات، ويمكن عزله بعد ذلك بضغطة واحدة."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        extractRow.addView(extractTexts, weightLp());
        extractRow.addView(text(forwardChevron(), 22, cSecondary, false));
        extractCard.addView(extractRow);
        extractCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFile(Mode.EXTRACT); }
        });
        content.addView(extractCard, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16));

        LinearLayout lyricsCard = card();
        LinearLayout lyricsRow = row();
        LinearLayout lyricsTexts = column();
        lyricsTexts.addView(text(Strings.t("الكلمات"), 17, cText, true));
        lyricsTexts.addView(text(Strings.t("ضع فيديو أو أغنية، وتظهر الكلمات أسفله متزامنة بالعربية أو الإنجليزية، دون اتصال بالإنترنت."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        lyricsRow.addView(lyricsTexts, weightLp());
        lyricsRow.addView(text(forwardChevron(), 22, cSecondary, false));
        lyricsCard.addView(lyricsRow);
        lyricsCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showLyricsHome(); }
        });
        content.addView(lyricsCard, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));

        addRecent(content);
        setContent(content);
    }

    private void addRecent(LinearLayout content) {
        final List<Object[]> entries = new ArrayList<Object[]>();
        for (ResultStore.Item item : resultStore.list()) {
            entries.add(new Object[]{item.createdAt, item});
        }
        for (ExtractStore.Item item : extractStore.list()) {
            entries.add(new Object[]{item.createdAt, item});
        }
        for (LyricsStore.Item item : lyricsStore.list()) {
            entries.add(new Object[]{item.createdAt, item});
        }
        if (entries.isEmpty()) return;
        Collections.sort(entries, new Comparator<Object[]>() {
            @Override public int compare(Object[] a, Object[] b) {
                return Long.compare((Long) b[0], (Long) a[0]);
            }
        });
        LinearLayout recentHeader = row();
        recentHeader.addView(text(Strings.t("أحدث العناصر"), 20, cText, true),
                weightLp());
        Button openDownloads = plainButton(
                Strings.t("فتح مجلد التنزيلات"), cAccent);
        openDownloads.setTextSize(14);
        openDownloads.setTypeface(Typeface.DEFAULT_BOLD);
        openDownloads.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openDownloadsFolder(); }
        });
        recentHeader.addView(openDownloads);
        content.addView(recentHeader, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        final java.util.Set<String> downloadsNames =
                DownloadsSaver.existingNames(this);
        LinearLayout listCard = column();
        listCard.setBackground(cardBackground());
        for (int i = 0; i < entries.size(); i++) {
            final Object entry = entries.get(i)[1];
            final boolean isResult = entry instanceof ResultStore.Item;
            final boolean isLyrics = entry instanceof LyricsStore.Item;
            String name = isResult ? ((ResultStore.Item) entry).name
                    : isLyrics ? ((LyricsStore.Item) entry).name
                    : ((ExtractStore.Item) entry).name;
            long createdAt = isResult ? ((ResultStore.Item) entry).createdAt
                    : isLyrics ? ((LyricsStore.Item) entry).createdAt
                    : ((ExtractStore.Item) entry).createdAt;
            long durationMs = isResult ? ((ResultStore.Item) entry).durationMs
                    : isLyrics ? ((LyricsStore.Item) entry).durationMs
                    : ((ExtractStore.Item) entry).durationMs;
            long size = isResult ? ((ResultStore.Item) entry).sizeBytes()
                    : isLyrics ? ((LyricsStore.Item) entry).sizeBytes()
                    : ((ExtractStore.Item) entry).sizeBytes();

            LinearLayout itemRow = row();
            itemRow.setPadding(dp(16), dp(12), dp(8), dp(12));
            LinearLayout texts = column();
            String shownName = isResult ? Names.baseName(name)
                    : isLyrics ? tr("كلمات") + " - " + Names.baseName(name)
                    : tr("صوت مستخرج") + " - " + Names.baseName(name);
            TextView nameView = text(shownName, 16, cText, false);
            nameView.setMaxLines(1);
            nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(nameView);
            String sub = (isResult ? Strings.t("فصل الصوت")
                    : isLyrics ? Strings.t("الكلمات")
                    : Strings.t("صوت مستخرج")) + "  •  "
                    + new SimpleDateFormat(
                            Strings.isEnglish() ? "d MMM, h:mm a" : "d MMM، h:mm a",
                            new Locale(Strings.language()))
                            .format(new Date(createdAt));
            if (durationMs > 0) sub += "  •  " + formatTime(durationMs);
            sub += "  •  " + formatSize(size);
            texts.addView(text(sub, 13, cSecondary, false));
            String savedState;
            boolean anySaved;
            if (isLyrics) {
                LyricsStore.Item lyrics = (LyricsStore.Item) entry;
                anySaved = !lyrics.lines.isEmpty();
                savedState = lyrics.lines.size() + " "
                        + Strings.t("سطر كلمات");
            } else if (isResult) {
                ResultStore.Item result = (ResultStore.Item) entry;
                String base = Names.baseName(name);
                boolean vocalSaved = SavePlan.isSaved(downloadsNames,
                        result.savedVocalPath,
                        "صوت" + " - " + base, "Vocals - " + base,
                        base + " - " + "صوت", base + " - vocals");
                boolean instrSaved = SavePlan.isSaved(downloadsNames,
                        result.savedInstrPath,
                        "موسيقى" + " - " + base, "Instrumental - " + base,
                        base + " - " + "موسيقى", base + " - instrumental");
                anySaved = vocalSaved || instrSaved;
                savedState = vocalSaved && instrSaved
                        ? Strings.t("محفوظة في مجلد التنزيلات")
                        : vocalSaved
                        ? Strings.t("حُفظ الصوت في مجلد التنزيلات")
                                + "  •  "
                                + Strings.t("لم تُحفظ الموسيقى في مجلد التنزيلات بعد")
                        : instrSaved
                        ? Strings.t("لم يُحفظ الصوت في مجلد التنزيلات بعد")
                                + "  •  "
                                + Strings.t("حُفظت الموسيقى في مجلد التنزيلات")
                        : Strings.t("غير محفوظة في مجلد التنزيلات");
            } else {
                ExtractStore.Item extract = (ExtractStore.Item) entry;
                String base = Names.baseName(name);
                anySaved = SavePlan.isSaved(downloadsNames,
                        extract.savedPath,
                        "صوت مستخرج" + " - " + base,
                        "Extracted audio - " + base,
                        base + " - " + "صوت مستخرج",
                        base + " - extracted-audio");
                savedState = anySaved
                        ? Strings.t("محفوظة في مجلد التنزيلات")
                        : Strings.t("غير محفوظة في مجلد التنزيلات");
            }
            texts.addView(text(savedState, 13,
                    anySaved ? cSuccess : cSecondary, false));
            itemRow.addView(texts, weightLp());
            Button delete = plainButton(Strings.t("حذف"), cDanger);
            delete.setTextSize(14);
            delete.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    confirmDeleteRecent(entry);
                }
            });
            itemRow.addView(delete);
            itemRow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (entry instanceof ResultStore.Item) {
                        showResult((ResultStore.Item) entry);
                    } else if (entry instanceof LyricsStore.Item) {
                        showLyricsPlayer((LyricsStore.Item) entry);
                    } else {
                        showExtractResult((ExtractStore.Item) entry, null);
                    }
                }
            });
            listCard.addView(itemRow);
            if (i < entries.size() - 1) listCard.addView(separator());
        }
        content.addView(listCard, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
    }

    /** Opens Download/عزل الصوت/ in the system file manager. */
    private void openDownloadsFolder() {
        try {
            Uri doc = Uri.parse("content://com.android.externalstorage"
                    + ".documents/document/" + Uri.encode(
                    "primary:Download/" + DownloadsSaver.FOLDER));
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(doc, "vnd.android.document/directory");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
            return;
        } catch (Exception ignored) {
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW,
                    android.provider.MediaStore.Downloads
                            .EXTERNAL_CONTENT_URI);
            startActivity(intent);
        } catch (Exception e) {
            toast(Strings.t("تعذّر فتح مجلد التنزيلات. تجده في ") + "Download/" + DownloadsSaver.FOLDER + "/");
        }
    }

    private void confirmDeleteRecent(final Object entry) {
        boolean isResult = entry instanceof ResultStore.Item;
        boolean isLyrics = entry instanceof LyricsStore.Item;
        String name = isResult ? ((ResultStore.Item) entry).name
                : isLyrics ? ((LyricsStore.Item) entry).name
                : ((ExtractStore.Item) entry).name;
        dialogBuilder()
                .setTitle(Strings.t("حذف؟"))
                .setMessage(isResult
                        ? Strings.t("سيُحذف الصوت والموسيقى الخاصان بـ«") + Names.baseName(name) + Strings.t("» من التطبيق نهائيًا.")
                        : isLyrics
                        ? Strings.t("ستُحذف كلمات «") + Names.baseName(name)
                                + Strings.t("» من التطبيق نهائيًا.")
                        : Strings.t("سيُحذف الصوت المستخرج الخاص بـ«") + Names.baseName(name)
                                + Strings.t("» من التطبيق. ستبقى النسخة الموجودة في مجلد التنزيلات كما هي."))
                .setPositiveButton(Strings.t("حذف"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (entry instanceof ResultStore.Item) {
                            resultStore.delete((ResultStore.Item) entry);
                        } else if (entry instanceof LyricsStore.Item) {
                            lyricsStore.delete((LyricsStore.Item) entry);
                        } else {
                            extractStore.delete((ExtractStore.Item) entry);
                        }
                        showHome();
                    }
                })
                .setNegativeButton(Strings.t("إلغاء"), null)
                .show();
    }

    // ------------------------------------------------------------- picking
    private void pickFile(Mode mode) {
        pendingMode = mode;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        if (mode == Mode.EXTRACT) {
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "video/*", "application/x-matroska", "application/ogg"});
        } else {
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "audio/*", "video/*", "application/ogg",
                    "application/x-matroska"});
        }
        try {
            startActivityForResult(intent,
                    mode == Mode.EXTRACT ? REQ_PICK_EXTRACT : REQ_PICK_SEPARATE);
        } catch (Exception e) {
            toast(Strings.t("لم يتم العثور على تطبيق ملفات لفتح المنتقي."));
        }
    }

    /** Keeps read access to a picked source for later video export. */
    private void takePersistable(Uri uri) {
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // Some providers do not offer persistable grants; video
            // export then asks the user to pick the file again.
        }
    }

    private void pickBatchFiles() {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        if (!modelVerified) {
            toast(tr("جهّز نموذج العزل من الإعدادات أولًا."));
            showSettings();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "audio/*", "video/*", "application/ogg",
                "application/x-matroska"});
        try {
            startActivityForResult(intent, REQ_PICK_BATCH);
        } catch (Exception e) {
            toast(Strings.t("لم يتم العثور على تطبيق ملفات لفتح المنتقي."));
        }
    }

    private void pickLyricsFile() {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "audio/*", "video/*", "application/ogg",
                "application/x-matroska"});
        try {
            startActivityForResult(intent, REQ_PICK_LYRICS);
        } catch (Exception e) {
            toast(Strings.t("لم يتم العثور على تطبيق ملفات لفتح المنتقي."));
        }
    }

    private boolean handleShareIntent(Intent intent) {
        if (intent == null) return false;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) {
                pendingUri = uri;
                pendingName = displayName(uri);
                pendingMode = Mode.SEPARATE;
                pendingProbe = null;
                resetSelection();
                return true;
            }
        }
        return false;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SAVE_SAF) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null
                    && safSource != null) {
                copyToUri(safSource, data.getData());
            }
            safSource = null;
            launchNextSaf();
            return;
        }
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK_BATCH) {
            List<Uri> uris = new ArrayList<Uri>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    Uri u = data.getClipData().getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) startBatch(uris);
            return;
        }
        if (requestCode == REQ_PICK_LYRICS) {
            Uri uri = data.getData();
            if (uri == null) return;
            takePersistable(uri);
            startLyrics(uri, displayName(uri), uri, null);
            return;
        }
        if (requestCode == REQ_RELINK_VIDEO) {
            Uri uri = data.getData();
            if (uri != null && relinkItem != null) {
                takePersistable(uri);
                relinkResultVideo(relinkItem, uri);
            }
            relinkItem = null;
            return;
        }
        if (requestCode == REQ_IMPORT_LYRICS_MODEL) {
            Uri uri = data.getData();
            if (uri != null) startImportLyricsModel(uri);
            return;
        }
        if (requestCode == REQ_PICK_SEPARATE || requestCode == REQ_PICK_EXTRACT) {
            Uri uri = data.getData();
            if (uri == null) return;
            takePersistable(uri);
            pendingUri = uri;
            pendingName = displayName(uri);
            pendingMode = requestCode == REQ_PICK_EXTRACT
                    ? Mode.EXTRACT : Mode.SEPARATE;
            pendingProbe = null;
            resetSelection();
            showPrepare();
        } else if (requestCode == REQ_IMPORT_MODEL) {
            Uri uri = data.getData();
            if (uri != null) startImportModel(uri);
        }
    }

    private void copyToUri(final File source, final Uri dest) {
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                InputStream in = null;
                OutputStream out = null;
                try {
                    in = new FileInputStream(source);
                    out = getContentResolver().openOutputStream(dest);
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                    ok = true;
                } catch (IOException ignored) {
                } finally {
                    try { if (in != null) in.close(); } catch (IOException ignored) {}
                    try { if (out != null) out.close(); } catch (IOException ignored) {}
                }
                final boolean success = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        toast(success ? Strings.t("تم الحفظ") : Strings.t("تعذّر الحفظ. حاول في مكان آخر."));
                    }
                });
            }
        }, "save-copy").start();
    }

    /** SAF fallback (Android 9 and older): one picker per queued file. */
    private void launchNextSaf() {
        if (safQueue.isEmpty()) return;
        Object[] next = safQueue.poll();
        safSource = (File) next[0];
        String name = (String) next[1];
        String mime = (String) next[2];
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime);
        intent.putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(intent, REQ_SAVE_SAF);
        } catch (Exception e) {
            toast(Strings.t("تعذّر فتح منتقي الحفظ."));
            safQueue.clear();
        }
    }

    private void queueSafSave(File source, String name, String mime) {
        safQueue.add(new Object[]{source, name, mime});
        if (safSource == null) launchNextSaf();
    }

    // ------------------------------------------------------------- prepare
    /** New pending file: forget any previous trim selection. */
    private void resetSelection() {
        selection = null;
        selectionUri = null;
        leavePrepare();
    }

    /** Releases preview player + timeline media (selection is kept). */
    private void leavePrepare() {
        timelineMediaGen++;
        ui.removeCallbacks(previewTicker);
        releasePreviewPlayer();
        if (thumbBitmaps != null) {
            for (Bitmap b : thumbBitmaps) {
                if (b != null && !b.isRecycled()) b.recycle();
            }
            thumbBitmaps = null;
        }
        wavePeaks = null;
        timelineMediaUri = null;
        previewSurface = null;
        wavePreview = null;
        timeline = null;
        trimTimesLabel = null;
        previewTimeLabel = null;
        prepareSummary = null;
        prepareStartButton = null;
        previewPlayButton = null;
        modeSegmentBox = null;
        modelWarnCard = null;
    }

    private void releasePreviewPlayer() {
        previewPlaying = false;
        previewReady = false;
        if (previewPlayer != null) {
            try { previewPlayer.stop(); } catch (Exception ignored) {}
            previewPlayer.release();
            previewPlayer = null;
        }
    }

    private void pausePreview() {
        if (previewPlayer != null && previewPlaying) {
            try { previewPlayer.pause(); } catch (Exception ignored) {}
        }
        previewPlaying = false;
        ui.removeCallbacks(previewTicker);
        if (previewPlayButton != null) previewPlayButton.setText(Strings.t("تشغيل المحدد"));
    }

    private void ensureSelection() {
        long duration = pendingProbe != null ? pendingProbe.durationMs : 0;
        if (selection == null || selectionUri == null
                || !selectionUri.equals(pendingUri)) {
            selection = new TrimSelection(duration);
            selectionUri = pendingUri;
        } else if (selection.durationMs() <= 0 && duration > 0) {
            selection.setDuration(duration);
        }
    }

    private void showPrepare() {
        if (pendingUri == null) {
            showHome();
            return;
        }
        screen = Screen.PREPARE;
        stopPlayer();
        ui.removeCallbacks(previewTicker);
        releasePreviewPlayer();
        ensureSelection();
        boolean hasVideo = pendingProbe != null && pendingProbe.hasVideo;

        LinearLayout content = headerWithBack(Strings.t("الرئيسية"), Strings.t("تجهيز الملف"));
        TextView name = text(pendingName, 16, cText, true);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        content.addView(name, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        String info;
        if (probeLoading) {
            info = Strings.t("جارٍ قراءة معلومات الملف…");
        } else if (pendingProbe != null) {
            info = (hasVideo ? Strings.t("فيديو") : Strings.t("ملف صوت"))
                    + "  •  " + codecLabel(pendingProbe.audioMime);
            if (pendingProbe.durationMs > 0) {
                info += Strings.t("  •  المدة ") + formatTime(pendingProbe.durationMs);
            }
        } else {
            info = "…";
        }
        content.addView(text(info, 13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));

        // 1) Preview: video surface or big waveform.
        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        previewBox.setBackground(rounded(Color.BLACK, 16));
        if (hasVideo) {
            previewSurface = new SurfaceView(this);
            previewBox.addView(previewSurface, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            wavePreview = null;
        } else {
            wavePreview = new WavePreviewView(this);
            wavePreview.setColors(cAccent, cSecondary,
                    isNight() ? Color.parseColor("#1C1C1E")
                            : Color.parseColor("#E9E9EA"));
            previewBox.addView(wavePreview, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            previewSurface = null;
        }
        int previewHeight = dp(190);
        if (hasVideo && pendingProbe.videoWidth > 0
                && pendingProbe.videoHeight > 0) {
            int vw = pendingProbe.videoWidth;
            int vh = pendingProbe.videoHeight;
            if (pendingProbe.videoRotation == 90
                    || pendingProbe.videoRotation == 270) {
                int t = vw; vw = vh; vh = t;
            }
            int screenW = getResources().getDisplayMetrics().widthPixels
                    - dp(40);
            previewHeight = Math.max(dp(170),
                    Math.min(dp(420), screenW * vh / Math.max(1, vw)));
        }
        content.addView(previewBox, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT, previewHeight, 14));

        // Play-selected row + times (display only).
        LinearLayout playRow = row();
        previewPlayButton = plainButton(Strings.t("تشغيل المحدد"), cAccent);
        previewPlayButton.setTypeface(Typeface.DEFAULT_BOLD);
        previewPlayButton.setTextSize(16);
        previewPlayButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePreview(); }
        });
        playRow.addView(previewPlayButton);
        previewTimeLabel = text("0:00", 14, cSecondary, false);
        previewTimeLabel.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        playRow.addView(previewTimeLabel, weightLp());
        Button reset = plainButton(Strings.t("الملف كاملًا"), cAccent);
        reset.setTextSize(14);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pausePreview();
                selection.resetToFull();
                seekPreview(selection.startMs(), true);
                refreshTrimUi();
            }
        });
        playRow.addView(reset);
        content.addView(playRow, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));

        // 2) Visual trim timeline (filmstrip / waveform + handles).
        timeline = new TrimTimelineView(this);
        timeline.setColors(cAccent,
                isNight() ? Color.parseColor("#2C2C2E")
                        : Color.parseColor("#D9D9DE"),
                cSecondary);
        timeline.setSelection(selection);
        timeline.setListener(new TrimTimelineView.Listener() {
            @Override public void onScrub(long positionMs) {
                pausePreview();
                seekPreview(positionMs, false);
                refreshTrimUi();
            }
            @Override public void onScrubEnd(long positionMs) {
                seekPreview(positionMs, true);
                refreshTrimUi();
            }
        });
        content.addView(timeline, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(76), 4));
        trimTimesLabel = text("", 14, cText, true);
        trimTimesLabel.setGravity(Gravity.CENTER);
        content.addView(trimTimesLabel, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        content.addView(text(Strings.t("اسحب المقبضين لقص المقطع، واسحب المؤشر أو انقر الشريط للمعاينة."),
                12, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));

        // 3) Operation switch (changeable without re-picking the file).
        modeSegmentBox = column();
        content.addView(modeSegmentBox, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16));

        // 4) Summary line + model warning (separation only).
        prepareSummary = text("", 13, cSecondary, false);
        content.addView(prepareSummary, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));
        modelWarnCard = card();
        modelWarnCard.addView(text(Strings.t("نموذج العزل غير جاهز بعد"), 16, cText, true));
        modelWarnCard.addView(text(Strings.t("نزّله مرة واحدة أو استورده من ملف، وبعد ذلك يعمل العزل دون اتصال بالإنترنت."),
                14, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        Button openSettings = plainButton(Strings.t("فتح الإعدادات") + " " + forwardChevron(), cAccent);
        openSettings.setTypeface(Typeface.DEFAULT_BOLD);
        openSettings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSettings(); }
        });
        modelWarnCard.addView(openSettings, lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        content.addView(modelWarnCard, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));

        // 5) One big start button, label follows the operation.
        prepareStartButton = primaryButton("");
        prepareStartButton.setTextSize(18);
        prepareStartButton.setEnabled(!probeLoading);
        if (probeLoading) prepareStartButton.setAlpha(0.5f);
        prepareStartButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startFromPrepare(); }
        });
        content.addView(prepareStartButton, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 20));

        setContent(content);
        refreshModeUi();
        refreshTrimUi();
        if (pendingProbe == null && !probeLoading) {
            probePending();
        } else if (pendingProbe != null) {
            setupPreviewPlayer();
            loadTimelineMedia();
        }
    }

    /** Operation switch + start label + summary + warning visibility. */
    private void refreshModeUi() {
        if (modeSegmentBox == null) return;
        modeSegmentBox.removeAllViews();
        modeSegmentBox.addView(segmented(
                new String[]{Strings.t("عزل الصوت والموسيقى"), Strings.t("استخراج الصوت فقط")},
                pendingMode == Mode.EXTRACT ? 1 : 0,
                new SegmentPick() {
                    @Override public void onPick(int index) {
                        pendingMode = index == 1 ? Mode.EXTRACT : Mode.SEPARATE;
                        refreshModeUi();
                    }
                }));
        boolean extract = pendingMode == Mode.EXTRACT;
        if (prepareStartButton != null) {
            prepareStartButton.setText(extract
                    ? Strings.t("استخراج وحفظ") : Strings.t("ابدأ العزل"));
        }
        if (modelWarnCard != null) {
            modelWarnCard.setVisibility(!extract && !modelVerified
                    && !modelChecking ? View.VISIBLE : View.GONE);
        }
        refreshSummary();
    }

    private void refreshSummary() {
        if (prepareSummary == null || selection == null) return;
        String selected = selection.durationMs() > 0
                ? Strings.t("المحدد ") + formatTime(selection.lengthMs())
                : Strings.t("الملف كاملًا");
        if (pendingMode == Mode.EXTRACT) {
            String note = selected + Strings.t("  •  سيُحفظ ") + formatSummary()
                    + Strings.t(" في Download/") + DownloadsSaver.FOLDER + "/";
            if (pendingProbe != null && selection.isFull()
                    && AudioDecoder.canRemux(pendingProbe.audioMime,
                            chosenFormat().id)) {
                note += Strings.t("\nوسيُنسخ الصوت الأصلي دون إعادة ترميز");
            }
            prepareSummary.setText(note);
        } else {
            prepareSummary.setText(selected + Strings.t("  •  جودة ")
                    + (prefs.fastMode() ? Strings.t("سريعة") : Strings.t("عالية"))
                    + Strings.t("  •  حفظ ") + formatSummary() + Strings.t("  (من الإعدادات)"));
        }
    }

    private void refreshTrimUi() {
        if (selection == null) return;
        if (trimTimesLabel != null) {
            trimTimesLabel.setText(selection.durationMs() > 0
                    ? Strings.t("من ") + formatTime(selection.startMs())
                            + Strings.t("  إلى ") + formatTime(selection.endMs())
                            + Strings.t("  •  المدة ") + formatTime(selection.lengthMs())
                    : Strings.t("الملف كاملًا"));
        }
        if (previewTimeLabel != null) {
            previewTimeLabel.setText(formatTime(selection.playheadMs())
                    + " / " + formatTime(selection.durationMs()));
        }
        if (timeline != null) timeline.refresh();
        if (wavePreview != null) {
            wavePreview.setProgress(selection.fractionOf(selection.playheadMs()));
        }
        refreshSummary();
    }

    // ------------------------------------------------- prepare preview
    private void setupPreviewPlayer() {
        releasePreviewPlayer();
        if (pendingUri == null) return;
        final MediaPlayer mp = new MediaPlayer();
        previewPlayer = mp;
        try {
            mp.setDataSource(this, pendingUri);
        } catch (Exception e) {
            releasePreviewPlayer();
            return;
        }
        if (previewSurface != null) {
            SurfaceHolder holder = previewSurface.getHolder();
            if (holder.getSurface() != null && holder.getSurface().isValid()) {
                mp.setDisplay(holder);
            }
            holder.addCallback(new SurfaceHolder.Callback() {
                @Override public void surfaceCreated(SurfaceHolder h) {
                    if (previewPlayer == mp) mp.setDisplay(h);
                }
                @Override public void surfaceChanged(SurfaceHolder h,
                        int format, int width, int height) {}
                @Override public void surfaceDestroyed(SurfaceHolder h) {
                    if (previewPlayer == mp) {
                        pausePreview();
                        mp.setDisplay(null);
                    }
                }
            });
        }
        mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(MediaPlayer player) {
                if (previewPlayer != mp) return;
                previewReady = true;
                if (selection != null && selection.durationMs() <= 0
                        && player.getDuration() > 0) {
                    selection.setDuration(player.getDuration());
                    if (timeline != null) timeline.setSelection(selection);
                    loadTimelineMedia();
                }
                seekPreview(selection != null ? selection.playheadMs() : 0, true);
                refreshTrimUi();
            }
        });
        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override public void onCompletion(MediaPlayer player) {
                finishPreviewPlayback();
            }
        });
        mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override public boolean onError(MediaPlayer player, int what, int extra) {
                if (previewPlayer == mp) {
                    previewReady = false;
                    previewPlaying = false;
                }
                return true;
            }
        });
        try {
            mp.prepareAsync();
        } catch (Exception e) {
            releasePreviewPlayer();
        }
    }

    private void seekPreview(long positionMs, boolean force) {
        if (!previewReady || previewPlayer == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastPreviewSeekAt < 120) return;
        lastPreviewSeekAt = now;
        try {
            previewPlayer.seekTo((int) Math.max(0, positionMs),
                    MediaPlayer.SEEK_CLOSEST);
        } catch (Exception ignored) {}
    }

    private void togglePreview() {
        if (!previewReady || previewPlayer == null || selection == null) {
            toast(Strings.t("المعاينة قيد التجهيز، انتظر لحظة."));
            return;
        }
        stopPlayer();
        if (previewPlaying) {
            pausePreview();
            return;
        }
        if (selection.playheadMs() < selection.startMs()
                || selection.playheadMs() >= selection.endMs()) {
            selection.movePlayhead(selection.startMs());
            seekPreview(selection.startMs(), true);
        }
        try {
            previewPlayer.start();
        } catch (Exception e) {
            toast(Strings.t("تعذّرت المعاينة لهذا الملف"));
            return;
        }
        previewPlaying = true;
        if (previewPlayButton != null) previewPlayButton.setText(Strings.t("إيقاف"));
        ui.removeCallbacks(previewTicker);
        ui.postDelayed(previewTicker, 100);
        refreshTrimUi();
    }

    private void tickPreview() {
        if (!previewPlaying || previewPlayer == null || selection == null) {
            return;
        }
        int pos;
        try {
            pos = previewPlayer.getCurrentPosition();
        } catch (Exception e) {
            pausePreview();
            return;
        }
        if (selection.durationMs() > 0 && pos >= selection.endMs()) {
            finishPreviewPlayback();
            return;
        }
        selection.movePlayhead(pos);
        refreshTrimUi();
        ui.postDelayed(previewTicker, 100);
    }

    /** Reached the selection end: stop and rewind to its start. */
    private void finishPreviewPlayback() {
        pausePreview();
        if (selection != null) {
            selection.movePlayhead(selection.startMs());
            seekPreview(selection.startMs(), true);
        }
        refreshTrimUi();
    }

    /** Filmstrip thumbnails (video) or waveform peaks (audio), off-thread. */
    private void loadTimelineMedia() {
        if (pendingUri == null || pendingProbe == null
                || pendingProbe.durationMs <= 0) {
            return;
        }
        if (pendingUri.equals(timelineMediaUri)
                && (thumbBitmaps != null || wavePeaks != null)) {
            applyTimelineMedia();
            return;
        }
        final int gen = ++timelineMediaGen;
        final Uri uri = pendingUri;
        final boolean hasVideo = pendingProbe.hasVideo;
        final long durationMs = pendingProbe.durationMs;
        new Thread(new Runnable() {
            @Override public void run() {
                if (hasVideo) {
                    final List<Bitmap> frames = loadThumbnails(uri, durationMs, gen);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (gen != timelineMediaGen) {
                                recycleAll(frames);
                                return;
                            }
                            if (thumbBitmaps != null) recycleAll(thumbBitmaps);
                            thumbBitmaps = frames;
                            timelineMediaUri = uri;
                            applyTimelineMedia();
                        }
                    });
                } else {
                    float[] peaks = null;
                    try {
                        peaks = AudioDecoder.computePeaks(
                                MainActivity.this, uri, 160, durationMs,
                                new AudioDecoder.Progress() {
                                    @Override public void onProgress(float f) {}
                                    @Override public boolean isCancelled() {
                                        return gen != timelineMediaGen;
                                    }
                                });
                    } catch (IOException ignored) {
                        peaks = null;
                    }
                    final float[] donePeaks = peaks;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (gen != timelineMediaGen) return;
                            wavePeaks = donePeaks;
                            timelineMediaUri = uri;
                            applyTimelineMedia();
                        }
                    });
                }
            }
        }, "timeline-media").start();
    }

    private void applyTimelineMedia() {
        if (timeline != null) {
            timeline.setThumbnails(thumbBitmaps);
            timeline.setPeaks(wavePeaks);
        }
        if (wavePreview != null) wavePreview.setPeaks(wavePeaks);
    }

    private static void recycleAll(List<Bitmap> bitmaps) {
        if (bitmaps == null) return;
        for (Bitmap b : bitmaps) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    private List<Bitmap> loadThumbnails(Uri uri, long durationMs, int gen) {
        List<Bitmap> frames = new ArrayList<Bitmap>();
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(this, uri);
            long[] times = TrimSelection.thumbTimesMs(durationMs, 12);
            for (long t : times) {
                if (gen != timelineMediaGen) {
                    recycleAll(frames);
                    return new ArrayList<Bitmap>();
                }
                Bitmap frame = null;
                try {
                    frame = retriever.getFrameAtTime(t * 1000,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                } catch (RuntimeException ignored) {}
                if (frame != null) {
                    int targetH = dp(120);
                    if (frame.getHeight() > targetH) {
                        int targetW = Math.max(1,
                                frame.getWidth() * targetH / frame.getHeight());
                        Bitmap scaled = Bitmap.createScaledBitmap(
                                frame, targetW, targetH, true);
                        if (scaled != frame) frame.recycle();
                        frame = scaled;
                    }
                }
                frames.add(frame);
            }
        } catch (RuntimeException ignored) {
            // Timeline keeps its plain track; trimming still works.
        } finally {
            try { retriever.release(); } catch (Exception ignored) {}
        }
        return frames;
    }

    private void probePending() {
        probeLoading = true;
        final Uri uri = pendingUri;
        new Thread(new Runnable() {
            @Override public void run() {
                AudioDecoder.Probe probe = null;
                String error = null;
                try {
                    probe = AudioDecoder.probe(MainActivity.this, uri);
                } catch (IOException e) {
                    error = e.getMessage();
                }
                final AudioDecoder.Probe doneProbe = probe;
                final String doneError = error;
                ui.post(new Runnable() {
                    @Override public void run() {
                        probeLoading = false;
                        if (uri != pendingUri) return;
                        if (doneError != null) {
                            toast(doneError);
                            pendingUri = null;
                            pendingName = null;
                            showHome();
                            return;
                        }
                        pendingProbe = doneProbe;
                        if (screen == Screen.PREPARE) showPrepare();
                    }
                });
            }
        }, "probe").start();
    }

    private void startFromPrepare() {
        if (pendingUri == null || WorkService.isRunning()) return;
        ensureSelection();
        Trim.Range range = selection.toRange();
        if (pendingMode == Mode.SEPARATE && !modelVerified) {
            toast(tr("جهّز نموذج العزل من الإعدادات أولًا."));
            showSettings();
            return;
        }
        if (pendingMode == Mode.EXTRACT && DownloadsSaver.isSupported()) {
            // Ask about the save name/conflict before the background
            // job starts, since it saves automatically when done.
            final OutFormats.Format format = chosenFormat();
            String desired = Names.outputName(
                    pendingName != null ? pendingName : tr("ملف صوت"),
                    tr("صوت مستخرج"), format.ext);
            long durationMs = range.lengthMs();
            if (durationMs <= 0 && pendingProbe != null) {
                durationMs = pendingProbe.durationMs;
            }
            long wavBytes = Math.max(0, durationMs) * 176L;
            SaveItem saveItem = new SaveItem(
                    Strings.t("الصوت المستخرج"), desired,
                    format.ext.toUpperCase(Locale.US),
                    SavePlan.estimatedBytes(format.id, durationMs,
                            prefs.bitrateQuality(), wavBytes));
            final Trim.Range chosenRange = range;
            showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
                @Override public void onChoice(String[] names,
                                               SavePlan.Action[] actions) {
                    pausePreview();
                    leavePrepare();
                    startProcessing(chosenRange, names[0], actions[0]);
                }
            });
            return;
        }
        pausePreview();
        leavePrepare();
        startProcessing(range, null, null);
    }

    // ------------------------------------------------------------- processing
    private void showProcessingForCurrentJob() {
        WorkService.Job job = WorkService.currentJob();
        if (job == null) {
            showHome();
            return;
        }
        showProcessing(job.title, job.fileName);
        updateProcessingUi(job);
    }

    private void showProcessing(String title, String name) {
        screen = Screen.PROCESSING;
        LinearLayout content = column();
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(text(title, 28, cText, true), lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 48));
        procName = text(Names.baseName(name), 16, cSecondary, false);
        procName.setMaxLines(1);
        procName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        procName.setGravity(Gravity.CENTER);
        content.addView(procName, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        procPercent = text("0" + tr("٪"), 56, cAccent, true);
        procPercent.setGravity(Gravity.CENTER);
        content.addView(procPercent, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 28));
        procBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        procBar.setMax(1000);
        procBar.setProgressTintList(ColorStateList.valueOf(cAccent));
        content.addView(procBar, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        procStage = text(tr("جارٍ تجهيز الملف…"), 15, cSecondary, false);
        procStage.setGravity(Gravity.CENTER);
        content.addView(procStage, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        procDetail = text("", 14, cSecondary, false);
        procDetail.setGravity(Gravity.CENTER);
        content.addView(procDetail, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        content.addView(text(tr("يمكنك مغادرة التطبيق أو إطفاء الشاشة، وسيستمر العمل في الخلفية وتصلك إشعارات التقدم والاكتمال."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        WorkService.Job runningJob = WorkService.currentJob();
        if (runningJob != null
                && runningJob.kind == WorkState.Kind.LYRICS) {
            ProgressBar spinner = new ProgressBar(this);
            spinner.setIndeterminate(true);
            spinner.setIndeterminateTintList(
                    ColorStateList.valueOf(cAccent));
            content.addView(spinner, lpMargins(dp(36), dp(36), 18));
            TextView alive = text(tr("العمل مستمر. النموذج الأدق قد يأخذ وقتًا على الهاتف، وتُحفظ الكلمات بعد كل مقطع، فلا حاجة للبقاء في هذه الشاشة."),
                    14, cSecondary, false);
            alive.setGravity(Gravity.CENTER);
            content.addView(alive, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        }
        Button background = primaryButton(tr("العمل في الخلفية"));
        background.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showHome(); }
        });
        content.addView(background, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 20));
        Button cancel = plainButton(tr("إلغاء"), cDanger);
        cancel.setTextSize(17);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmCancelProcessing(); }
        });
        content.addView(cancel, lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        batchListBox = null;
        WorkService.Job job = WorkService.currentJob();
        if (job != null && job.kind == WorkState.Kind.BATCH
                && batchQueue != null) {
            batchListBox = column();
            content.addView(batchListBox, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 16));
            refreshBatchList();
        }
        setContent(content);
    }

    /** Rebuilds the batch queue rows (status per file, cancel). */
    private void refreshBatchList() {
        if (batchListBox == null || batchQueue == null
                || screen != Screen.PROCESSING) {
            return;
        }
        batchListBox.removeAllViews();
        List<BatchQueue.Item> items = batchQueue.items();
        for (final BatchQueue.Item item : items) {
            LinearLayout rowCard = row();
            rowCard.setBackground(cardBackground());
            rowCard.setPadding(dp(14), dp(10), dp(8), dp(10));
            LinearLayout texts = column();
            TextView name = text(Names.baseName(item.name), 15, cText,
                    item.status == BatchQueue.Status.RUNNING);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(name);
            String status;
            int color = cSecondary;
            switch (item.status) {
                case RUNNING:
                    status = tr("جارٍ العزل…") + " "
                            + Math.round(item.fraction * 100) + tr("٪");
                    color = cAccent;
                    break;
                case DONE:
                    status = tr("اكتمل");
                    color = cSuccess;
                    break;
                case FAILED:
                    status = tr("تعذّر") + (item.error != null
                            ? ": " + item.error : "");
                    color = cDanger;
                    break;
                case CANCELLED:
                    status = tr("أُلغي");
                    break;
                default:
                    status = tr("في الانتظار");
                    break;
            }
            texts.addView(text(status, 13, color, false));
            rowCard.addView(texts, weightLp());
            if (item.status == BatchQueue.Status.PENDING
                    || item.status == BatchQueue.Status.RUNNING) {
                Button cancelOne = plainButton(tr("إلغاء"), cDanger);
                cancelOne.setTextSize(14);
                cancelOne.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (item.status == BatchQueue.Status.PENDING) {
                            batchQueue.cancelPending(item);
                            refreshBatchList();
                        } else {
                            batchCancelCurrent = true;
                            Separator sep = activeSeparator;
                            if (sep != null) sep.cancel();
                        }
                    }
                });
                rowCard.addView(cancelOne);
            }
            batchListBox.addView(rowCard, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        }
    }

    /** Starts batch separation: one file at a time, in background. */
    private void startBatch(final List<Uri> uris) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final BatchQueue queue = new BatchQueue();
        final List<String> names = new ArrayList<String>();
        for (Uri uri : uris) {
            takePersistable(uri);
            String name = displayName(uri);
            names.add(name);
            queue.add(name);
        }
        batchQueue = queue;
        batchUris = new ArrayList<Uri>(uris);
        batchCancelCurrent = false;
        final Context appContext = getApplicationContext();
        final boolean fast = prefs.fastMode();
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.BATCH, tr("جارٍ عزل عدة ملفات"),
                names.isEmpty() ? "" : names.get(0),
                new WorkService.Body() {
            @Override public WorkService.Result run(
                    final WorkService.Progress progress) {
                if (!modelManager.verify()) {
                    modelVerified = false;
                    return WorkService.Result.error(tr("تعذّر العزل"),
                            tr("النموذج تالف أو ناقص. جهّزه من الإعدادات."))
                            .open("settings", null);
                }
                BatchQueue.Item item;
                while ((item = queue.next()) != null) {
                    final BatchQueue.Item current = item;
                    int index = queue.items().indexOf(current);
                    Uri uri = batchUris.get(index);
                    batchCancelCurrent = false;
                    try {
                        AudioDecoder.Probe probe =
                                AudioDecoder.probe(appContext, uri);
                        if (probe.durationMs > 20 * 60 * 1000L) {
                            throw new IOException(tr(
                                    "المقطع أطول من 20 دقيقة. قصّه من شاشة التجهيز وحاول من جديد."));
                        }
                        Trim.Range range = new Trim.Range();
                        range.startMs = 0;
                        range.endMs = probe.durationMs;
                        range.trimmed = false;
                        ResultStore.Item result = separateOne(appContext,
                                uri, current.name, range, probe, fast,
                                new WorkService.Progress() {
                            @Override public void report(float f,
                                                         String stage) {
                                queue.report(current, f);
                                progress.report(
                                        queue.overallFraction(), stage);
                                progress.reportDetail(
                                        tr("الملف ")
                                                + queue.currentIndex()
                                                + tr(" من ")
                                                + queue.size());
                            }
                            @Override public void reportDetail(
                                    String detail) {
                                progress.reportDetail(
                                        tr("الملف ")
                                                + queue.currentIndex()
                                                + tr(" من ") + queue.size()
                                                + "  •  " + detail);
                            }
                            @Override public boolean isCancelled() {
                                return progress.isCancelled()
                                        || batchCancelCurrent
                                        || queue.isCancelAllRequested();
                            }
                        });
                        queue.done(current, result.id);
                    } catch (IOException e) {
                        if (batchCancelCurrent
                                && !queue.isCancelAllRequested()
                                && !progress.isCancelled()) {
                            queue.cancelled(current);
                        } else if (progress.isCancelled()
                                || queue.isCancelAllRequested()) {
                            queue.cancelled(current);
                            queue.cancelAll();
                            break;
                        } else {
                            // Skip the failed file, keep going.
                            queue.failed(current, e.getMessage());
                        }
                    }
                    progress.report(queue.overallFraction(), null);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            refreshBatchList();
                        }
                    });
                }
                int done = queue.count(BatchQueue.Status.DONE);
                int failed = queue.count(BatchQueue.Status.FAILED);
                int cancelledCount =
                        queue.count(BatchQueue.Status.CANCELLED);
                StringBuilder message = new StringBuilder();
                message.append(tr("اكتمل عزل ")).append(done)
                        .append(tr(" من ")).append(queue.size())
                        .append(tr(" ملفًا."));
                if (failed > 0) {
                    message.append("\n").append(tr("تعذّر عزل "))
                            .append(failed).append(tr(" ملفًا:"));
                    for (BatchQueue.Item it : queue.items()) {
                        if (it.status == BatchQueue.Status.FAILED) {
                            message.append("\n• ")
                                    .append(Names.baseName(it.name));
                            if (it.error != null) {
                                message.append(": ").append(it.error);
                            }
                        }
                    }
                }
                if (cancelledCount > 0) {
                    message.append("\n").append(tr("أُلغي "))
                            .append(cancelledCount).append(tr(" ملفًا."));
                }
                if (done == 0 && cancelledCount == queue.size()) {
                    return WorkService.Result.cancelled(
                            tr("أُلغي العزل"), message.toString())
                            .open("home", null);
                }
                return WorkService.Result.done(
                        tr("اكتمل العزل الدفعي"), message.toString())
                        .open("home", null);
            }

            @Override public void onCancel() {
                queue.cancelAll();
                Separator sep = activeSeparator;
                if (sep != null) sep.cancel();
            }
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                showProcessingForCurrentJob();
            }
        });
    }

    private void updateProcessingUi(final WorkService.Job job) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (screen != Screen.PROCESSING) return;
                float fraction = job.state.fraction();
                int percent = Math.round(fraction * 100);
                if (procPercent != null) {
                    procPercent.setText(percent + tr("٪"));
                }
                if (procBar != null) {
                    procBar.setProgress(Math.round(fraction * 1000));
                }
                String stage = job.state.stage();
                if (procStage != null && stage != null && !stage.isEmpty()) {
                    procStage.setText(stage);
                }
                if (procDetail != null) {
                    procDetail.setText(WorkService.timingLine(
                            job.state, System.currentTimeMillis()));
                }
            }
        });
    }

    private void confirmCancelProcessing() {
        if (!isProcessingJobRunning()) {
            showHome();
            return;
        }
        dialogBuilder()
                .setTitle(tr("إلغاء العمل؟"))
                .setMessage(tr("سيتوقف العمل وسيُحذف ما أُنجز حتى الآن."))
                .setPositiveButton(tr("إلغاء العمل"),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                WorkService.cancelCurrent();
                                if (procStage != null) {
                                    procStage.setText(tr("جارٍ الإلغاء…"));
                                }
                            }
                        })
                .setNegativeButton(tr("متابعة"), null)
                .show();
    }

    private void startProcessing(final Trim.Range range,
                                 final String extractSaveName,
                                 final SavePlan.Action extractAction) {
        final Uri uri = pendingUri;
        final String name = pendingName != null ? pendingName : tr("ملف صوت");
        final Mode mode = pendingMode;
        final Context appContext = getApplicationContext();
        final AudioDecoder.Probe probe = pendingProbe;
        final boolean fast = prefs.fastMode();
        final OutFormats.Format format = chosenFormat();
        final int quality = prefs.bitrateQuality();
        String title = mode == Mode.EXTRACT
                ? tr("جارٍ استخراج الصوت") : tr("جارٍ عزل الصوت");
        WorkService.Job job = new WorkService.Job(
                mode == Mode.EXTRACT ? WorkState.Kind.EXTRACT
                        : WorkState.Kind.SEPARATE,
                title, name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                if (mode == Mode.EXTRACT) {
                    return runExtraction(appContext, uri, name, range,
                            probe, format, quality, extractSaveName,
                            extractAction, progress);
                }
                return runSeparation(appContext, uri, name, range,
                        probe, fast, progress);
            }

            @Override public void onCancel() {
                Separator sep = activeSeparator;
                if (sep != null) sep.cancel();
            }
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                showProcessingForCurrentJob();
            }
        });
    }

    private AudioDecoder.Progress decoderProgress(
            final WorkService.Progress progress,
            final float from, final float to, final String stage) {
        return new AudioDecoder.Progress() {
            @Override public void onProgress(float f) {
                progress.report(from + f * (to - from), stage);
            }
            @Override public boolean isCancelled() {
                return progress.isCancelled();
            }
        };
    }

    private WorkService.Result runSeparation(
            Context context, Uri uri, String name, Trim.Range range,
            AudioDecoder.Probe probe, boolean fast,
            final WorkService.Progress progress) {
        try {
            progress.report(0.01f, tr("جارٍ التحقق من النموذج…"));
            if (!modelManager.verify()) {
                modelVerified = false;
                return WorkService.Result.error(tr("تعذّر العزل"),
                        tr("النموذج تالف أو ناقص. جهّزه من الإعدادات."))
                        .open("settings", null);
            }
            ResultStore.Item item = separateOne(context, uri, name,
                    range, probe, fast, progress);
            WorkService.Result done = WorkService.Result.done(
                    tr("اكتمل العزل"),
                    tr("الصوت جاهز.") + "\n" + tr("الموسيقى جاهزة."))
                    .open("result", item.id);
            done.separationReady = true;
            return done;
        } catch (IOException e) {
            if ("cancelled".equals(e.getMessage())
                    || progress.isCancelled()) {
                return WorkService.Result.cancelled(tr("أُلغي العزل"),
                        tr("أُلغي عزل الصوت."));
            }
            return WorkService.Result.error(tr("تعذّر العزل"),
                    e.getMessage());
        } catch (Exception e) {
            return WorkService.Result.error(tr("تعذّر العزل"),
                    tr("حدث خطأ غير متوقع: ") + e.getMessage());
        }
    }

    /**
     * Separates one file into a stored result, remembering its
     * source and trim range for video export and lyrics. Shared by
     * single separation and the batch queue; progress fractions
     * are local to this file (0..1).
     */
    private ResultStore.Item separateOne(
            Context context, Uri uri, String name, Trim.Range range,
            AudioDecoder.Probe probe, boolean fast,
            final WorkService.Progress progress) throws IOException {
        File rawFile = new File(context.getCacheDir(),
                "decode-raw-" + System.nanoTime() + ".f32");
        ResultStore.Item item = null;
        try {
            progress.report(0.02f, tr("جارٍ قراءة الملف…"));
            AudioDecoder.Result decoded = AudioDecoder.decode(context,
                    uri, rawFile, range.startMs,
                    range.trimmed ? range.endMs : Long.MAX_VALUE,
                    decoderProgress(progress, 0.02f, 0.08f,
                            tr("جارٍ قراءة الملف…")));
            if (progress.isCancelled()) {
                throw new IOException("cancelled");
            }
            item = resultStore.create(name, decoded.durationMs);
            item.sourceUri = uri != null ? uri.toString() : "";
            item.hasVideo = probe != null && probe.hasVideo;
            item.trimStartMs = range.trimmed ? range.startMs : 0;
            item.trimEndMs = range.trimmed ? range.endMs : 0;
            resultStore.saveMeta(item);
            Separator separator = new Separator();
            activeSeparator = separator;
            progress.report(0.08f, tr("جارٍ عزل الصوت عن الموسيقى…"));
            separator.separate(rawFile, decoded.frames,
                    modelManager.modelFile(),
                    item.vocalFile(), item.instrFile(), fast,
                    new Separator.Progress() {
                        @Override public void onProgress(float f) {
                            progress.report(0.08f + f * 0.92f,
                                    tr("جارٍ عزل الصوت عن الموسيقى…"));
                        }
                        @Override public void onChunk(int done, int total) {
                            progress.reportDetail(tr("المقطع ") + done
                                    + tr(" من ") + total);
                        }
                    });
            if (progress.isCancelled()) {
                throw new IOException("cancelled");
            }
            return item;
        } catch (IOException e) {
            if (item != null) resultStore.delete(item);
            throw e;
        } catch (Exception e) {
            if (item != null) resultStore.delete(item);
            throw new IOException(tr("حدث خطأ غير متوقع: ")
                    + e.getMessage());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            rawFile.delete();
            activeSeparator = null;
        }
    }

    private WorkService.Result runExtraction(
            Context context, Uri uri, String name, Trim.Range range,
            AudioDecoder.Probe probe, OutFormats.Format format, int quality,
            String saveName, SavePlan.Action saveAction,
            final WorkService.Progress progress) {
        File rawFile = new File(context.getCacheDir(), "extract-raw.f32");
        File tempOut = new File(context.getCacheDir(), "extract-out.tmp");
        ExtractStore.Item item = null;
        boolean remuxed = false;
        String fallbackNote = null;
        try {
            long durationMs = range.lengthMs();
            String audioMime = probe != null ? probe.audioMime : null;

            if (!range.trimmed && AudioDecoder.canRemux(audioMime, format.id)) {
                progress.report(0.05f,
                        tr("جارٍ نسخ الصوت الأصلي دون إعادة ترميز…"));
                try {
                    AudioDecoder.remux(context, uri, format.id, tempOut,
                            decoderProgress(progress, 0.05f, 0.85f,
                                    tr("جارٍ نسخ الصوت الأصلي دون إعادة ترميز…")));
                    remuxed = true;
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) throw e;
                    remuxed = false;
                }
            }
            if (!remuxed) {
                progress.report(0.02f, tr("جارٍ قراءة الصوت من الفيديو…"));
                AudioDecoder.Result decoded = AudioDecoder.decode(context,
                        uri, rawFile, range.startMs,
                        range.trimmed ? range.endMs : Long.MAX_VALUE,
                        decoderProgress(progress, 0.02f, 0.55f,
                                tr("جارٍ قراءة الصوت من الفيديو…")));
                if (progress.isCancelled()) throw new IOException("cancelled");
                durationMs = decoded.durationMs;
                progress.report(0.55f, tr("جارٍ الترميز بصيغة ")
                        + format.ext.toUpperCase(Locale.US) + "…");
                try {
                    AudioEncoder.encodeRaw(rawFile, decoded.frames, format,
                            quality, tempOut, encoderJobProgress(
                                    progress, 0.55f, 0.85f));
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) throw e;
                    fallbackNote = tr("تعذّر الترميز بصيغة ")
                            + format.ext.toUpperCase(Locale.US)
                            + tr("، فتم الاستخراج بصيغة WAV بدلًا منها.");
                    format = OutFormats.FORMAT_WAV;
                    AudioEncoder.encodeRaw(rawFile, decoded.frames, format, 0,
                            tempOut, encoderJobProgress(
                                    progress, 0.55f, 0.85f));
                }
            }
            if (progress.isCancelled()) throw new IOException("cancelled");

            String fileName = saveName != null
                    ? Names.replaceExtension(saveName, format.ext)
                    : Names.outputName(name, tr("صوت مستخرج"), format.ext);
            item = extractStore.create(name, fileName, durationMs);
            copyFilePlain(tempOut, item.file());

            progress.report(0.9f, tr("جارٍ الحفظ في مجلد التنزيلات…"));
            if (DownloadsSaver.isSupported() && saveAction != null) {
                // The confirmed decision covers the confirmed name;
                // an encoder fallback to WAV must not replace an
                // existing WAV silently.
                SavePlan.Action effective = fileName.equals(saveName)
                        || saveAction == SavePlan.Action.NEW_NAME
                        ? saveAction : SavePlan.Action.SAVE;
                try {
                    DownloadsSaver.Saved saved = DownloadsSaver.save(
                            context, item.file(), fileName,
                            format.mimeType, effective);
                    if (saved != null) item.savedPath = saved.displayPath;
                } catch (IOException saveError) {
                    if (progress.isCancelled()) throw saveError;
                    // Keep the extracted audio inside the app; the
                    // user can save again through the dialog.
                    fallbackNote = tr("تعذّر الحفظ في مجلد التنزيلات، لكن الصوت المستخرج محفوظ داخل التطبيق.");
                }
            }
            extractStore.saveMeta(item);
            progress.report(1f, tr("اكتمل"));
            String message = remuxed
                    ? tr("نُسخ الصوت الأصلي دون إعادة ترميز")
                    : fallbackNote != null ? fallbackNote
                    : tr("أصبح الصوت المستخرج جاهزًا.");
            return WorkService.Result.done(tr("اكتمل الاستخراج"), message)
                    .open("extract", item.id);
        } catch (IOException e) {
            if (item != null) extractStore.delete(item);
            if ("cancelled".equals(e.getMessage())
                    || progress.isCancelled()) {
                return WorkService.Result.cancelled(tr("أُلغي الاستخراج"),
                        tr("أُلغي استخراج الصوت."));
            }
            return WorkService.Result.error(tr("تعذّر الاستخراج"),
                    e.getMessage());
        } catch (Exception e) {
            if (item != null) extractStore.delete(item);
            return WorkService.Result.error(tr("تعذّر الاستخراج"),
                    tr("حدث خطأ غير متوقع: ") + e.getMessage());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            rawFile.delete();
            //noinspection ResultOfMethodCallIgnored
            tempOut.delete();
        }
    }

    private AudioEncoder.Progress encoderJobProgress(
            final WorkService.Progress progress,
            final float from, final float to) {
        return new AudioEncoder.Progress() {
            @Override public void onProgress(float f) {
                progress.report(from + f * (to - from), null);
            }
            @Override public boolean isCancelled() {
                return progress.isCancelled();
            }
        };
    }

    private static void copyFilePlain(File in, File out) throws IOException {
        InputStream src = new FileInputStream(in);
        OutputStream dst = new FileOutputStream(out);
        try {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = src.read(buf)) > 0) dst.write(buf, 0, n);
        } finally {
            src.close();
            dst.close();
        }
    }

    private void clearPending() {
        pendingUri = null;
        pendingName = null;
        pendingProbe = null;
    }

    // ------------------------------------------------------------- result
    private void showResult(final ResultStore.Item item) {
        // Rebuilding the same result (enhance expand/toggle) keeps
        // the listening place and slider balance (v1.8).
        final boolean sameItem = currentItem == item && player != null;
        final long keepFrame = sameItem ? player.positionFrame() : 0;
        final boolean keepPlaying = sameItem && player.isPlaying();
        final int keepVocal = sameItem && vocalSlider != null
                ? vocalSlider.getProgress()
                : ResultStore.clampPercent(item.vocalPercent);
        final int keepInstr = sameItem && instrSlider != null
                ? instrSlider.getProgress()
                : ResultStore.clampPercent(item.instrPercent);
        if (!sameItem) {
            clipStartMs = 0;
            clipEndMs = Math.min(item.durationMs, 30000);
            clipFadeInSec = 0;
            clipFadeOutSec = 0;
            clipPlaying = false;
            previewSpeed = 1f;
            burnOverlayOn = true;
            findResultLyrics(item);
        }
        screen = Screen.RESULT;
        stopPlayer();
        currentItem = item;
        LinearLayout content = headerWithBack(Strings.t("الرئيسية"), Names.baseName(item.name));
        content.addView(text(Strings.t("حرّك المنزلقين وامزج كما تشاء."), 14, cSecondary, false),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 2));

        // Live source-video preview first, visible by default (v1.8).
        if (item.hasVideo) {
            content.addView(resultVideoCard(item), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14));
        }

        LinearLayout presets = row();
        presets.setBackground(rounded(isNight()
                ? Color.parseColor("#2C2C2E") : Color.parseColor("#E9E9EA"), 12));
        presets.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] labels = {Strings.t("الأصلي"), Strings.t("الصوت فقط"), Strings.t("الموسيقى فقط")};
        presetButtons = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setTextSize(15);
            b.setAllCaps(false);
            b.setBackgroundColor(Color.TRANSPARENT);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { applyPreset(idx); }
            });
            presetButtons[i] = b;
            presets.addView(b, weightLp());
        }
        content.addView(presets, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 18));

        LinearLayout sliderCard = card();
        sliderCard.addView(text(Strings.t("الصوت"), 16, cText, true));
        vocalSlider = gainSlider();
        sliderCard.addView(vocalSlider, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        vocalWave = resultWaveView();
        sliderCard.addView(vocalWave, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56), 4));
        sliderCard.addView(text(Strings.t("الموسيقى"), 16, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        instrSlider = gainSlider();
        sliderCard.addView(instrSlider, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        instrWave = resultWaveView();
        sliderCard.addView(instrWave, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56), 4));
        loadResultWaves(item);
        content.addView(sliderCard, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14));
        content.addView(enhanceCard(item), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));

        LinearLayout transport = column();
        transport.setGravity(Gravity.CENTER_HORIZONTAL);
        seekBar = new SeekBar(this);
        tintSlider(seekBar);
        seekBar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && player != null) {
                    long frame = player.totalFrames() * progress / 1000;
                    timeCurrent.setText(formatTime(frame * 1000 / Dsp.SAMPLE_RATE));
                    syncResultWaves(progress / 1000f);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                if (player != null) {
                    long frame = player.totalFrames()
                            * sb.getProgress() / 1000;
                    player.seekTo(frame);
                    seekResultVideo(frame);
                    syncResultWaves(sb.getProgress() / 1000f);
                    updateBurnOverlay(frame);
                }
            }
        });
        transport.addView(seekBar, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout times = row();
        times.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        timeCurrent = text("0:00", 13, cSecondary, false);
        times.addView(timeCurrent, weightLp());
        timeTotal = text(formatTime(item.durationMs), 13, cSecondary, false);
        times.addView(timeTotal);
        transport.addView(times, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        playButton = new ImageButton(this);
        playButton.setImageResource(R.drawable.ic_play);
        playButton.setContentDescription(tr("تشغيل"));
        playButton.setPadding(dp(20), dp(20), dp(20), dp(20));
        playButton.setScaleType(ImageView.ScaleType.FIT_CENTER);
        playButton.setBackground(rounded(cAccentButton, 36));
        LinearLayout.LayoutParams playLp = lp(dp(72), dp(72));
        playLp.topMargin = dp(14);
        playLp.gravity = Gravity.CENTER_HORIZONTAL;
        playButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        transport.addView(playButton, playLp);
        content.addView(transport, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14));

        // Hold to compare the original; release returns to the mix
        // at the same place (v1.9).
        Button compare = plainButton(
                Strings.t("اضغط مطولًا لسماع الأصلي"), cAccent);
        compare.setTypeface(Typeface.DEFAULT_BOLD);
        compare.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v,
                                             MotionEvent event) {
                ensurePlayer();
                if (player == null) return false;
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    player.setCompareOriginal(true);
                    v.setPressed(true);
                    return true;
                }
                if (event.getAction() == MotionEvent.ACTION_UP
                        || event.getAction()
                                == MotionEvent.ACTION_CANCEL) {
                    player.setCompareOriginal(false);
                    v.setPressed(false);
                    return true;
                }
                return false;
            }
        });
        content.addView(compare, lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        // Preview speed for checking; saving is unaffected (v1.9).
        LinearLayout speedRow = row();
        speedRow.addView(text(Strings.t("سرعة المعاينة"), 14,
                cSecondary, false), weightLp());
        LinearLayout speedSegmented = segmented(
                new String[]{"0.75×", "1×", "1.25×"},
                previewSpeed < 1f ? 0 : previewSpeed > 1f ? 2 : 1,
                new SegmentPick() {
                    @Override public void onPick(int index) {
                        previewSpeed = index == 0 ? 0.75f
                                : index == 2 ? 1.25f : 1f;
                        pushGains();
                        applyResultVideoSpeed();
                        showResult(item);
                    }
                });
        speedRow.addView(speedSegmented, lp(dp(220),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(speedRow, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));

        content.addView(clipCard(item), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));

        content.addView(text(Strings.t("الحفظ بصيغة ") + formatSummary()
                + Strings.t(" في Download/") + DownloadsSaver.FOLDER + "/",
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 20));
        content.addView(saveShareRow(Strings.t("الصوت فقط"), item, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        content.addView(saveShareRow(Strings.t("الموسيقى فقط"), item, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));

        Button saveBoth = primaryButton(Strings.t("حفظ الاثنين في التنزيلات"));
        saveBoth.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveBoth(item); }
        });
        content.addView(saveBoth, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16));

        Button lyricsFromResult = plainButton(
                Strings.t("استخراج الكلمات من الصوت المعزول") + " "
                        + forwardChevron(), cAccent);
        lyricsFromResult.setTypeface(Typeface.DEFAULT_BOLD);
        lyricsFromResult.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Uri display = item.hasVideo && item.sourceUri != null
                        && !item.sourceUri.isEmpty()
                        ? Uri.parse(item.sourceUri)
                        : Uri.fromFile(item.vocalFile());
                startLyrics(Uri.fromFile(item.vocalFile()), item.name,
                        display, item);
            }
        });
        content.addView(lyricsFromResult, lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));

        setContent(content);
        // Restore this result's saved balance (v1.9).
        vocalSlider.setProgress(keepVocal);
        instrSlider.setProgress(keepInstr);
        highlightPreset(keepVocal == 100 && keepInstr == 100 ? 0
                : keepVocal == 100 && keepInstr == 0 ? 1
                : keepVocal == 0 && keepInstr == 100 ? 2 : -1);
        pushGains();
        ensurePlayer();
        if (item.hasVideo) {
            setupResultVideo(item);
            applyBurnOverlayStyle(item);
            updateBurnOverlay(keepFrame);
        }
        if (sameItem && player != null && keepFrame > 0) {
            player.seekTo(keepFrame);
            seekResultVideo(keepFrame);
            if (seekBar != null && player.totalFrames() > 0) {
                seekBar.setProgress((int) (keepFrame * 1000
                        / player.totalFrames()));
            }
            if (timeCurrent != null) {
                timeCurrent.setText(formatTime(
                        keepFrame * 1000 / Dsp.SAMPLE_RATE));
            }
            if (player.totalFrames() > 0) {
                syncResultWaves(keepFrame
                        / (float) player.totalFrames());
            }
            if (keepPlaying) {
                togglePlay();
            }
        }
        updateMixSummary();
    }

    private SeekBar gainSlider() {
        SeekBar sb = new SeekBar(this);
        tintSlider(sb);
        sb.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        sb.setMax(100);
        sb.setProgress(100);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    highlightPreset(-1);
                    pushGains();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                persistBalance();
            }
        });
        return sb;
    }

    private void tintSlider(SeekBar sb) {
        ColorStateList tint = ColorStateList.valueOf(cAccent);
        sb.setProgressTintList(tint);
        sb.setThumbTintList(tint);
    }

    private void applyPreset(int idx) {
        if (vocalSlider == null) return;
        switch (idx) {
            case 0: vocalSlider.setProgress(100); instrSlider.setProgress(100); break;
            case 1: vocalSlider.setProgress(100); instrSlider.setProgress(0); break;
            case 2: vocalSlider.setProgress(0); instrSlider.setProgress(100); break;
        }
        highlightPreset(idx);
        pushGains();
        persistBalance();
    }

    /** Saves the current balance with the result (v1.9). */
    private void persistBalance() {
        if (currentItem == null || vocalSlider == null
                || instrSlider == null) {
            return;
        }
        currentItem.vocalPercent = vocalSlider.getProgress();
        currentItem.instrPercent = instrSlider.getProgress();
        try {
            resultStore.saveMeta(currentItem);
        } catch (IOException ignored) {
        }
    }

    private void highlightPreset(int active) {
        if (presetButtons == null) return;
        for (int i = 0; i < presetButtons.length; i++) {
            if (i == active) {
                presetButtons[i].setBackground(cardBackground());
                presetButtons[i].setTextColor(cText);
                presetButtons[i].setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                presetButtons[i].setBackgroundColor(Color.TRANSPARENT);
                presetButtons[i].setTextColor(cSecondary);
                presetButtons[i].setTypeface(Typeface.DEFAULT);
            }
        }
    }

    private void pushGains() {
        if (player != null && vocalSlider != null) {
            player.setGains(MixMath.sliderToGain(vocalSlider.getProgress()),
                    MixMath.sliderToGain(instrSlider.getProgress()));
            if (currentItem != null && currentItem.enhance != null) {
                player.setFx(currentItem.enhance.echo,
                        currentItem.enhance.reverb);
            }
            player.setSpeed(previewSpeed);
        }
        if (vocalWave != null && vocalSlider != null) {
            vocalWave.setGainAlpha(vocalSlider.getProgress() / 100f);
        }
        if (instrWave != null && instrSlider != null) {
            instrWave.setGainAlpha(instrSlider.getProgress() / 100f);
        }
        updateMixSummary();
    }

    /** Small live summary above «حفظ الفيديو» (v1.8). */
    private void updateMixSummary() {
        if (resultMixSummary == null || vocalSlider == null
                || instrSlider == null) {
            return;
        }
        int v = vocalSlider.getProgress();
        int i = instrSlider.getProgress();
        VideoExportPlan.AudioChoice choice =
                ResultVideoPlan.choiceForSliders(v, i);
        String kind = choice == VideoExportPlan.AudioChoice.VOCALS
                ? Strings.t("الصوت فقط")
                : choice == VideoExportPlan.AudioChoice.MUSIC
                ? Strings.t("الموسيقى فقط")
                : Strings.t("المزيج الحالي");
        String summary = kind + "  •  " + Strings.t("الصوت ") + v + "%"
                + "  •  " + Strings.t("الموسيقى ") + i + "%";
        if (currentItem != null && currentItem.enhance != null
                && currentItem.enhance.enabled) {
            summary += "  •  " + Strings.t("مع تحسين الصوت");
        }
        if (currentItem != null && currentItem.enhance != null
                && currentItem.enhance.hasFx()) {
            summary += "  •  " + Strings.t("مع صدى وريفيرب");
        }
        resultMixSummary.setText(summary);
    }

    /** A track waveform under its slider; tapping/dragging seeks. */
    private WavePreviewView resultWaveView() {
        WavePreviewView wave = new WavePreviewView(this);
        wave.setColors(cAccent, cSecondary,
                isNight() ? Color.parseColor("#3A3A3C")
                        : Color.parseColor("#E5E5EA"));
        wave.setSeekListener(new WavePreviewView.SeekListener() {
            @Override public void onSeekFraction(float fraction) {
                ensurePlayer();
                if (player == null) return;
                long frame = Math.round(player.totalFrames() * fraction);
                player.seekTo(frame);
                seekResultVideo(frame);
                if (seekBar != null) {
                    seekBar.setProgress(Math.round(fraction * 1000));
                }
                if (timeCurrent != null) {
                    timeCurrent.setText(formatTime(
                            frame * 1000 / Dsp.SAMPLE_RATE));
                }
                syncResultWaves(fraction);
            }
        });
        return wave;
    }

    /** One synchronized playhead across both result waveforms. */
    private void syncResultWaves(float fraction) {
        if (vocalWave != null) vocalWave.setProgress(fraction);
        if (instrWave != null) instrWave.setProgress(fraction);
    }

    /**
     * Computes both tracks' peaks in the background, streaming the
     * WAV files in blocks (never whole in memory).
     */
    private void loadResultWaves(final ResultStore.Item item) {
        final int gen = ++resultWaveGen;
        final WavePreviewView vocalView = vocalWave;
        final WavePreviewView instrView = instrWave;
        new Thread(new Runnable() {
            @Override public void run() {
                float[] vocalPeaks = null;
                float[] instrPeaks = null;
                try {
                    vocalPeaks = WavePeaks.fromWav(item.vocalFile(), 160);
                } catch (Exception ignored) {
                }
                try {
                    instrPeaks = WavePeaks.fromWav(item.instrFile(), 160);
                } catch (Exception ignored) {
                }
                final float[] vp = vocalPeaks;
                final float[] ip = instrPeaks;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (gen != resultWaveGen) return;
                        if (vocalView != null && vp != null) {
                            vocalView.setPeaks(vp);
                        }
                        if (instrView != null && ip != null) {
                            instrView.setPeaks(ip);
                        }
                    }
                });
            }
        }, "result-waves").start();
    }

    // ------------------------- live result video preview (v1.8)
    /**
     * Source video at the top of the result, visible by default:
     * muted picture synced to the live slider mix, with a prominent
     * save-video button using exactly what the user hears.
     */
    private LinearLayout resultVideoCard(final ResultStore.Item item) {
        resultVideoUnavailable = item.sourceUri == null
                || item.sourceUri.isEmpty();
        LinearLayout card = card();
        resultVideoCard = card;
        LinearLayout header = row();
        header.addView(text(Strings.t("معاينة الفيديو"), 16, cText, true),
                weightLp());
        resultVideoFullscreenButton = plainButton(
                Strings.t("ملء الشاشة"), cAccent);
        resultVideoFullscreenButton.setTextSize(14);
        resultVideoFullscreenButton.setOnClickListener(
                new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleResultVideoFullscreen();
            }
        });
        header.addView(resultVideoFullscreenButton);
        card.addView(header);
        card.addView(text(Strings.t(
                "شاهد الفيديو ووازن الصوت والموسيقى بالمنزلقين، ثم احفظه بالمزيج نفسه."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));

        resultVideoBox = new FrameLayout(this);
        resultVideoBox.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        resultVideoBox.setBackground(rounded(Color.BLACK, 16));
        // Layer order: picture (TextureView) at the bottom, poster
        // frame above it until the first real frame renders, status
        // text on top only while loading or failed. Nothing opaque
        // sits over the picture during playback.
        resultVideoTexture = new TextureView(this);
        resultVideoTexture.setOpaque(true);
        resultVideoBox.addView(resultVideoTexture,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        resultVideoPoster = new ImageView(this);
        resultVideoPoster.setScaleType(ImageView.ScaleType.FIT_CENTER);
        resultVideoPoster.setBackgroundColor(Color.BLACK);
        resultVideoPoster.setVisibility(View.GONE);
        resultVideoBox.addView(resultVideoPoster,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        // Burned-lyrics line preview over the picture (v1.9).
        burnOverlay = text("", 18, Color.WHITE, true);
        burnOverlay.setGravity(Gravity.CENTER);
        burnOverlay.setPadding(dp(14), dp(6), dp(14), dp(6));
        burnOverlay.setShadowLayer(dp(3), 0, dp(1), Color.BLACK);
        burnOverlay.setBackgroundColor(Color.argb(90, 0, 0, 0));
        burnOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams overlayLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        overlayLp.bottomMargin = dp(18);
        overlayLp.leftMargin = dp(12);
        overlayLp.rightMargin = dp(12);
        resultVideoBox.addView(burnOverlay, overlayLp);
        resultVideoStatus = text(resultVideoUnavailable
                ? Strings.t("تعذّرت معاينة الفيديو الأصلي. ربما نُقل أو حُذف أو انتهى إذن قراءته.")
                : Strings.t("جارٍ تجهيز معاينة الفيديو…"),
                14, Color.WHITE, false);
        resultVideoStatus.setGravity(Gravity.CENTER);
        resultVideoStatus.setPadding(dp(18), dp(18), dp(18), dp(18));
        resultVideoStatus.setBackgroundColor(Color.argb(140, 0, 0, 0));
        resultVideoBox.addView(resultVideoStatus,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        int containerW = getResources().getDisplayMetrics().widthPixels
                - dp(72);
        card.addView(resultVideoBox, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ResultVideoPlan.previewHeight(containerW, 16, 9, 0,
                        dp(170), dp(420)), 10));

        resultMixSummary = text("", 13, cSecondary, false);
        card.addView(resultMixSummary, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));

        LinearLayout actions = row();
        Button saveVideo = primaryButton(Strings.t("حفظ الفيديو"));
        saveVideo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveCurrentVideo(item, false);
            }
        });
        actions.addView(saveVideo, weightLp());
        Button shareVideo = plainButton(
                Strings.t("مشاركة الفيديو"), cAccent);
        shareVideo.setTypeface(Typeface.DEFAULT_BOLD);
        shareVideo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveCurrentVideo(item, true);
            }
        });
        actions.addView(shareVideo);
        card.addView(actions, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        // Burned lyrics (v1.9): save with the line on the picture,
        // previewed live by the overlay above.
        if (resultLyrics != null) {
            LinearLayout burnActions = row();
            Button saveBurned = plainButton(
                    Strings.t("حفظ الفيديو مع الكلمات"), cAccent);
            saveBurned.setTypeface(Typeface.DEFAULT_BOLD);
            saveBurned.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    saveBurnedVideo(item, false);
                }
            });
            burnActions.addView(saveBurned, weightLp());
            Button shareBurned = plainButton(
                    Strings.t("مشاركة مع الكلمات"), cAccent);
            shareBurned.setOnClickListener(
                    new View.OnClickListener() {
                @Override public void onClick(View v) {
                    saveBurnedVideo(item, true);
                }
            });
            burnActions.addView(shareBurned);
            card.addView(burnActions, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            LinearLayout burnToggles = row();
            Button overlayToggle = plainButton(burnOverlayOn
                    ? Strings.t("إخفاء الكلمات عن المعاينة")
                    : Strings.t("إظهار الكلمات على المعاينة"),
                    cAccent);
            overlayToggle.setTextSize(14);
            overlayToggle.setOnClickListener(
                    new View.OnClickListener() {
                @Override public void onClick(View v) {
                    burnOverlayOn = !burnOverlayOn;
                    showResult(item);
                }
            });
            burnToggles.addView(overlayToggle, weightLp());
            Button styleToggle = plainButton(
                    Strings.t("أنماط الكلمات")
                            + (burnStyleExpanded ? " −" : " +"),
                    cAccent);
            styleToggle.setTextSize(14);
            styleToggle.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    burnStyleExpanded = !burnStyleExpanded;
                    showResult(item);
                }
            });
            burnToggles.addView(styleToggle);
            card.addView(burnToggles, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            if (burnStyleExpanded) {
                card.addView(burnStyleControls(item), lpMargins(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 6));
            }
            card.addView(text(Strings.t("حفظ الفيديو مع الكلمات يعيد ترميز الصورة، فيأخذ وقتًا أطول ويعمل في الخلفية."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        } else {
            card.addView(text(Strings.t("لا توجد كلمات مستخرجة لهذه النتيجة بعد. استخرج الكلمات أولًا، ثم احفظ الفيديو معها مكتوبة على الصورة."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
            Button extractFirst = plainButton(
                    Strings.t("استخراج الكلمات أولًا") + " "
                            + forwardChevron(), cAccent);
            extractFirst.setTypeface(Typeface.DEFAULT_BOLD);
            extractFirst.setOnClickListener(
                    new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Uri display = item.sourceUri != null
                            && !item.sourceUri.isEmpty()
                            ? Uri.parse(item.sourceUri)
                            : Uri.fromFile(item.vocalFile());
                    startLyrics(Uri.fromFile(item.vocalFile()),
                            item.name, display, item);
                }
            });
            card.addView(extractFirst, lpMargins(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        }

        // Recovery actions are built once and only shown on failure,
        // so an error never rebuilds the whole result screen.
        resultVideoRecoveryBox = row();
        Button relink = plainButton(
                Strings.t("اختيار الفيديو مجددًا") + " "
                        + forwardChevron(), cAccent);
        relink.setTypeface(Typeface.DEFAULT_BOLD);
        relink.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pickRelinkVideo(item);
            }
        });
        resultVideoRecoveryBox.addView(relink);
        Button copyDetail = plainButton(
                Strings.t("نسخ تفاصيل الخطأ"), cAccent);
        copyDetail.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                copyResultVideoDetail();
            }
        });
        resultVideoRecoveryBox.addView(copyDetail);
        resultVideoRecoveryBox.setVisibility(resultVideoUnavailable
                ? View.VISIBLE : View.GONE);
        card.addView(resultVideoRecoveryBox, lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        return card;
    }

    /**
     * Starts the muted preview immediately (v1.8.1): the player is
     * created and its surface listener registered in the same pass
     * that built the card, exactly like the working prepare/lyrics
     * previews. Probing dimensions and loading the poster frame run
     * in parallel and can no longer delay or silently kill the
     * picture; a probe failure alone never marks it unavailable
     * while the player itself works.
     */
    private void setupResultVideo(final ResultStore.Item item) {
        releaseResultVideoPlayerOnly();
        resultVideoFirstFrame = false;
        resultVideoWatchdogRetries = 0;
        resultVideoErrorDetail = null;
        if (item.sourceUri == null || item.sourceUri.isEmpty()) {
            markResultVideoUnavailable(item, "sourceUri is empty");
            return;
        }
        final int gen = ++resultVideoGen;
        final Uri uri = Uri.parse(item.sourceUri);
        loadResultVideoPoster(item, uri, gen);
        new Thread(new Runnable() {
            @Override public void run() {
                AudioDecoder.Probe probe = null;
                String failure = null;
                try {
                    probe = AudioDecoder.probe(
                            getApplicationContext(), uri);
                } catch (Exception e) {
                    failure = "probe: " + e;
                }
                final AudioDecoder.Probe result = probe;
                final String probeFailure = failure;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (gen != resultVideoGen
                                || screen != Screen.RESULT
                                || currentItem != item) {
                            return;
                        }
                        if (result != null && result.hasVideo) {
                            resultVideoSourceDurationMs =
                                    result.durationMs;
                            resultVideoWidth = result.videoWidth;
                            resultVideoHeight = result.videoHeight;
                            resultVideoRotation = result.videoRotation;
                            resizeResultVideoBox();
                            applyResultVideoTransform();
                        } else if (!resultVideoReady
                                && !resultVideoFirstFrame) {
                            // Only a hint until the player speaks; the
                            // player error path decides unavailability.
                            resultVideoErrorDetail = probeFailure != null
                                    ? probeFailure
                                    : "probe: no video track";
                        }
                    }
                });
            }
        }, "result-video-probe").start();
        startResultVideoPlayer(item, uri);
    }

    /** First frame at the trim start, shown until real frames render. */
    private void loadResultVideoPoster(final ResultStore.Item item,
                                       final Uri uri, final int gen) {
        new Thread(new Runnable() {
            @Override public void run() {
                Bitmap frame = null;
                MediaMetadataRetriever retriever =
                        new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(getApplicationContext(), uri);
                    frame = retriever.getFrameAtTime(
                            ResultVideoPlan.posterTimeUs(item.trimStartMs),
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (frame == null) {
                        frame = retriever.getFrameAtTime(0,
                                MediaMetadataRetriever
                                        .OPTION_CLOSEST_SYNC);
                    }
                } catch (Exception ignored) {
                } finally {
                    try { retriever.release(); }
                    catch (Exception ignored) {}
                }
                if (frame != null && frame.getWidth() > 720) {
                    int w = 720;
                    int h = Math.max(1, frame.getHeight() * w
                            / frame.getWidth());
                    Bitmap scaled = Bitmap.createScaledBitmap(
                            frame, w, h, true);
                    if (scaled != frame) frame.recycle();
                    frame = scaled;
                }
                final Bitmap poster = frame;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (gen != resultVideoGen
                                || screen != Screen.RESULT
                                || currentItem != item
                                || resultVideoPoster == null
                                || poster == null) {
                            if (poster != null) poster.recycle();
                            return;
                        }
                        if (!resultVideoFirstFrame
                                && !resultVideoUnavailable) {
                            resultVideoPoster.setImageBitmap(poster);
                            resultVideoPoster.setVisibility(View.VISIBLE);
                            if (resultVideoStatus != null) {
                                resultVideoStatus.setVisibility(View.GONE);
                            }
                        } else {
                            poster.recycle();
                        }
                    }
                });
            }
        }, "result-video-poster").start();
    }

    private void startResultVideoPlayer(final ResultStore.Item item,
                                        Uri uri) {
        releaseResultVideoPlayerOnly();
        final MediaPlayer mp = new MediaPlayer();
        resultVideoPlayer = mp;
        resultVideoReady = false;
        try {
            mp.setDataSource(this, uri);
            // Picture only: the audible mix is the separated tracks.
            mp.setVolume(0f, 0f);
        } catch (Exception e) {
            markResultVideoUnavailable(item, "setDataSource: " + e);
            return;
        }
        if (resultVideoTexture != null) {
            resultVideoTexture.setSurfaceTextureListener(
                    new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(
                        SurfaceTexture surface, int width, int height) {
                    if (resultVideoPlayer == mp) {
                        attachResultVideoSurface(mp, surface);
                        applyResultVideoTransform();
                        if (resultVideoReady) {
                            seekResultVideo(player != null
                                    ? player.positionFrame() : 0);
                            if (player != null && player.isPlaying()) {
                                startResultVideoSync();
                            }
                        }
                    }
                }
                @Override public void onSurfaceTextureSizeChanged(
                        SurfaceTexture surface, int width, int height) {
                    applyResultVideoTransform();
                }
                @Override public boolean onSurfaceTextureDestroyed(
                        SurfaceTexture surface) {
                    if (resultVideoPlayer == mp) {
                        pauseResultVideo();
                        resultVideoSurfaceAttached = false;
                        try { mp.setSurface(null); }
                        catch (Exception ignored) {}
                    }
                    return true;
                }
                @Override public void onSurfaceTextureUpdated(
                        SurfaceTexture surface) {
                    // A real frame reached the texture.
                    if (resultVideoPlayer == mp) {
                        onResultVideoFirstFrame();
                    }
                }
            });
            if (resultVideoTexture.isAvailable()) {
                attachResultVideoSurface(mp,
                        resultVideoTexture.getSurfaceTexture());
            }
        }
        mp.setOnVideoSizeChangedListener(
                new MediaPlayer.OnVideoSizeChangedListener() {
            @Override public void onVideoSizeChanged(MediaPlayer player,
                    int width, int height) {
                if (resultVideoPlayer != mp || width <= 0
                        || height <= 0) {
                    return;
                }
                if (resultVideoWidth <= 0) {
                    resultVideoWidth = width;
                    resultVideoHeight = height;
                    resizeResultVideoBox();
                }
                applyResultVideoTransform();
            }
        });
        mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            @Override public boolean onInfo(MediaPlayer player,
                                            int what, int extra) {
                if (resultVideoPlayer == mp
                        && what == MediaPlayer
                                .MEDIA_INFO_VIDEO_RENDERING_START) {
                    onResultVideoFirstFrame();
                }
                return false;
            }
        });
        mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(MediaPlayer player) {
                if (resultVideoPlayer != mp) return;
                resultVideoReady = true;
                applyResultVideoSpeed();
                if (resultVideoSourceDurationMs <= 0) {
                    try {
                        resultVideoSourceDurationMs = mp.getDuration();
                    } catch (Exception ignored) {}
                }
                long frame = MainActivity.this.player != null
                        ? MainActivity.this.player.positionFrame() : 0;
                seekResultVideo(frame);
                if (MainActivity.this.player != null
                        && MainActivity.this.player.isPlaying()) {
                    startResultVideoSync();
                }
            }
        });
        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override public void onCompletion(MediaPlayer player) {
                ui.removeCallbacks(resultVideoTicker);
            }
        });
        mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override public boolean onError(MediaPlayer player,
                                             int what, int extra) {
                if (resultVideoPlayer == mp) {
                    markResultVideoUnavailable(item,
                            "MediaPlayer error what=" + what
                                    + " extra=" + extra);
                }
                return true;
            }
        });
        try {
            mp.prepareAsync();
        } catch (Exception e) {
            markResultVideoUnavailable(item, "prepareAsync: " + e);
        }
    }

    /** Binds the player to the texture, sized to the video. */
    private void attachResultVideoSurface(MediaPlayer mp,
                                          SurfaceTexture texture) {
        if (texture == null) return;
        try {
            int vw = resultVideoWidth > 0 ? resultVideoWidth : 854;
            int vh = resultVideoHeight > 0 ? resultVideoHeight : 480;
            if (resultVideoRotation == 90
                    || resultVideoRotation == 270) {
                int t = vw; vw = vh; vh = t;
            }
            texture.setDefaultBufferSize(vw, vh);
            Surface surface = new Surface(texture);
            mp.setSurface(surface);
            surface.release();
            resultVideoSurfaceAttached = true;
        } catch (Exception e) {
            resultVideoSurfaceAttached = false;
            resultVideoErrorDetail = "setSurface: " + e;
        }
    }

    /** Letterboxes the picture inside its box instead of stretching. */
    private void applyResultVideoTransform() {
        if (resultVideoTexture == null) return;
        int w = resultVideoTexture.getWidth();
        int h = resultVideoTexture.getHeight();
        if (w <= 0 || h <= 0) {
            resultVideoTexture.post(new Runnable() {
                @Override public void run() {
                    applyResultVideoTransform();
                }
            });
            return;
        }
        float[] scale = ResultVideoPlan.textureFitScale(w, h,
                resultVideoWidth, resultVideoHeight,
                resultVideoRotation);
        Matrix matrix = new Matrix();
        matrix.setScale(scale[0], scale[1], w / 2f, h / 2f);
        resultVideoTexture.setTransform(matrix);
    }

    /** First real frame is on screen: poster and status step aside. */
    private void onResultVideoFirstFrame() {
        if (resultVideoFirstFrame) return;
        resultVideoFirstFrame = true;
        ui.removeCallbacks(resultVideoWatchdog);
        if (resultVideoPoster != null) {
            resultVideoPoster.setVisibility(View.GONE);
            resultVideoPoster.setImageBitmap(null);
        }
        if (resultVideoStatus != null && !resultVideoUnavailable) {
            resultVideoStatus.setVisibility(View.GONE);
        }
    }

    /**
     * If the mix is playing but no frame ever rendered, re-attach
     * the surface and seek once or twice; after that keep the poster
     * visible and say so, with copyable detail, instead of a silent
     * black box.
     */
    private void checkResultVideoFirstFrame() {
        boolean mixPlaying = player != null && player.isPlaying();
        if (resultVideoFirstFrame || !mixPlaying
                || resultVideoPlayer == null || !resultVideoReady) {
            return;
        }
        if (ResultVideoPlan.shouldRetryFirstFrame(resultVideoFirstFrame,
                mixPlaying, resultVideoWatchdogRetries)) {
            resultVideoWatchdogRetries++;
            try {
                resultVideoPlayer.setSurface(null);
                if (resultVideoTexture != null
                        && resultVideoTexture.isAvailable()) {
                    attachResultVideoSurface(resultVideoPlayer,
                            resultVideoTexture.getSurfaceTexture());
                }
                resultVideoPlayer.seekTo(
                        (int) expectedResultVideoMs(
                                player.positionFrame()),
                        MediaPlayer.SEEK_CLOSEST);
                if (!resultVideoPlayer.isPlaying()) {
                    resultVideoPlayer.start();
                }
            } catch (Exception e) {
                resultVideoErrorDetail = "first-frame retry: " + e;
            }
            ui.postDelayed(resultVideoWatchdog, 1800);
            return;
        }
        resultVideoErrorDetail = "no frame rendered while playing"
                + " (attached=" + resultVideoSurfaceAttached
                + ", size=" + resultVideoWidth + "x"
                + resultVideoHeight + ")";
        if (resultVideoStatus != null) {
            resultVideoStatus.setText(Strings.t(
                    "الصوت يعمل لكن الصورة لا تظهر بعد. حاول اختيار الفيديو مجددًا، أو انسخ تفاصيل الخطأ."));
            resultVideoStatus.setVisibility(View.VISIBLE);
        }
        if (resultVideoRecoveryBox != null) {
            resultVideoRecoveryBox.setVisibility(View.VISIBLE);
        }
    }

    private void copyResultVideoDetail() {
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            String detail = "app=1.9 result-video\n"
                    + (resultVideoErrorDetail != null
                            ? resultVideoErrorDetail : "unknown")
                    + "\n";
            clipboard.setPrimaryClip(android.content.ClipData
                    .newPlainText("result-video-error", detail));
            toast(tr("نُسخت تفاصيل الخطأ."));
        }
    }

    private void resizeResultVideoBox() {
        if (resultVideoBox == null) return;
        int containerW = getResources().getDisplayMetrics().widthPixels
                - dp(72);
        int height = resultVideoFullscreen
                ? getResources().getDisplayMetrics().heightPixels
                        - dp(140)
                : ResultVideoPlan.previewHeight(containerW,
                        resultVideoWidth, resultVideoHeight,
                        resultVideoRotation, dp(170), dp(420));
        ViewGroup.LayoutParams lp = resultVideoBox.getLayoutParams();
        if (lp != null) {
            lp.height = Math.max(dp(170), height);
            resultVideoBox.setLayoutParams(lp);
        }
        applyResultVideoTransform();
    }

    private void toggleResultVideoFullscreen() {
        resultVideoFullscreen = !resultVideoFullscreen;
        if (resultVideoFullscreenButton != null) {
            resultVideoFullscreenButton.setText(Strings.t(
                    resultVideoFullscreen
                            ? "تصغير المعاينة" : "ملء الشاشة"));
        }
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    resultVideoFullscreen
                            ? View.SYSTEM_UI_FLAG_FULLSCREEN
                                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            : View.SYSTEM_UI_FLAG_VISIBLE);
        } catch (Exception ignored) {}
        resizeResultVideoBox();
        if (resultVideoFullscreen && contentFrame.getChildCount() > 0
                && contentFrame.getChildAt(0) instanceof ScrollView) {
            ((ScrollView) contentFrame.getChildAt(0)).smoothScrollTo(0, 0);
        }
    }

    private void exitResultVideoFullscreen() {
        if (!resultVideoFullscreen) return;
        resultVideoFullscreen = false;
        if (resultVideoFullscreenButton != null) {
            resultVideoFullscreenButton.setText(
                    Strings.t("ملء الشاشة"));
        }
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_VISIBLE);
        } catch (Exception ignored) {}
        resizeResultVideoBox();
    }

    /** Expected source position for the current mix position. */
    private long expectedResultVideoMs(long frame) {
        if (currentItem == null) return 0;
        long resultMs = frame * 1000 / Dsp.SAMPLE_RATE;
        return ResultVideoPlan.resultToSourceMs(resultMs,
                currentItem.trimStartMs, currentItem.trimEndMs,
                currentItem.durationMs, resultVideoSourceDurationMs);
    }

    private void seekResultVideo(long frame) {
        if (!resultVideoReady || resultVideoPlayer == null) return;
        try {
            resultVideoPlayer.seekTo(
                    (int) expectedResultVideoMs(frame),
                    MediaPlayer.SEEK_CLOSEST);
            // Some devices draw no seek frame while paused; a brief
            // muted start forces the frame, then pauses again unless
            // the mix itself is playing.
            if (player == null || !player.isPlaying()) {
                final MediaPlayer mp = resultVideoPlayer;
                if (!mp.isPlaying()) mp.start();
                ui.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (resultVideoPlayer == mp
                                && (player == null
                                        || !player.isPlaying())) {
                            try {
                                if (mp.isPlaying()) mp.pause();
                            } catch (Exception ignored) {}
                        }
                    }
                }, 160);
            }
        } catch (Exception ignored) {}
    }

    /** Starts muted picture + drift-correction ticker with the mix. */
    private void startResultVideoSync() {
        if (!resultVideoReady || resultVideoPlayer == null
                || player == null) {
            return;
        }
        seekResultVideo(player.positionFrame());
        try {
            if (!resultVideoPlayer.isPlaying()) {
                resultVideoPlayer.start();
            }
        } catch (Exception ignored) {}
        ui.removeCallbacks(resultVideoTicker);
        ui.postDelayed(resultVideoTicker, 100);
        if (!resultVideoFirstFrame) {
            ui.removeCallbacks(resultVideoWatchdog);
            ui.postDelayed(resultVideoWatchdog, 1800);
        }
    }

    private void tickResultVideo() {
        if (screen != Screen.RESULT || player == null
                || !player.isPlaying() || !resultVideoReady
                || resultVideoPlayer == null) {
            return;
        }
        long expected = expectedResultVideoMs(player.positionFrame());
        long end = ResultVideoPlan.rangeEndMs(currentItem.trimStartMs,
                currentItem.trimEndMs, currentItem.durationMs,
                resultVideoSourceDurationMs);
        if (expected >= end - 50) {
            pauseResultVideo();
            return;
        }
        try {
            int pos = resultVideoPlayer.getCurrentPosition();
            if (ResultVideoPlan.needsResync(pos, expected)) {
                resultVideoPlayer.seekTo((int) expected,
                        MediaPlayer.SEEK_CLOSEST);
            }
            if (!resultVideoPlayer.isPlaying()) {
                resultVideoPlayer.start();
            }
        } catch (Exception ignored) {}
        ui.postDelayed(resultVideoTicker, 100);
    }

    private void pauseResultVideo() {
        ui.removeCallbacks(resultVideoTicker);
        ui.removeCallbacks(resultVideoWatchdog);
        if (resultVideoPlayer != null) {
            try {
                if (resultVideoPlayer.isPlaying()) {
                    resultVideoPlayer.pause();
                }
            } catch (Exception ignored) {}
        }
    }

    private void releaseResultVideoPlayerOnly() {
        ui.removeCallbacks(resultVideoTicker);
        ui.removeCallbacks(resultVideoWatchdog);
        resultVideoReady = false;
        resultVideoSurfaceAttached = false;
        if (resultVideoPlayer != null) {
            try { resultVideoPlayer.stop(); } catch (Exception ignored) {}
            resultVideoPlayer.release();
            resultVideoPlayer = null;
        }
    }

    /** Releases picture and hides its surface completely. */
    private void releaseResultVideo() {
        resultVideoGen++;
        exitResultVideoFullscreen();
        releaseResultVideoPlayerOnly();
        if (resultVideoTexture != null) {
            resultVideoTexture.setSurfaceTextureListener(null);
            resultVideoTexture.setVisibility(View.GONE);
            resultVideoTexture = null;
        }
        if (resultVideoPoster != null) {
            resultVideoPoster.setImageBitmap(null);
            resultVideoPoster.setVisibility(View.GONE);
            resultVideoPoster = null;
        }
        burnOverlay = null;
        resultVideoBox = null;
        resultVideoCard = null;
        resultVideoRecoveryBox = null;
        resultVideoStatus = null;
        resultVideoFirstFrame = false;
        resultVideoWatchdogRetries = 0;
        resultVideoErrorDetail = null;
        resultMixSummary = null;
        resultVideoFullscreenButton = null;
        resultVideoUnavailable = false;
        resultVideoSourceDurationMs = 0;
        resultVideoWidth = 0;
        resultVideoHeight = 0;
        resultVideoRotation = 0;
    }

    private void markResultVideoUnavailable(
            final ResultStore.Item item, String detail) {
        releaseResultVideoPlayerOnly();
        resultVideoUnavailable = true;
        if (detail != null) resultVideoErrorDetail = detail;
        if (screen == Screen.RESULT && currentItem == item) {
            // Visible Fusha message inside the card plus re-pick and
            // copy-detail actions; never a silent black box and
            // never a whole-screen rebuild.
            if (resultVideoStatus != null) {
                resultVideoStatus.setText(Strings.t(
                        "تعذّرت معاينة الفيديو الأصلي. ربما نُقل أو حُذف أو انتهى إذن قراءته."));
                resultVideoStatus.setVisibility(View.VISIBLE);
            }
            if (resultVideoRecoveryBox != null) {
                resultVideoRecoveryBox.setVisibility(View.VISIBLE);
            }
        }
    }

    private void pickRelinkVideo(ResultStore.Item item) {
        relinkItem = item;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "video/*", "application/x-matroska"});
        try {
            startActivityForResult(intent, REQ_RELINK_VIDEO);
        } catch (Exception e) {
            relinkItem = null;
            toast(Strings.t("لم يتم العثور على تطبيق ملفات لفتح المنتقي."));
        }
    }

    /** Re-links a re-picked source after a duration sanity check. */
    private void relinkResultVideo(final ResultStore.Item item,
                                   final Uri uri) {
        new Thread(new Runnable() {
            @Override public void run() {
                AudioDecoder.Probe probe = null;
                try {
                    probe = AudioDecoder.probe(
                            getApplicationContext(), uri);
                } catch (Exception ignored) {
                }
                final AudioDecoder.Probe result = probe;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (result == null || !ResultVideoPlan
                                .relinkMatches(item.trimStartMs,
                                        item.trimEndMs, item.durationMs,
                                        result.hasVideo,
                                        result.durationMs)) {
                            toast(Strings.t(
                                    "لا يبدو هذا هو الفيديو الأصلي؛ مدته لا تطابق النتيجة. اختر الفيديو نفسه."));
                            return;
                        }
                        item.sourceUri = uri.toString();
                        item.hasVideo = true;
                        try {
                            resultStore.saveMeta(item);
                        } catch (IOException ignored) {}
                        toast(Strings.t("رُبط الفيديو الأصلي من جديد."));
                        if (screen == Screen.RESULT
                                && currentItem == item) {
                            showResult(item);
                        }
                    }
                });
            }
        }, "result-video-relink").start();
    }

    /**
     * Saves/shares the video with exactly the mix being heard now
     * (slider percents + enhancement), through the v1.6 exporter
     * and the replace dialog.
     */
    private void saveCurrentVideo(final ResultStore.Item item,
                                  final boolean share) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        if (item.sourceUri == null || item.sourceUri.isEmpty()
                || resultVideoUnavailable) {
            pickRelinkVideo(item);
            return;
        }
        int v = vocalSlider != null ? vocalSlider.getProgress() : 100;
        int i = instrSlider != null ? instrSlider.getProgress() : 100;
        final VideoExportPlan.AudioChoice choice =
                ResultVideoPlan.choiceForSliders(v, i);
        if (share) {
            startVideoExport(item, choice, null, null, true);
        } else if (DownloadsSaver.isSupported()) {
            String desired = VideoExportPlan.fileName(item.name, choice);
            SaveItem saveItem = new SaveItem(
                    Strings.t("حفظ الفيديو"), desired, "MP4",
                    VideoExportPlan.estimatedBytes(0, item.durationMs,
                            item.durationMs, 256000));
            showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
                @Override public void onChoice(String[] names,
                        SavePlan.Action[] actions) {
                    startVideoExport(item, choice, names[0],
                            actions[0], false);
                }
            });
        } else {
            startVideoExport(item, choice,
                    VideoExportPlan.fileName(item.name, choice),
                    null, false);
        }
    }

    // ----------------- burned lyrics, clip, normalize (v1.9)

    /**
     * Finds extracted lyrics belonging to this result: recognized
     * from its isolated vocals (times relative to the result), or
     * from the same source video (times on the source timeline).
     */
    private void findResultLyrics(ResultStore.Item item) {
        resultLyrics = null;
        resultLyricsRelative = false;
        resultBurnLines = null;
        LyricsStore.Item bySource = null;
        for (LyricsStore.Item candidate : lyricsStore.list()) {
            if (candidate.lines == null || candidate.lines.isEmpty()) {
                continue;
            }
            String recognition = candidate.recognitionUri != null
                    ? candidate.recognitionUri : "";
            if (recognition.contains("/results/" + item.id + "/")
                    || recognition.contains(item.vocalFile()
                            .getAbsolutePath())) {
                resultLyrics = candidate;
                resultLyricsRelative = true;
                break;
            }
            if (bySource == null && item.sourceUri != null
                    && !item.sourceUri.isEmpty()
                    && item.sourceUri.equals(candidate.sourceUri)) {
                bySource = candidate;
            }
        }
        if (resultLyrics == null) resultLyrics = bySource;
        if (resultLyrics != null) {
            resultBurnLines = new ArrayList<Lyrics.Line>();
            long shift = resultLyricsRelative ? item.trimStartMs : 0;
            for (Lyrics.Line line : resultLyrics.lines) {
                resultBurnLines.add(new Lyrics.Line(
                        line.startMs + shift, line.endMs + shift,
                        line.text));
            }
        }
    }

    private BurnPlan.Style burnStyleOf(ResultStore.Item item) {
        return BurnPlan.Style.decode(
                item.burnStyle != null ? item.burnStyle : "");
    }

    private void saveBurnStyle(ResultStore.Item item,
                               BurnPlan.Style style) {
        item.burnStyle = style.encode();
        try {
            resultStore.saveMeta(item);
        } catch (IOException ignored) {
        }
        applyBurnOverlayStyle(item);
        updateBurnOverlay(player != null
                ? player.positionFrame() : 0);
    }

    /** Live lyric line over the preview, as it will be burned. */
    private void applyBurnOverlayStyle(ResultStore.Item item) {
        if (burnOverlay == null) return;
        BurnPlan.Style style = burnStyleOf(item);
        burnOverlay.setTextColor(style.colorArgb);
        burnOverlay.setTextSize(18f * style.sizeScale);
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) burnOverlay
                        .getLayoutParams();
        lp.gravity = style.middle
                ? Gravity.CENTER : Gravity.BOTTOM
                        | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = style.middle ? 0 : dp(18);
        burnOverlay.setLayoutParams(lp);
    }

    private void updateBurnOverlay(long frame) {
        if (burnOverlay == null) return;
        if (!burnOverlayOn || resultBurnLines == null
                || resultLyrics == null || currentItem == null) {
            burnOverlay.setVisibility(View.GONE);
            return;
        }
        long sourceMs = expectedResultVideoMs(frame);
        int index = BurnPlan.activeLineIndex(resultBurnLines,
                sourceMs, resultLyrics.syncOffsetMs);
        if (index < 0) {
            burnOverlay.setVisibility(View.GONE);
            return;
        }
        String lineText = resultBurnLines.get(index).text;
        if (!lineText.equals(burnOverlay.getText().toString())) {
            burnOverlay.setText(lineText);
        }
        burnOverlay.setVisibility(View.VISIBLE);
    }

    private void applyResultVideoSpeed() {
        if (resultVideoPlayer == null || !resultVideoReady) return;
        try {
            resultVideoPlayer.setPlaybackParams(
                    resultVideoPlayer.getPlaybackParams()
                            .setSpeed(previewSpeed));
        } catch (Exception ignored) {
        }
    }

    /** Burned-lyrics style: size, color, position (v1.9). */
    private LinearLayout burnStyleControls(
            final ResultStore.Item item) {
        final BurnPlan.Style style = burnStyleOf(item);
        LinearLayout box = column();
        box.addView(text(Strings.t("حجم خط الكلمات"), 15, cText,
                true));
        int sizeIndex = style.sizeScale < 0.9f ? 0
                : style.sizeScale > 1.15f ? 2 : 1;
        box.addView(segmented(new String[]{Strings.t("صغير"),
                        Strings.t("متوسط"), Strings.t("كبير")},
                sizeIndex, new SegmentPick() {
                    @Override public void onPick(int index) {
                        BurnPlan.Style current = burnStyleOf(item);
                        saveBurnStyle(item, new BurnPlan.Style(
                                index == 0 ? 0.8f
                                        : index == 2 ? 1.3f : 1f,
                                current.colorArgb, current.middle));
                        showResult(item);
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        box.addView(text(Strings.t("لون الكلمات"), 15, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        LinearLayout colors = row();
        final int[] palette = {Color.WHITE,
                Color.parseColor("#FFD60A"),
                Color.parseColor("#64D2FF"),
                Color.parseColor("#30D158"),
                Color.parseColor("#FF9F0A"),
                Color.parseColor("#FF6482")};
        for (int i = 0; i < palette.length; i++) {
            final int color = palette[i];
            Button dot = new Button(this);
            dot.setText(style.colorArgb == color ? "•" : "");
            dot.setTextColor(Color.BLACK);
            dot.setBackground(rounded(color, 18));
            LinearLayout.LayoutParams dotLp = lp(dp(40), dp(40));
            dotLp.rightMargin = dp(8);
            dot.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    BurnPlan.Style current = burnStyleOf(item);
                    saveBurnStyle(item, new BurnPlan.Style(
                            current.sizeScale, color,
                            current.middle));
                    showResult(item);
                }
            });
            colors.addView(dot, dotLp);
        }
        box.addView(colors, lpMargins(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        box.addView(text(Strings.t("موضع الكلمات"), 15, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        box.addView(segmented(new String[]{Strings.t("أسفل"),
                        Strings.t("وسط")},
                style.middle ? 1 : 0, new SegmentPick() {
                    @Override public void onPick(int index) {
                        BurnPlan.Style current = burnStyleOf(item);
                        saveBurnStyle(item, new BurnPlan.Style(
                                current.sizeScale, current.colorArgb,
                                index == 1));
                        showResult(item);
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        return box;
    }

    /** Folded short-clip card: range, fades, play, save. */
    private LinearLayout clipCard(final ResultStore.Item item) {
        LinearLayout card = card();
        LinearLayout header = row();
        header.addView(text(Strings.t("مقطع قصير"), 16, cText, true),
                weightLp());
        Button expand = plainButton(clipExpanded ? "−" : "+",
                cAccent);
        expand.setTextSize(20);
        expand.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                clipExpanded = !clipExpanded;
                showResult(item);
            }
        });
        header.addView(expand);
        card.addView(header);
        if (!clipExpanded) {
            card.addView(text(Strings.t("قصّ جزءًا من النتيجة واحفظه فيديو أو صوتًا بالمزيج الحالي."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            return card;
        }
        long[] range = ClipPlan.clampRange(clipStartMs, clipEndMs,
                item.durationMs);
        clipStartMs = range[0];
        clipEndMs = range[1];
        clipRangeLabel = text(clipRangeText(), 14, cSecondary, false);
        card.addView(clipRangeLabel, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        card.addView(text(Strings.t("بداية المقطع"), 15, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        card.addView(clipSlider(item, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        card.addView(text(Strings.t("نهاية المقطع"), 15, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        card.addView(clipSlider(item, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        LinearLayout setRow = row();
        Button setStart = plainButton(
                Strings.t("البداية من الموضع الحالي"), cAccent);
        setStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                clipStartMs = currentResultMs();
                showResult(item);
            }
        });
        setRow.addView(setStart, weightLp());
        Button setEnd = plainButton(
                Strings.t("النهاية من الموضع الحالي"), cAccent);
        setEnd.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                clipEndMs = currentResultMs();
                showResult(item);
            }
        });
        setRow.addView(setEnd, weightLp());
        card.addView(setRow, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        // Fade in/out in seconds, zero by default (v1.9).
        card.addView(text(Strings.t("تدرّج الدخول (ثوانٍ)"),
                15, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        card.addView(fadeSlider(item, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        card.addView(text(Strings.t("تدرّج الخروج (ثوانٍ)"),
                15, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        card.addView(fadeSlider(item, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        LinearLayout actions = row();
        Button playClip = plainButton(Strings.t("تشغيل المقطع"),
                cAccent);
        playClip.setTypeface(Typeface.DEFAULT_BOLD);
        playClip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { playClip(); }
        });
        actions.addView(playClip, weightLp());
        if (item.hasVideo) {
            Button saveClipVideo = primaryButton(
                    Strings.t("حفظ المقطع فيديو"));
            saveClipVideo.setOnClickListener(
                    new View.OnClickListener() {
                @Override public void onClick(View v) {
                    saveClip(item, true);
                }
            });
            actions.addView(saveClipVideo, weightLp());
        }
        Button saveClipAudio = plainButton(
                Strings.t("حفظ المقطع صوتًا"), cAccent);
        saveClipAudio.setTypeface(Typeface.DEFAULT_BOLD);
        saveClipAudio.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveClip(item, false);
            }
        });
        actions.addView(saveClipAudio, weightLp());
        card.addView(actions, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        return card;
    }

    private String clipRangeText() {
        return formatTime(clipStartMs) + "  ←  "
                + formatTime(clipEndMs) + "  •  "
                + Strings.t("المدة ") + formatTime(
                        Math.max(0, clipEndMs - clipStartMs));
    }

    private long currentResultMs() {
        ensurePlayer();
        return player != null
                ? player.positionFrame() * 1000 / Dsp.SAMPLE_RATE
                : 0;
    }

    private SeekBar clipSlider(final ResultStore.Item item,
                               final boolean start) {
        SeekBar sb = new SeekBar(this);
        tintSlider(sb);
        sb.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        sb.setMax(1000);
        long value = start ? clipStartMs : clipEndMs;
        sb.setProgress(item.durationMs > 0
                ? (int) (value * 1000 / item.durationMs) : 0);
        sb.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s,
                    int progress, boolean fromUser) {
                if (!fromUser) return;
                long ms = item.durationMs * progress / 1000;
                if (start) clipStartMs = ms;
                else clipEndMs = ms;
                long[] range = ClipPlan.clampRange(clipStartMs,
                        clipEndMs, item.durationMs);
                clipStartMs = range[0];
                clipEndMs = range[1];
                if (clipRangeLabel != null) {
                    clipRangeLabel.setText(clipRangeText());
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                showResult(item);
            }
        });
        return sb;
    }

    private SeekBar fadeSlider(final ResultStore.Item item,
                               final boolean fadeIn) {
        SeekBar sb = new SeekBar(this);
        tintSlider(sb);
        sb.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        sb.setMax(ClipPlan.MAX_FADE_SECONDS);
        sb.setProgress(fadeIn ? clipFadeInSec : clipFadeOutSec);
        sb.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s,
                    int progress, boolean fromUser) {
                if (!fromUser) return;
                int clamped = ClipPlan.clampFadeSeconds(progress,
                        clipEndMs - clipStartMs);
                if (fadeIn) clipFadeInSec = clamped;
                else clipFadeOutSec = clamped;
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        return sb;
    }

    private void playClip() {
        ensurePlayer();
        if (player == null) return;
        long startFrame = clipStartMs * Dsp.SAMPLE_RATE / 1000;
        long endFrame = clipEndMs * Dsp.SAMPLE_RATE / 1000;
        player.setClipRange(startFrame, endFrame,
                (long) clipFadeInSec * Dsp.SAMPLE_RATE,
                (long) clipFadeOutSec * Dsp.SAMPLE_RATE);
        clipPlaying = true;
        pushGains();
        player.seekTo(startFrame);
        seekResultVideo(startFrame);
        player.play();
        startResultVideoSync();
        updatePlayButton();
    }

    private void saveClip(final ResultStore.Item item,
                          final boolean video) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        if (video && (item.sourceUri == null
                || item.sourceUri.isEmpty()
                || resultVideoUnavailable)) {
            pickRelinkVideo(item);
            return;
        }
        final OutFormats.Format format = chosenFormat();
        String desired = video
                ? ClipPlan.fileName(item.name, true, "mp4")
                : ClipPlan.fileName(item.name, false, format.ext);
        if (!DownloadsSaver.isSupported()) {
            startClipExport(item, video, desired, null);
            return;
        }
        SaveItem saveItem = new SaveItem(
                Strings.t(video ? "حفظ المقطع فيديو"
                        : "حفظ المقطع صوتًا"), desired,
                video ? "MP4" : format.ext.toUpperCase(Locale.US),
                SavePlan.estimatedBytes(format.id,
                        clipEndMs - clipStartMs,
                        prefs.bitrateQuality(),
                        item.vocalFile().length()));
        showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
            @Override public void onChoice(String[] names,
                    SavePlan.Action[] actions) {
                startClipExport(item, video, names[0], actions[0]);
            }
        });
    }

    private void startClipExport(final ResultStore.Item item,
                                 final boolean video,
                                 final String fileName,
                                 final SavePlan.Action saveAction) {
        final Context appContext = getApplicationContext();
        final OutFormats.Format format = chosenFormat();
        final int quality = prefs.bitrateQuality();
        final float vocalGain = vocalSlider != null
                ? MixMath.sliderToGain(vocalSlider.getProgress()) : 1f;
        final float instrGain = instrSlider != null
                ? MixMath.sliderToGain(instrSlider.getProgress()) : 1f;
        final long startMs = clipStartMs;
        final long endMs = clipEndMs;
        final int fadeIn = clipFadeInSec;
        final int fadeOut = clipFadeOutSec;
        WorkService.Job job = new WorkService.Job(
                video ? WorkState.Kind.VIDEO : WorkState.Kind.ENCODE,
                tr("جارٍ حفظ المقطع"), item.name,
                new WorkService.Body() {
            @Override public WorkService.Result run(
                    final WorkService.Progress progress) {
                File mixWav = new File(shareDir(appContext),
                        "clip-" + item.id + ".wav");
                try {
                    progress.report(0.03f,
                            tr("جارٍ تجهيز صوت المقطع…"));
                    File vocal = effectiveVocalWav(appContext, item,
                            progress, 0.03f, 0.15f);
                    writeMixWavRange(vocal, item.instrFile(),
                            vocalGain, instrGain, startMs, endMs,
                            fadeIn, fadeOut, mixWav, progress);
                    File audioWav = maybeNormalizeWav(appContext,
                            item, mixWav, progress);
                    if (video) {
                        File outMp4 = new File(
                                shareDir(appContext), fileName);
                        VideoExporter.export(appContext,
                                Uri.parse(item.sourceUri), audioWav,
                                item.trimStartMs + startMs,
                                item.trimStartMs + endMs, outMp4,
                                new VideoExporter.Progress() {
                            @Override public void onProgress(float f) {
                                progress.report(0.25f + f * 0.7f,
                                        tr("جارٍ حفظ المقطع…"));
                            }
                            @Override public boolean isCancelled() {
                                return progress.isCancelled();
                            }
                        });
                        return finishVideoSave(appContext, item,
                                outMp4, fileName, saveAction, false,
                                progress);
                    }
                    File staged = stageEncoded(appContext, audioWav,
                            fileName, format, quality, progress,
                            0.3f, 0.92f);
                    if (!DownloadsSaver.isSupported()) {
                        WorkService.Result result = WorkService.Result
                                .done(tr("اكتمل حفظ المقطع"),
                                        tr("اختر مكان الحفظ."))
                                .open("result", item.id);
                        result.sharePath = staged.getAbsolutePath();
                        result.shareMime = mimeForName(
                                staged.getName());
                        return result;
                    }
                    String path = saveStagedToDownloads(appContext,
                            staged, fileName, saveAction);
                    return WorkService.Result.done(
                            tr("اكتمل حفظ المقطع"),
                            tr("حُفظ في ") + path)
                            .open("result", item.id);
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي حفظ المقطع"),
                                tr("أُلغي حفظ المقطع."));
                    }
                    return WorkService.Result.error(
                            tr("تعذّر حفظ المقطع"), e.getMessage())
                            .open("result", item.id);
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    mixWav.delete();
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                showProcessingForCurrentJob();
            }
        });
    }

    /** Shared tail of video saves: share, SAF, or Downloads. */
    private WorkService.Result finishVideoSave(Context appContext,
            ResultStore.Item item, File outMp4, String fileName,
            SavePlan.Action saveAction, boolean share,
            WorkService.Progress progress) throws IOException {
        if (share) {
            WorkService.Result result = WorkService.Result.done(
                    tr("الملف جاهز للمشاركة"),
                    tr("انقر لاختيار تطبيق المشاركة."))
                    .open("result", item.id);
            result.sharePath = outMp4.getAbsolutePath();
            result.shareMime = "video/mp4";
            return result;
        }
        if (!DownloadsSaver.isSupported()) {
            WorkService.Result result = WorkService.Result.done(
                    tr("اكتمل تصدير الفيديو"),
                    tr("اختر مكان الحفظ."))
                    .open("result", item.id);
            result.sharePath = outMp4.getAbsolutePath();
            result.shareMime = "video/mp4";
            return result;
        }
        progress.report(0.97f,
                tr("جارٍ الحفظ في مجلد التنزيلات…"));
        DownloadsSaver.Saved saved = DownloadsSaver.save(appContext,
                outMp4, fileName, "video/mp4",
                saveAction != null ? saveAction
                        : SavePlan.Action.SAVE);
        return WorkService.Result.done(tr("اكتمل تصدير الفيديو"),
                tr("حُفظ في ") + saved.displayPath)
                .open("result", item.id);
    }

    /**
     * Raises a quiet mix to a safe standard level before saving
     * when the user enabled it for this result (v1.9). Returns the
     * file to use; the input is untouched when off or already loud.
     */
    private File maybeNormalizeWav(Context context,
                                   ResultStore.Item item, File wav,
                                   WorkService.Progress progress)
            throws IOException {
        if (item == null || !item.normalizeOnSave) return wav;
        WavIo.Info info = WavIo.readInfo(wav);
        float peak = 0f;
        java.io.RandomAccessFile raf =
                new java.io.RandomAccessFile(wav, "r");
        try {
            raf.seek(info.dataOffset);
            byte[] buf = new byte[8192 * 4];
            long remaining = info.frames();
            while (remaining > 0) {
                if (progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                int want = (int) Math.min(buf.length, remaining * 4);
                int read = 0;
                while (read < want) {
                    int n = raf.read(buf, read, want - read);
                    if (n < 0) break;
                    read += n;
                }
                if (read <= 0) break;
                for (int i = 0; i + 1 < read; i += 2) {
                    int v = (buf[i] & 0xFF) | (buf[i + 1] << 8);
                    float a = Math.abs(v / 32768f);
                    if (a > peak) peak = a;
                }
                remaining -= read / 4;
                if (read < want) break;
            }
        } finally {
            raf.close();
        }
        float gain = Enhance.mixNormalizeGain(peak);
        if (gain <= 1f) return wav;
        File out = new File(shareDir(context),
                "normalized-" + item.id + ".wav");
        java.io.RandomAccessFile in =
                new java.io.RandomAccessFile(wav, "r");
        WavIo.Writer writer = new WavIo.Writer(out,
                Dsp.SAMPLE_RATE, 2);
        try {
            in.seek(info.dataOffset);
            byte[] raw = new byte[8192 * 4];
            float[] block = new float[8192 * 2];
            long remaining = info.frames();
            while (remaining > 0) {
                if (progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                int want = (int) Math.min(8192, remaining);
                int frames = readPcmFrames(in, raw, block, want,
                        gain);
                if (frames <= 0) break;
                for (int i = 0; i < frames * 2; i++) {
                    block[i] = Math.max(-1f,
                            Math.min(1f, block[i]));
                }
                writer.writeInterleaved(block, frames * 2);
                remaining -= frames;
            }
        } finally {
            in.close();
            writer.close();
        }
        return out;
    }

    /** Saves the video with the lyric line burned in (v1.9). */
    private void saveBurnedVideo(final ResultStore.Item item,
                                 final boolean share) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        if (resultLyrics == null || resultBurnLines == null) {
            toast(Strings.t("لا توجد كلمات مستخرجة لهذه النتيجة بعد. استخرج الكلمات أولًا ثم احفظ الفيديو معها."));
            return;
        }
        if (item.sourceUri == null || item.sourceUri.isEmpty()
                || resultVideoUnavailable) {
            pickRelinkVideo(item);
            return;
        }
        String desired = ClipPlan.burnedFileName(item.name);
        if (share || !DownloadsSaver.isSupported()) {
            startBurnedExport(item, desired, null, share);
            return;
        }
        SaveItem saveItem = new SaveItem(
                Strings.t("حفظ الفيديو مع الكلمات"), desired, "MP4",
                VideoExportPlan.estimatedBytes(0, item.durationMs,
                        item.durationMs, 256000));
        showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
            @Override public void onChoice(String[] names,
                    SavePlan.Action[] actions) {
                startBurnedExport(item, names[0], actions[0], false);
            }
        });
    }

    private void startBurnedExport(final ResultStore.Item item,
                                   final String fileName,
                                   final SavePlan.Action saveAction,
                                   final boolean share) {
        final Context appContext = getApplicationContext();
        final float vocalGain = vocalSlider != null
                ? MixMath.sliderToGain(vocalSlider.getProgress()) : 1f;
        final float instrGain = instrSlider != null
                ? MixMath.sliderToGain(instrSlider.getProgress()) : 1f;
        final java.util.List<Lyrics.Line> lines = resultBurnLines;
        final long syncOffset = resultLyrics != null
                ? resultLyrics.syncOffsetMs : 0;
        final BurnPlan.Style style = burnStyleOf(item);
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.VIDEO,
                tr("جارٍ حفظ الفيديو مع الكلمات"), item.name,
                new WorkService.Body() {
            @Override public WorkService.Result run(
                    final WorkService.Progress progress) {
                File mixWav = new File(shareDir(appContext),
                        "burn-mix-" + item.id + ".wav");
                File burnedVideo = new File(shareDir(appContext),
                        "burned-" + item.id + ".mp4");
                try {
                    progress.report(0.02f,
                            tr("جارٍ تجهيز الصوت…"));
                    File vocal = effectiveVocalWav(appContext, item,
                            progress, 0.02f, 0.1f);
                    writeMixWav(vocal, item.instrFile(), vocalGain,
                            instrGain, mixWav, progress);
                    File audioWav = maybeNormalizeWav(appContext,
                            item, mixWav, progress);
                    // Re-encode the picture with the line burned
                    // in; this is the slow part and runs in the
                    // background with progress and cancel.
                    BurnedVideoExporter.export(appContext,
                            Uri.parse(item.sourceUri),
                            item.trimStartMs, item.trimEndMs, lines,
                            syncOffset, style, burnedVideo,
                            new BurnedVideoExporter.Progress() {
                        @Override public void onProgress(float f) {
                            progress.report(0.12f + f * 0.68f,
                                    tr("جارٍ حرق الكلمات على الفيديو…"));
                        }
                        @Override public boolean isCancelled() {
                            return progress.isCancelled();
                        }
                    });
                    File outMp4 = new File(shareDir(appContext),
                            fileName);
                    VideoExporter.export(appContext,
                            Uri.fromFile(burnedVideo), audioWav,
                            0, 0, outMp4,
                            new VideoExporter.Progress() {
                        @Override public void onProgress(float f) {
                            progress.report(0.8f + f * 0.16f,
                                    tr("جارٍ دمج الصوت مع الفيديو…"));
                        }
                        @Override public boolean isCancelled() {
                            return progress.isCancelled();
                        }
                    });
                    return finishVideoSave(appContext, item, outMp4,
                            fileName, saveAction, share, progress);
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي حفظ الفيديو مع الكلمات"),
                                tr("أُلغي حفظ الفيديو مع الكلمات."));
                    }
                    return WorkService.Result.error(
                            tr("تعذّر حفظ الفيديو مع الكلمات"),
                            e.getMessage() + "\n"
                                    + tr("يمكنك حفظ الفيديو دون كلمات من زر حفظ الفيديو."))
                            .open("result", item.id);
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    mixWav.delete();
                    //noinspection ResultOfMethodCallIgnored
                    burnedVideo.delete();
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                showProcessingForCurrentJob();
            }
        });
    }

    // ------------------------------------------- vocal enhancement (v1.6)
    /** Folded «تحسين الصوت» card: off by default, small when open. */
    private LinearLayout enhanceCard(final ResultStore.Item item) {
        if (item.enhance == null) item.enhance = new Enhance.Settings();
        final Enhance.Settings settings = item.enhance;
        LinearLayout card = card();
        LinearLayout header = row();
        header.addView(text(Strings.t("تحسين الصوت"), 16, cText, true),
                weightLp());
        enhanceStatus = text(settings.enabled
                ? Strings.t("مفعّل") : Strings.t("غير مفعّل"),
                14, settings.enabled ? cSuccess : cSecondary, true);
        header.addView(enhanceStatus);
        Button expand = plainButton(enhanceExpanded ? "−" : "+",
                cAccent);
        expand.setTextSize(20);
        expand.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                enhanceExpanded = !enhanceExpanded;
                showResult(item);
            }
        });
        header.addView(expand);
        card.addView(header);
        if (!enhanceExpanded) {
            card.addView(text(Strings.t("تخفيف بقايا الموسيقى والصدى، وقص الصمت، وموازنة المستوى."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            return card;
        }
        card.addView(segmented(
                new String[]{Strings.t("غير مفعّل"), Strings.t("مفعّل")},
                settings.enabled ? 1 : 0,
                new SegmentPick() {
                    @Override public void onPick(int index) {
                        settings.enabled = index == 1;
                        saveEnhanceSettings(item);
                        if (settings.enabled) {
                            enhancePreviewAfter = true;
                            regenerateEnhanced(item);
                        } else {
                            swapPlayerVocal(item);
                        }
                        showResult(item);
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        if (settings.enabled) {
            card.addView(text(Strings.t("تخفيف البقايا والصدى"),
                    15, cText, true), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14));
            SeekBar clean = enhanceSlider(settings.clean, 100);
            clean.setOnSeekBarChangeListener(
                    new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb,
                        int progress, boolean fromUser) {
                    if (fromUser) settings.clean = progress;
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {
                    saveEnhanceSettings(item);
                    regenerateEnhanced(item);
                }
            });
            card.addView(clean, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            LinearLayout toneLabels = row();
            toneLabels.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            toneLabels.addView(text(Strings.t("دفء"), 13, cSecondary,
                    false), weightLp());
            toneLabels.addView(text(Strings.t("وضوح"), 13, cSecondary,
                    false));
            card.addView(toneLabels, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
            SeekBar tone = enhanceSlider(settings.tone + 100, 200);
            tone.setOnSeekBarChangeListener(
                    new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb,
                        int progress, boolean fromUser) {
                    if (fromUser) settings.tone = progress - 100;
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {
                    saveEnhanceSettings(item);
                    regenerateEnhanced(item);
                }
            });
            card.addView(tone, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            card.addView(enhanceCheckRow(item,
                    Strings.t("قص صمت الطرفين"), settings.trimSilence,
                    new Runnable() {
                        @Override public void run() {
                            settings.trimSilence = !settings.trimSilence;
                        }
                    }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
            card.addView(enhanceCheckRow(item,
                    Strings.t("موازنة مستوى الصوت"), settings.normalize,
                    new Runnable() {
                        @Override public void run() {
                            settings.normalize = !settings.normalize;
                        }
                    }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            card.addView(text(Strings.t("المعاينة"),
                    15, cText, true), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14));
            card.addView(segmented(
                    new String[]{Strings.t("قبل التحسين"),
                            Strings.t("بعد التحسين")},
                    enhancePreviewAfter ? 1 : 0,
                    new SegmentPick() {
                        @Override public void onPick(int index) {
                            enhancePreviewAfter = index == 1;
                            if (enhancePreviewAfter
                                    && !item.enhancedVocalFile()
                                            .isFile()) {
                                regenerateEnhanced(item);
                            } else {
                                swapPlayerVocal(item);
                            }
                            showResult(item);
                        }
                    }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
            card.addView(text(Strings.t("يخفف البقايا الهادئة بين الجمل دون أن يأكل الصوت نفسه، ويُطبَّق على الحفظ والمشاركة وتصدير الفيديو."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        }
        // Echo / reverb (v1.9): heard live while balancing, and
        // baked into every save/share/video. Zero is off.
        card.addView(text(Strings.t("صدى الصوت"), 15, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 14));
        SeekBar echo = enhanceSlider(settings.echo, 100);
        echo.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb,
                    int progress, boolean fromUser) {
                if (fromUser) {
                    settings.echo = progress;
                    pushGains();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                saveEnhanceSettings(item);
            }
        });
        card.addView(echo, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        card.addView(text(Strings.t("ريفيرب (اتساع المكان)"),
                15, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        SeekBar reverb = enhanceSlider(settings.reverb, 100);
        reverb.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb,
                    int progress, boolean fromUser) {
                if (fromUser) {
                    settings.reverb = progress;
                    pushGains();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                saveEnhanceSettings(item);
            }
        });
        card.addView(reverb, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        card.addView(text(Strings.t("يُسمع الصدى والريفيرب مباشرة أثناء المعاينة، وينعكسان في الحفظ والمشاركة والفيديو."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        // Normalize-on-save toggle (v1.9), off by default.
        card.addView(enhanceCheckRow(item,
                Strings.t("موازنة مستوى الصوت عند الحفظ"),
                item.normalizeOnSave, new Runnable() {
                    @Override public void run() {
                        item.normalizeOnSave = !item.normalizeOnSave;
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        card.addView(text(Strings.t("يرفع المزيج الهادئ إلى مستوى قياسي آمن دون قصّ، عند حفظ الصوت والفيديو والمقطع."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        return card;
    }

    private SeekBar enhanceSlider(int progress, int max) {
        SeekBar sb = new SeekBar(this);
        tintSlider(sb);
        sb.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        sb.setMax(max);
        sb.setProgress(Math.max(0, Math.min(max, progress)));
        return sb;
    }

    private LinearLayout enhanceCheckRow(final ResultStore.Item item,
                                         String label, boolean checked,
                                         final Runnable toggle) {
        LinearLayout row = row();
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(text(label, 15, cText, false), weightLp());
        if (checked) {
            ImageView check = new ImageView(this);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(cAccent);
            row.addView(check, lp(dp(22), dp(22)));
        }
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggle.run();
                saveEnhanceSettings(item);
                regenerateEnhanced(item);
                showResult(item);
            }
        });
        return row;
    }

    private void saveEnhanceSettings(ResultStore.Item item) {
        try {
            resultStore.saveMeta(item);
        } catch (IOException ignored) {
        }
    }

    /** Regenerates the enhanced vocal file off the UI thread. */
    private void regenerateEnhanced(final ResultStore.Item item) {
        final int gen = ++enhanceGen;
        final Enhance.Settings settings = item.enhance.copy();
        // Echo/reverb are applied live by the player, so the
        // preview file must not bake them in twice (v1.9).
        settings.echo = 0;
        settings.reverb = 0;
        if (enhanceStatus != null) {
            enhanceStatus.setText(Strings.t("جارٍ التحسين…"));
        }
        new Thread(new Runnable() {
            @Override public void run() {
                File tmp = new File(item.dir, "vocal-enhanced.tmp.wav");
                boolean ok = false;
                try {
                    Enhance.enhanceWav(item.vocalFile(), tmp, settings,
                            null);
                    //noinspection ResultOfMethodCallIgnored
                    item.enhancedVocalFile().delete();
                    ok = tmp.renameTo(item.enhancedVocalFile());
                } catch (IOException ignored) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                final boolean success = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (gen != enhanceGen || currentItem != item
                                || screen != Screen.RESULT) {
                            return;
                        }
                        if (enhanceStatus != null) {
                            enhanceStatus.setText(success
                                    ? Strings.t("مفعّل")
                                    : Strings.t("تعذّر التحسين"));
                        }
                        if (success && enhancePreviewAfter) {
                            swapPlayerVocal(item);
                        }
                    }
                });
            }
        }, "enhance-preview").start();
    }

    /** Switches the player between original/enhanced, keeping place. */
    private void swapPlayerVocal(ResultStore.Item item) {
        if (screen != Screen.RESULT || currentItem != item) return;
        long pos = player != null ? player.positionFrame() : 0;
        boolean wasPlaying = player != null && player.isPlaying();
        pauseResultVideo();
        stopMixerOnly();
        ensurePlayer();
        if (player != null) {
            player.seekTo(pos);
            seekResultVideo(pos);
            pushGains();
            if (wasPlaying) {
                player.play();
                startResultVideoSync();
            }
        }
        updatePlayButton();
    }

    /**
     * The vocal WAV to save/share/export: enhanced when the user
     * enabled enhancement (regenerated fresh inside the job so it
     * always matches the current settings), original otherwise.
     */
    private File effectiveVocalWav(Context context,
                                   ResultStore.Item item,
                                   WorkService.Progress progress,
                                   float from, float to)
            throws IOException {
        if (item.enhance == null
                || !item.enhance.needsProcessing()) {
            return item.vocalFile();
        }
        File out = new File(shareDir(context),
                "enhanced-" + item.id + ".wav");
        final float span = to - from;
        Enhance.enhanceWav(item.vocalFile(), out, item.enhance.copy(),
                new Enhance.Progress() {
            @Override public void onProgress(float f) {
                progress.report(from + f * span,
                        tr("جارٍ تحسين الصوت…"));
            }
            @Override public boolean isCancelled() {
                return progress.isCancelled();
            }
        });
        return out;
    }

    // ------------------------------------------- video export (v1.6)
    private void startVideoExport(final ResultStore.Item item,
                                  final VideoExportPlan.AudioChoice choice,
                                  final String saveName,
                                  final SavePlan.Action saveAction,
                                  final boolean share) {
        final Context appContext = getApplicationContext();
        final float vocalGain = vocalSlider != null
                ? MixMath.sliderToGain(vocalSlider.getProgress()) : 1f;
        final float instrGain = instrSlider != null
                ? MixMath.sliderToGain(instrSlider.getProgress()) : 1f;
        final String fileName = saveName != null ? saveName
                : VideoExportPlan.fileName(item.name, choice);
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.VIDEO, tr("جارٍ تصدير الفيديو"),
                item.name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    final WorkService.Progress progress) {
                File mixWav = null;
                File outMp4 = new File(shareDir(appContext), fileName);
                try {
                    progress.report(0.02f, tr("جارٍ تجهيز الصوت…"));
                    File audioWav;
                    if (choice == VideoExportPlan.AudioChoice.MUSIC) {
                        audioWav = item.instrFile();
                    } else if (choice
                            == VideoExportPlan.AudioChoice.VOCALS) {
                        audioWav = effectiveVocalWav(appContext, item,
                                progress, 0.02f, 0.2f);
                    } else {
                        File vocal = effectiveVocalWav(appContext, item,
                                progress, 0.02f, 0.12f);
                        mixWav = new File(shareDir(appContext),
                                "mix-" + item.id + ".wav");
                        writeMixWav(vocal, item.instrFile(),
                                vocalGain, instrGain, mixWav, progress);
                        audioWav = mixWav;
                    }
                    if (progress.isCancelled()) {
                        throw new IOException("cancelled");
                    }
                    audioWav = maybeNormalizeWav(appContext, item,
                            audioWav, progress);
                    VideoExporter.export(appContext,
                            Uri.parse(item.sourceUri), audioWav,
                            item.trimStartMs, item.trimEndMs, outMp4,
                            new VideoExporter.Progress() {
                        @Override public void onProgress(float f) {
                            progress.report(0.2f + f * 0.75f,
                                    tr("جارٍ تصدير الفيديو…"));
                        }
                        @Override public boolean isCancelled() {
                            return progress.isCancelled();
                        }
                    });
                    if (share) {
                        WorkService.Result result = WorkService.Result
                                .done(tr("الملف جاهز للمشاركة"),
                                        tr("انقر لاختيار تطبيق المشاركة."))
                                .open("result", item.id);
                        result.sharePath = outMp4.getAbsolutePath();
                        result.shareMime = "video/mp4";
                        return result;
                    }
                    if (!DownloadsSaver.isSupported()) {
                        WorkService.Result result = WorkService.Result
                                .done(tr("اكتمل تصدير الفيديو"),
                                        tr("اختر مكان الحفظ."))
                                .open("result", item.id);
                        result.sharePath = outMp4.getAbsolutePath();
                        result.shareMime = "video/mp4";
                        return result;
                    }
                    progress.report(0.97f,
                            tr("جارٍ الحفظ في مجلد التنزيلات…"));
                    DownloadsSaver.Saved saved = DownloadsSaver.save(
                            appContext, outMp4, fileName, "video/mp4",
                            saveAction != null ? saveAction
                                    : SavePlan.Action.SAVE);
                    return WorkService.Result.done(
                            tr("اكتمل تصدير الفيديو"),
                            tr("حُفظ في ") + saved.displayPath)
                            .open("result", item.id);
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي تصدير الفيديو"),
                                tr("أُلغي تصدير الفيديو."));
                    }
                    return WorkService.Result.error(
                            tr("تعذّر تصدير الفيديو"), e.getMessage())
                            .open("result", item.id);
                } finally {
                    if (mixWav != null) {
                        //noinspection ResultOfMethodCallIgnored
                        mixWav.delete();
                    }
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                showProcessingForCurrentJob();
            }
        });
    }

    /** Streams the current slider mix into one WAV file. */
    private void writeMixWav(File vocal, File instr, float vocalGain,
                             float instrGain, File out,
                             WorkService.Progress progress)
            throws IOException {
        writeMixWavRange(vocal, instr, vocalGain, instrGain,
                0, 0, 0, 0, out, progress);
    }

    /**
     * Mix WAV for a range of the result (endMs 0 = to the end)
     * with optional fade in/out seconds at the clip edges (v1.9).
     */
    private void writeMixWavRange(File vocal, File instr,
                                  float vocalGain, float instrGain,
                                  long startMs, long endMs,
                                  int fadeInSec, int fadeOutSec,
                                  File out,
                                  WorkService.Progress progress)
            throws IOException {
        WavIo.Info info = WavIo.readInfo(vocal);
        long total = info.frames();
        long startFrame = Math.max(0,
                startMs * Dsp.SAMPLE_RATE / 1000);
        long endFrame = endMs > 0
                ? Math.min(total, endMs * Dsp.SAMPLE_RATE / 1000)
                : total;
        if (endFrame <= startFrame) {
            startFrame = 0;
            endFrame = total;
        }
        long fadeIn = (long) fadeInSec * Dsp.SAMPLE_RATE;
        long fadeOut = (long) fadeOutSec * Dsp.SAMPLE_RATE;
        java.io.RandomAccessFile vocalRaf =
                new java.io.RandomAccessFile(vocal, "r");
        java.io.RandomAccessFile instrRaf =
                new java.io.RandomAccessFile(instr, "r");
        WavIo.Writer writer = new WavIo.Writer(out, Dsp.SAMPLE_RATE, 2);
        try {
            vocalRaf.seek(info.dataOffset + startFrame * 4L);
            WavIo.Info instrInfo = WavIo.readInfo(instr);
            instrRaf.seek(instrInfo.dataOffset + startFrame * 4L);
            byte[] raw = new byte[8192 * 4];
            float[] block = new float[8192 * 2];
            float[] instrBlock = new float[8192 * 2];
            long remaining = endFrame - startFrame;
            long done = 0;
            while (remaining > 0) {
                if (progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                int want = (int) Math.min(8192, remaining);
                int vocalFrames = readPcmFrames(vocalRaf, raw, block,
                        want, vocalGain);
                int instrFrames = readPcmFrames(instrRaf, raw,
                        instrBlock, want, instrGain);
                int frames = Math.max(vocalFrames, instrFrames);
                if (frames <= 0) break;
                for (int i = 0; i < frames; i++) {
                    float f = MixerPlayer.fadeFactor(
                            startFrame + done + i, startFrame,
                            endFrame, fadeIn, fadeOut);
                    for (int ch = 0; ch < 2; ch++) {
                        float v = i < vocalFrames
                                ? block[i * 2 + ch] : 0f;
                        float m = i < instrFrames
                                ? instrBlock[i * 2 + ch] : 0f;
                        block[i * 2 + ch] = Math.max(-1f,
                                Math.min(1f, (v + m) * f));
                    }
                }
                writer.writeInterleaved(block, frames * 2);
                done += frames;
                remaining -= frames;
                progress.report(0.12f + 0.08f * done
                        / Math.max(1, endFrame - startFrame),
                        tr("جارٍ تجهيز الصوت…"));
            }
        } finally {
            vocalRaf.close();
            instrRaf.close();
            writer.close();
        }
    }

    private int readPcmFrames(java.io.RandomAccessFile raf, byte[] raw,
                              float[] out, int want, float gain)
            throws IOException {
        int bytes = want * 4;
        int read = 0;
        while (read < bytes) {
            int n = raf.read(raw, read, bytes - read);
            if (n < 0) break;
            read += n;
        }
        int frames = read / 4;
        for (int i = 0; i < frames * 2; i++) {
            int v = (raw[i * 2] & 0xFF) | (raw[i * 2 + 1] << 8);
            out[i] = v / 32768f * gain;
        }
        return frames;
    }

    private LinearLayout saveShareRow(String label, final ResultStore.Item item,
                                      final boolean vocal) {
        LinearLayout rowCard = row();
        rowCard.setBackground(cardBackground());
        rowCard.setPadding(dp(16), dp(8), dp(8), dp(8));
        LinearLayout texts = column();
        texts.addView(text(label, 16, cText, true));
        File wav = vocal ? item.vocalFile() : item.instrFile();
        texts.addView(text(formatSummary() + Strings.t("  •  WAV داخلي: ")
                + formatSize(wav.length()), 13, cSecondary, false));
        rowCard.addView(texts, weightLp());
        Button save = plainButton(Strings.t("حفظ"), cAccent);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveResultTrack(item, vocal);
            }
        });
        rowCard.addView(save);
        Button share = plainButton(Strings.t("مشاركة"), cAccent);
        share.setTypeface(Typeface.DEFAULT_BOLD);
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                shareResultTrack(item, vocal);
            }
        });
        rowCard.addView(share);
        return rowCard;
    }

    // ------------------------------------------------- extraction result
    private void showExtractResult(final ExtractStore.Item item, String note) {
        screen = Screen.EXTRACT_RESULT;
        stopPlayer();
        currentExtract = item;
        LinearLayout content = headerWithBack(Strings.t("الرئيسية"), Strings.t("الصوت المستخرج"));
        LinearLayout infoCard = card();
        TextView name = text(Names.baseName(item.name), 18, cText, true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        infoCard.addView(name);
        String shownFileName = Names.outputName(item.name,
                tr("صوت مستخرج"), Names.extensionOf(item.fileName));
        String info = shownFileName + "  •  " + formatSize(item.sizeBytes());
        if (item.durationMs > 0) info += "  •  " + formatTime(item.durationMs);
        infoCard.addView(text(info, 14, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        if (note != null) {
            infoCard.addView(text(note, 14, cSuccess, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        }
        if (item.savedPath != null && !item.savedPath.isEmpty()) {
            infoCard.addView(text(Strings.t("حُفظ في ") + item.savedPath, 14, cSuccess, true),
                    lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        }
        content.addView(infoCard, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16));

        Button process = primaryButton(Strings.t("معالجة هذا الصوت — عزل الصوت عن الموسيقى"));
        process.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pendingUri = Uri.fromFile(item.file());
                pendingName = item.name;
                pendingMode = Mode.SEPARATE;
                pendingProbe = null;
                resetSelection();
                showPrepare();
            }
        });
        content.addView(process, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 18));

        LinearLayout actions = row();
        Button share = plainButton(Strings.t("مشاركة"), cAccent);
        share.setTypeface(Typeface.DEFAULT_BOLD);
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                shareExtracted(item);
            }
        });
        actions.addView(share, weightLp());
        if (item.savedPath == null || item.savedPath.isEmpty()) {
            Button save = plainButton(Strings.t("حفظ في مكان آخر"), cAccent);
            save.setTypeface(Typeface.DEFAULT_BOLD);
            save.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    queueSafSave(item.file(),
                            Names.outputName(item.name, tr("صوت مستخرج"),
                                    Names.extensionOf(item.fileName)),
                            mimeForName(item.fileName));
                }
            });
            actions.addView(save, weightLp());
        } else {
            Button saveAgain = plainButton(Strings.t("حفظ نسخة أخرى في مجلد التنزيلات"), cAccent);
            saveAgain.setTypeface(Typeface.DEFAULT_BOLD);
            saveAgain.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    savePlainFile(item.file(),
                            Names.outputName(item.name, tr("صوت مستخرج"),
                                    Names.extensionOf(item.fileName)),
                            mimeForName(item.fileName),
                            new SaveChoice() {
                                @Override public void onChoice(
                                        String[] names,
                                        SavePlan.Action[] actions) {
                                    item.savedPath = names[0];
                                    try {
                                        extractStore.saveMeta(item);
                                    } catch (IOException ignored) {
                                    }
                                    ui.post(new Runnable() {
                                        @Override public void run() {
                                            if (screen
                                                    == Screen.EXTRACT_RESULT
                                                    && currentExtract == item) {
                                                showExtractResult(item, null);
                                            }
                                        }
                                    });
                                }
                            });
                }
            });
            actions.addView(saveAgain, weightLp());
        }
        content.addView(actions, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));

        setContent(content);
    }

    /** Shares extracted audio under its type-prefixed name. */
    private void shareExtracted(final ExtractStore.Item item) {
        final String desired = Names.outputName(item.name,
                tr("صوت مستخرج"), Names.extensionOf(item.fileName));
        if (desired.equals(item.fileName)) {
            shareFile(item.file(),
                    ShareProvider.uriForExtracted(item.file()),
                    mimeForName(item.fileName));
            return;
        }
        final Context appContext = getApplicationContext();
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.ENCODE, tr("جارٍ تجهيز الملف للمشاركة"),
                item.name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                try {
                    progress.report(0.1f,
                            tr("جارٍ تجهيز الملف للمشاركة…"));
                    File staged = new File(shareDir(appContext), desired);
                    copyFilePlain(item.file(), staged);
                    WorkService.Result result = WorkService.Result.done(
                            tr("الملف جاهز للمشاركة"),
                            tr("انقر لاختيار تطبيق المشاركة."))
                            .open("extract", item.id);
                    result.sharePath = staged.getAbsolutePath();
                    result.shareMime = mimeForName(desired);
                    return result;
                } catch (IOException e) {
                    return WorkService.Result.error(
                            tr("تعذّر تجهيز الملف"), e.getMessage())
                            .open("extract", item.id);
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                toast(tr("جارٍ تجهيز الملف للمشاركة في الخلفية."));
            }
        });
    }

    private static String mimeForName(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".txt") || lower.endsWith(".srt")
                || lower.endsWith(".lrc")) return "text/plain";
        return "application/octet-stream";
    }

    // ------------------------------------------------- save / share ops
    private File shareDir(Context context) {
        File dir = new File(context.getCacheDir(), "share");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private File shareDir() {
        return shareDir(this);
    }


    // ------------------------------------------------- save dialog (v1.5)
    /** One file in a save dialog. */
    private static final class SaveItem {
        final String label;
        String fileName;
        final String formatLabel;
        final long estimatedBytes;
        SaveItem(String label, String fileName, String formatLabel,
                 long estimatedBytes) {
            this.label = label;
            this.fileName = fileName;
            this.formatLabel = formatLabel;
            this.estimatedBytes = estimatedBytes;
        }
    }

    private interface SaveChoice {
        void onChoice(String[] names, SavePlan.Action[] actions);
    }

    /**
     * Save dialog with an editable, prefilled file name, format and
     * estimated size. If a same-named file already exists in
     * Download/عزل الصوت/ it asks clearly: replace, save with a new
     * name, or cancel (unless Settings holds a standing choice).
     * "Save both" uses this one dialog for both files.
     */
    private void showSaveDialog(final SaveItem[] items,
                                final SaveChoice choice) {
        final int policy = prefs.conflictPolicy();
        boolean[] exists = new boolean[items.length];
        boolean anyConflict = false;
        for (int i = 0; i < items.length; i++) {
            exists[i] = DownloadsSaver.exists(this, items[i].fileName);
            anyConflict |= exists[i];
        }
        LinearLayout box = column();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        if (anyConflict) {
            StringBuilder warning = new StringBuilder();
            warning.append(items.length > 1
                    ? Strings.t("الملفات موجودة بالفعل، هل تريد استبدالها؟")
                    : Strings.t("الملف موجود بالفعل، هل تريد استبداله؟"));
            for (int i = 0; i < items.length; i++) {
                if (exists[i]) {
                    warning.append("\n").append(items[i].fileName);
                }
            }
            if (policy == SavePlan.POLICY_REPLACE) {
                warning.append("\n").append(
                        Strings.t("سيُستبدل الملف الموجود."));
            } else if (policy == SavePlan.POLICY_NEW_NAME) {
                warning.append("\n").append(Strings.t(
                        "سيُحفظ باسم جديد دون حذف الموجود."));
            }
            box.addView(text(warning.toString(), 15, cText, false));
        }
        final EditText[] fields = new EditText[items.length];
        for (int i = 0; i < items.length; i++) {
            box.addView(text(items[i].label, 15, cText, true), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, i == 0 ? 4 : 16));
            EditText field = new EditText(this);
            field.setText(items[i].fileName);
            field.setSingleLine(true);
            field.setTextSize(15);
            field.setTextColor(cText);
            field.setHint(Strings.t("اسم الملف"));
            field.setLayoutDirection(View.LAYOUT_DIRECTION_LOCALE);
            fields[i] = field;
            box.addView(field, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            box.addView(text(Strings.t("الصيغة") + ": " + items[i].formatLabel
                    + "  •  " + Strings.t("الحجم التقديري") + ": "
                    + formatSize(items[i].estimatedBytes),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        }
        AlertDialog.Builder builder = dialogBuilder()
                .setTitle(Strings.t("حفظ في مجلد التنزيلات"))
                .setView(box)
                .setNegativeButton(Strings.t("إلغاء"), null);
        if (!anyConflict) {
            builder.setPositiveButton(Strings.t("حفظ"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            finishSaveChoice(items, fields,
                                    SavePlan.Action.SAVE, choice);
                        }
                    });
        } else if (policy == SavePlan.POLICY_REPLACE) {
            builder.setPositiveButton(Strings.t("استبدال"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            finishSaveChoice(items, fields,
                                    SavePlan.Action.REPLACE, choice);
                        }
                    });
        } else if (policy == SavePlan.POLICY_NEW_NAME) {
            builder.setPositiveButton(Strings.t("حفظ باسم جديد"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            finishSaveChoice(items, fields,
                                    SavePlan.Action.NEW_NAME, choice);
                        }
                    });
        } else {
            builder.setPositiveButton(Strings.t("استبدال"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            finishSaveChoice(items, fields,
                                    SavePlan.Action.REPLACE, choice);
                        }
                    });
            builder.setNeutralButton(Strings.t("حفظ باسم جديد"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            finishSaveChoice(items, fields,
                                    SavePlan.Action.NEW_NAME, choice);
                        }
                    });
        }
        builder.show();
    }

    /**
     * Applies the dialog choice. Edited names are re-checked: a name
     * edited into a fresh conflict asks again instead of silently
     * replacing or duplicating; a name edited away from the conflict
     * simply saves.
     */
    private void finishSaveChoice(SaveItem[] items, EditText[] fields,
                                  SavePlan.Action chosen,
                                  SaveChoice choice) {
        String[] names = new String[items.length];
        SavePlan.Action[] actions = new SavePlan.Action[items.length];
        boolean askAgain = false;
        for (int i = 0; i < items.length; i++) {
            String edited = fields[i].getText().toString();
            names[i] = Names.editableName(edited,
                    Names.extensionOf(items[i].fileName));
            items[i].fileName = names[i];
            boolean exists = DownloadsSaver.exists(this, names[i]);
            if (!exists) {
                actions[i] = SavePlan.Action.SAVE;
            } else if (chosen == SavePlan.Action.SAVE) {
                // Edited into a conflict that was not shown: ask.
                actions[i] = SavePlan.Action.ASK;
                askAgain = true;
            } else {
                actions[i] = chosen;
            }
        }
        if (askAgain && prefs.conflictPolicy() == SavePlan.POLICY_ASK) {
            showSaveDialog(items, choice);
            return;
        }
        if (askAgain) {
            int policy = prefs.conflictPolicy();
            for (int i = 0; i < actions.length; i++) {
                if (actions[i] == SavePlan.Action.ASK) {
                    actions[i] = SavePlan.decide(policy, true);
                }
            }
        }
        choice.onChoice(names, actions);
    }

    /**
     * Encodes a result WAV into cache/share with a smart name in the
     * chosen format. On encoder failure falls back to WAV so the user
     * always gets a file. Returns the staged file (name = final name).
     */
    private File stageEncoded(Context context, File wav, String desiredName,
                              OutFormats.Format format,
                              int quality, WorkService.Progress progress,
                              float from, float to) throws IOException {
        File staged = new File(shareDir(context), desiredName);
        try {
            AudioEncoder.encodeWav(wav, format, quality, staged,
                    encoderJobProgress(progress, from, to));
            return staged;
        } catch (IOException e) {
            if ("cancelled".equals(e.getMessage())
                    || progress.isCancelled()) throw e;
            File wavStaged = new File(shareDir(context),
                    Names.replaceExtension(desiredName, "wav"));
            AudioEncoder.encodeWav(wav, OutFormats.FORMAT_WAV, 0, wavStaged,
                    encoderJobProgress(progress, from, to));
            return wavStaged;
        }
    }

    /**
     * Saves a staged file honoring the confirmed name and conflict
     * decision. If the encoder fell back to WAV, the confirmed
     * decision covers only the confirmed name, so an existing WAV
     * with the fallback name is never replaced silently.
     */
    private String saveStagedToDownloads(Context context, File staged,
                                         String confirmedName,
                                         SavePlan.Action action)
            throws IOException {
        SavePlan.Action effective = action;
        if (!staged.getName().equals(confirmedName)
                && action != SavePlan.Action.NEW_NAME) {
            effective = SavePlan.Action.SAVE;
        }
        DownloadsSaver.Saved saved = DownloadsSaver.save(
                context, staged, staged.getName(),
                mimeForName(staged.getName()), effective);
        return saved != null ? saved.displayPath : null;
    }

    private void saveResultTrack(final ResultStore.Item item,
                                 final boolean vocal) {
        final OutFormats.Format format = chosenFormat();
        final String desired = Names.outputName(item.name,
                vocal ? tr("صوت") : tr("موسيقى"), format.ext);
        if (!DownloadsSaver.isSupported()) {
            legacySaveResultTrack(item, vocal, desired);
            return;
        }
        File wav = vocal ? item.vocalFile() : item.instrFile();
        SaveItem saveItem = new SaveItem(
                Strings.t(vocal ? "الصوت فقط" : "الموسيقى فقط"), desired,
                format.ext.toUpperCase(Locale.US),
                SavePlan.estimatedBytes(format.id, item.durationMs,
                        prefs.bitrateQuality(), wav.length()));
        showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
            @Override public void onChoice(String[] names,
                                           SavePlan.Action[] actions) {
                startSaveResultTrack(item, vocal, names[0], actions[0]);
            }
        });
    }

    private void startSaveResultTrack(final ResultStore.Item item,
                                      final boolean vocal,
                                      final String desiredName,
                                      final SavePlan.Action action) {
        final Context appContext = getApplicationContext();
        final OutFormats.Format format = chosenFormat();
        final int quality = prefs.bitrateQuality();
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.ENCODE, tr("جارٍ الحفظ في مجلد التنزيلات"),
                item.name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                try {
                    progress.report(0.02f, tr("جارٍ الترميز بصيغة ")
                            + format.ext.toUpperCase(Locale.US) + "…");
                    File source = vocal
                            ? effectiveVocalWav(appContext, item,
                                    progress, 0.02f, 0.15f)
                            : item.instrFile();
                    source = maybeNormalizeWav(appContext, item,
                            source, progress);
                    File staged = stageEncoded(appContext, source,
                            desiredName, format, quality,
                            progress, 0.15f, 0.9f);
                    progress.report(0.92f,
                            tr("جارٍ الحفظ في مجلد التنزيلات…"));
                    String path = saveStagedToDownloads(appContext, staged,
                            desiredName, action);
                    if (vocal) item.savedVocalPath = path;
                    else item.savedInstrPath = path;
                    resultStore.saveMeta(item);
                    return WorkService.Result.done(tr("اكتمل الحفظ"),
                            tr("حُفظ في ") + path)
                            .open("result", item.id);
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي الحفظ"), tr("أُلغي الحفظ."));
                    }
                    return WorkService.Result.error(tr("تعذّر الحفظ"),
                            e.getMessage()).open("result", item.id);
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                toast(tr("بدأ الحفظ في الخلفية."));
            }
        });
    }

    private void saveBoth(final ResultStore.Item item) {
        final OutFormats.Format format = chosenFormat();
        final String vocalName = Names.outputName(item.name,
                tr("صوت"), format.ext);
        final String instrName = Names.outputName(item.name,
                tr("موسيقى"), format.ext);
        if (!DownloadsSaver.isSupported()) {
            legacySaveBoth(item, vocalName, instrName);
            return;
        }
        int quality = prefs.bitrateQuality();
        SaveItem[] items = new SaveItem[]{
                new SaveItem(Strings.t("الصوت فقط"), vocalName,
                        format.ext.toUpperCase(Locale.US),
                        SavePlan.estimatedBytes(format.id, item.durationMs,
                                quality, item.vocalFile().length())),
                new SaveItem(Strings.t("الموسيقى فقط"), instrName,
                        format.ext.toUpperCase(Locale.US),
                        SavePlan.estimatedBytes(format.id, item.durationMs,
                                quality, item.instrFile().length()))};
        showSaveDialog(items, new SaveChoice() {
            @Override public void onChoice(String[] names,
                                           SavePlan.Action[] actions) {
                startSaveBoth(item, names, actions);
            }
        });
    }

    private void startSaveBoth(final ResultStore.Item item,
                               final String[] names,
                               final SavePlan.Action[] actions) {
        final Context appContext = getApplicationContext();
        final OutFormats.Format format = chosenFormat();
        final int quality = prefs.bitrateQuality();
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.ENCODE, tr("جارٍ حفظ الصوت والموسيقى"),
                item.name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                try {
                    File vocalSource = effectiveVocalWav(appContext,
                            item, progress, 0f, 0.1f);
                    vocalSource = maybeNormalizeWav(appContext, item,
                            vocalSource, progress);
                    File vocal = stageEncoded(appContext, vocalSource,
                            names[0], format, quality,
                            progress, 0.1f, 0.45f);
                    item.savedVocalPath = saveStagedToDownloads(
                            appContext, vocal, names[0], actions[0]);
                    resultStore.saveMeta(item);
                    File instrSource = maybeNormalizeWav(appContext,
                            item, item.instrFile(), progress);
                    File instr = stageEncoded(appContext, instrSource,
                            names[1], format, quality,
                            progress, 0.5f, 0.95f);
                    item.savedInstrPath = saveStagedToDownloads(
                            appContext, instr, names[1], actions[1]);
                    resultStore.saveMeta(item);
                    return WorkService.Result.done(tr("اكتمل الحفظ"),
                            tr("حُفظ الملفان في Download/")
                                    + DownloadsSaver.FOLDER + "/")
                            .open("result", item.id);
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي الحفظ"), tr("أُلغي الحفظ."));
                    }
                    return WorkService.Result.error(tr("تعذّر الحفظ"),
                            e.getMessage()).open("result", item.id);
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                toast(tr("بدأ الحفظ في الخلفية."));
            }
        });
    }

    private void shareResultTrack(final ResultStore.Item item,
                                  final boolean vocal) {
        final Context appContext = getApplicationContext();
        final OutFormats.Format format = chosenFormat();
        final int quality = prefs.bitrateQuality();
        final String desired = Names.outputName(item.name,
                vocal ? tr("صوت") : tr("موسيقى"), format.ext);
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.ENCODE, tr("جارٍ تجهيز الملف للمشاركة"),
                item.name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                try {
                    File source = vocal
                            ? effectiveVocalWav(appContext, item,
                                    progress, 0f, 0.15f)
                            : item.instrFile();
                    source = maybeNormalizeWav(appContext, item,
                            source, progress);
                    File staged = stageEncoded(appContext, source,
                            desired, format, quality,
                            progress, 0.15f, 1f);
                    WorkService.Result result = WorkService.Result.done(
                            tr("الملف جاهز للمشاركة"),
                            tr("انقر لاختيار تطبيق المشاركة."))
                            .open("result", item.id);
                    result.sharePath = staged.getAbsolutePath();
                    result.shareMime = mimeForName(staged.getName());
                    return result;
                } catch (IOException e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي التجهيز"), tr("أُلغي التجهيز."));
                    }
                    return WorkService.Result.error(
                            tr("تعذّر تجهيز الملف"), e.getMessage())
                            .open("result", item.id);
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                toast(tr("جارٍ تجهيز الملف للمشاركة في الخلفية."));
            }
        });
    }

    private void savePlainFile(final File source, final String name,
                               final String mime) {
        savePlainFile(source, name, mime, null);
    }

    /**
     * Saves an existing file (extracted audio, model export) through
     * the same save dialog; {@code onSaved} receives the display path.
     */
    private void savePlainFile(final File source, final String name,
                               final String mime,
                               final SaveChoice onSaved) {
        if (!DownloadsSaver.isSupported()) {
            queueSafSave(source, name, mime);
            return;
        }
        String ext = Names.extensionOf(name);
        SaveItem saveItem = new SaveItem(name, name,
                ext.isEmpty() ? mime : ext.toUpperCase(Locale.US),
                source.length());
        showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
            @Override public void onChoice(String[] names,
                                           SavePlan.Action[] actions) {
                startSavePlainFile(source, names[0], mime, actions[0],
                        onSaved);
            }
        });
    }

    private void startSavePlainFile(final File source, final String name,
                                    final String mime,
                                    final SavePlan.Action action,
                                    final SaveChoice onSaved) {
        final Context appContext = getApplicationContext();
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.ENCODE, tr("جارٍ الحفظ في مجلد التنزيلات"),
                name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                try {
                    progress.report(0.1f,
                            tr("جارٍ الحفظ في مجلد التنزيلات…"));
                    DownloadsSaver.Saved saved = DownloadsSaver.save(
                            appContext, source, name, mime, action);
                    progress.report(1f, tr("اكتمل"));
                    if (onSaved != null) {
                        onSaved.onChoice(
                                new String[]{saved.displayPath},
                                new SavePlan.Action[]{action});
                    }
                    return WorkService.Result.done(tr("اكتمل الحفظ"),
                            tr("حُفظ في ") + saved.displayPath);
                } catch (IOException e) {
                    return WorkService.Result.error(tr("تعذّر الحفظ"),
                            e.getMessage());
                }
            }

            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                toast(tr("بدأ الحفظ في الخلفية."));
            }
        });
    }

    // Legacy in-app encoding for Android 9 and older (SAF save picker).
    private void legacySaveResultTrack(final ResultStore.Item item,
                                       final boolean vocal,
                                       final String desiredName) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final Context appContext = getApplicationContext();
        final OutFormats.Format format = chosenFormat();
        final int quality = prefs.bitrateQuality();
        toast(tr("جارٍ الحفظ…"));
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File staged = stageEncoded(appContext,
                            vocal ? item.vocalFile() : item.instrFile(),
                            desiredName, format, quality,
                            noOpProgress(), 0f, 1f);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            queueSafSave(staged, staged.getName(),
                                    mimeForName(staged.getName()));
                        }
                    });
                } catch (final IOException e) {
                    ui.post(new Runnable() {
                        @Override public void run() { toast(e.getMessage()); }
                    });
                }
            }
        }, "save-track-legacy").start();
    }

    private void legacySaveBoth(final ResultStore.Item item,
                                final String vocalName,
                                final String instrName) {
        legacySaveResultTrack(item, true, vocalName);
        // Second file queues after the first picker via the SAF queue.
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                legacySaveResultTrack(item, false, instrName);
            }
        }, 400);
    }

    private WorkService.Progress noOpProgress() {
        return new WorkService.Progress() {
            @Override public void report(float fraction, String stage) {}
            @Override public void reportDetail(String detail) {}
            @Override public boolean isCancelled() { return false; }
        };
    }

    private void shareFile(File file, Uri uri, String mime) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(mime);
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, tr("مشاركة")));
        } catch (Exception e) {
            toast(tr("لم يتم العثور على تطبيق للمشاركة."));
        }
    }

    // ------------------------------------------------------------- player glue
    private void ensurePlayer() {
        if (player != null || currentItem == null) return;
        try {
            File vocalSource = currentItem.enhance != null
                    && currentItem.enhance.enabled && enhancePreviewAfter
                    && currentItem.enhancedVocalFile().isFile()
                    ? currentItem.enhancedVocalFile()
                    : currentItem.vocalFile();
            player = new MixerPlayer(vocalSource,
                    currentItem.instrFile(), new MixerPlayer.Listener() {
                @Override
                public void onPosition(final long frame, final long total) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (screen != Screen.RESULT || userSeeking) return;
                            if (seekBar != null && total > 0) {
                                seekBar.setProgress((int) (frame * 1000 / total));
                            }
                            if (timeCurrent != null) {
                                timeCurrent.setText(formatTime(
                                        frame * 1000 / Dsp.SAMPLE_RATE));
                            }
                            if (total > 0) {
                                syncResultWaves(frame / (float) total);
                            }
                            updateBurnOverlay(frame);
                        }
                    });
                }

                @Override
                public void onCompleted() {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            pauseResultVideo();
                            if (seekBar != null) seekBar.setProgress(1000);
                            syncResultWaves(1f);
                            updatePlayButton();
                        }
                    });
                }
            });
            if (timeTotal != null) {
                timeTotal.setText(formatTime(
                        player.totalFrames() * 1000 / Dsp.SAMPLE_RATE));
            }
            pushGains();
        } catch (IOException e) {
            toast(Strings.t("تعذّر فتح ملفات النتيجة."));
        }
    }

    private void togglePlay() {
        ensurePlayer();
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
            pauseResultVideo();
            clipPlaying = false;
            player.clearClipRange();
        } else {
            if (!clipPlaying) player.clearClipRange();
            pushGains();
            if (player.positionFrame() >= player.totalFrames()) {
                player.seekTo(0);
                seekResultVideo(0);
            }
            player.play();
            startResultVideoSync();
        }
        updatePlayButton();
    }

    private void updatePlayButton() {
        if (playButton != null) {
            boolean playing = player != null && player.isPlaying();
            playButton.setImageResource(playing
                    ? R.drawable.ic_pause : R.drawable.ic_play);
            playButton.setContentDescription(
                    tr(playing ? "إيقاف" : "تشغيل"));
        }
    }

    private void stopPlayer() {
        resultWaveGen++;
        releaseResultVideo();
        stopMixerOnly();
    }

    /** Releases only the mix audio (video preview stays, v1.8). */
    private void stopMixerOnly() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    // ------------------------------------------------- lyrics (v1.6)
    private volatile WhisperEngine activeLyricsEngine;

    private void showLyricsHome() {
        screen = Screen.LYRICS_HOME;
        stopPlayer();
        releaseLyricsPlayer();
        leavePrepare();
        LinearLayout content = headerWithBack(Strings.t("الرئيسية"),
                Strings.t("الكلمات"));
        content.addView(text(Strings.t("ضع فيديو أو أغنية، وتظهر الكلمات أسفله متزامنة بالعربية أو الإنجليزية، دون اتصال بالإنترنت."),
                14, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        content.addView(lyricsModelCard(), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16));
        content.addView(text(Strings.t("لغة الكلمات"), 16, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        String lang = prefs.lyricsLanguage();
        int langIndex = "ar".equals(lang) ? 0 : "en".equals(lang) ? 1 : 2;
        content.addView(segmented(new String[]{
                        Strings.t("العربية"), Strings.t("الإنجليزية"),
                        Strings.t("اكتشاف تلقائي")}, langIndex,
                new SegmentPick() {
                    @Override public void onPick(int index) {
                        prefs.setLyricsLanguage(index == 0 ? "ar"
                                : index == 1 ? "en" : "auto");
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        // v1.7 isolate-first accuracy option.
        LinearLayout isolateCard = card();
        LinearLayout isolateRow = row();
        isolateRow.addView(text(Strings.t(
                "تحسين الدقة بعزل الصوت أولًا"), 16, cText, true),
                weightLp());
        if (prefs.lyricsIsolateFirst()) {
            ImageView check = new ImageView(this);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(cAccent);
            isolateRow.addView(check, lp(dp(24), dp(24)));
        }
        isolateCard.addView(isolateRow);
        isolateCard.addView(text(Strings.t(
                "يعزل صوت المغني عن الموسيقى ثم يستخرج الكلمات منه، فتقل الأخطاء غالبًا، لكنه أبطأ."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        if (prefs.lyricsIsolateFirst()
                && !modelManager.isPresent()) {
            isolateCard.addView(text(Strings.t(
                    "نموذج العزل غير منزّل بعد. نزّله يدويًا من الإعدادات أولًا، ولن يُنزَّل تلقائيًا."),
                    13, cDanger, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 6));
            Button setup = plainButton(Strings.t(
                    "تنزيل نموذج العزل من الإعدادات"), cAccent);
            setup.setTypeface(Typeface.DEFAULT_BOLD);
            setup.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showSettings();
                }
            });
            isolateCard.addView(setup);
        }
        isolateCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs.setLyricsIsolateFirst(
                        !prefs.lyricsIsolateFirst());
                showLyricsHome();
            }
        });
        content.addView(isolateCard, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14));
        Button choose = primaryButton(
                Strings.t("اختر فيديو أو أغنية"));
        choose.setTextSize(17);
        choose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!lyricsModelVerified) {
                    toast(tr("جهّز نموذج الكلمات أولًا من البطاقة أعلاه."));
                    return;
                }
                pickLyricsFile();
            }
        });
        content.addView(choose, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        content.addView(text(Strings.t("الغناء أصعب من الكلام، فالكلمات وتوقيت كل كلمة تقريبيان ويمكنك تعديل أي سطر. يعمل الاستخراج كله على هاتفك، ولا تُرفع ملفاتك أبدًا."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        List<LyricsStore.Item> items = lyricsStore.list();
        if (!items.isEmpty()) {
            content.addView(text(Strings.t("كلمات سابقة"), 20, cText, true),
                    lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 22));
            LinearLayout listCard = column();
            listCard.setBackground(cardBackground());
            for (int i = 0; i < items.size(); i++) {
                final LyricsStore.Item item = items.get(i);
                LinearLayout row = row();
                row.setPadding(dp(16), dp(12), dp(8), dp(12));
                LinearLayout texts = column();
                TextView name = text(Names.baseName(item.name), 16,
                        cText, false);
                name.setMaxLines(1);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                texts.addView(name);
                texts.addView(text(item.lines.size() + " "
                        + Strings.t("سطر كلمات") + "  •  "
                        + formatTime(item.durationMs)
                        + (item.complete ? ""
                                : "  •  " + Strings.t("غير مكتمل")),
                        13, item.complete ? cSecondary : cDanger,
                        false));
                row.addView(texts, weightLp());
                Button delete = plainButton(Strings.t("حذف"), cDanger);
                delete.setTextSize(14);
                delete.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        confirmDeleteRecent(item);
                    }
                });
                row.addView(delete);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showLyricsPlayer(item);
                    }
                });
                listCard.addView(row);
                if (i < items.size() - 1) listCard.addView(separator());
            }
            content.addView(listCard, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        }
        setContent(content);
    }

    /** Lyrics model card, shared by the lyrics page and Settings. */
    private LinearLayout lyricsModelCard() {
        LinearLayout card = card();
        final LyricsModelInfo.Variant variant =
                LyricsModelInfo.variant(prefs.lyricsVariant());
        card.addView(text(Strings.t("نموذج الكلمات"), 16, cText, true));
        WorkService.Job job = WorkService.currentJob();
        boolean busy = job != null && job.state.isRunning()
                && (job.kind == WorkState.Kind.DOWNLOAD
                || job.kind == WorkState.Kind.MODEL_FILE);
        if (busy) {
            card.addView(text(job.title + "…", 15, cText, false),
                    lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 6));
            ProgressBar bar = new ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgressTintList(ColorStateList.valueOf(cAccent));
            bar.setProgress(Math.round(job.state.fraction() * 1000));
            bar.setTag("modelBar");
            card.addView(bar, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10));
            TextView pct = text("", 14, cSecondary, false);
            pct.setTag("modelPct");
            card.addView(pct, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            Button cancel = plainButton(Strings.t("إلغاء"), cDanger);
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    lyricsModelManager.cancel();
                    modelManager.cancelDownload();
                    modelManager.cancelArchive();
                }
            });
            card.addView(cancel, lpMargins(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            return card;
        }
        card.addView(segmented(new String[]{
                        Strings.t("صغير سريع"),
                        Strings.t("أدق (موصى به)")},
                LyricsModelInfo.VARIANT_SMALL.equals(variant.id) ? 0 : 1,
                new SegmentPick() {
                    @Override public void onPick(int index) {
                        prefs.setLyricsVariant(index == 0
                                ? LyricsModelInfo.VARIANT_SMALL
                                : LyricsModelInfo.VARIANT_ACCURATE);
                        lyricsModelVerified = false;
                        checkLyricsModelInBackground();
                        if (screen == Screen.LYRICS_HOME) {
                            showLyricsHome();
                        } else if (screen == Screen.SETTINGS) {
                            showSettings();
                        }
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        card.addView(text(Strings.t("الحجم الكلي") + ": "
                        + formatSize(variant.totalSize()) + "  •  "
                        + (LyricsModelInfo.VARIANT_SMALL.equals(variant.id)
                                ? Strings.t("أصغر وأسرع، وعربيته أضعف.")
                                : Strings.t("أدق خصوصًا في العربية.")),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        if (lyricsModelVerified) {
            card.addView(text(Strings.t("النموذج جاهز، ويعمل دون اتصال بالإنترنت."),
                    14, cSuccess, true), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
            card.addView(separator());
            card.addView(modelActionRow(
                    Strings.t("تصدير نموذج الكلمات مضغوطًا (الحفظ في مجلد التنزيلات)"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            exportLyricsModel(false);
                        }
                    }));
            card.addView(modelActionRow(
                    Strings.t("مشاركة نموذج الكلمات المضغوط مع صديق"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            exportLyricsModel(true);
                        }
                    }));
            card.addView(modelActionRow(
                    Strings.t("استرداد/استيراد نموذج الكلمات من ملف"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            pickLyricsModelFile();
                        }
                    }));
            card.addView(modelActionRow(
                    Strings.t("حذف نموذج الكلمات من الجهاز"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            confirmDeleteLyricsModel();
                        }
                    }));
        } else if (lyricsModelChecking) {
            card.addView(text(Strings.t("جارٍ التحقق من نموذج الكلمات…"),
                    14, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        } else {
            long downloaded = lyricsModelManager.downloadedBytes(variant);
            long missing = lyricsModelManager.missingBytes(variant);
            boolean incompatible = lyricsModelManager
                    .encoderNeedsReplace(variant);
            card.addView(text(incompatible
                    ? Strings.t("ملف نموذج الكلمات الموجود على الجهاز غير متوافق مع هذا الهاتف. الملفات السليمة تبقى كما هي، ويُنزَّل الملف المتوافق فقط بضغطة منك.")
                    : Strings.t("يُنزَّل مرة واحدة فقط بضغطة منك، وبعد ذلك تعمل الكلمات دون اتصال بالإنترنت. أو استورده من ملف مضغوط أرسله إليك صديق."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
            if (downloaded > 0 && missing > 0) {
                card.addView(text(Strings.t("المتبقي للتنزيل") + ": "
                                + missing + " "
                                + Strings.t("بايت") + " ("
                                + formatSize(missing) + ")",
                        13, cSecondary, false), lpMargins(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            }
            Button download = primaryButton(downloaded > 0
                    ? Strings.t("استئناف تنزيل نموذج الكلمات") + " ("
                            + formatSize(missing) + ")"
                    : Strings.t("تنزيل نموذج الكلمات") + " ("
                            + formatSize(variant.totalSize()) + ")");
            download.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    startLyricsModelDownload();
                }
            });
            card.addView(download, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12));
            card.addView(modelActionRow(
                    Strings.t("استرداد/استيراد نموذج الكلمات من ملف"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            pickLyricsModelFile();
                        }
                    }));
        }
        return card;
    }

    private void checkLyricsModelInBackground() {
        final LyricsModelInfo.Variant variant =
                LyricsModelInfo.variant(prefs.lyricsVariant());
        if (!lyricsModelManager.isPresent(variant)) {
            lyricsModelVerified = false;
            return;
        }
        lyricsModelChecking = true;
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = lyricsModelManager.verify(variant);
                lyricsModelChecking = false;
                lyricsModelVerified = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!ok && lyricsModelManager.isPresent(variant)) {
                            lyricsModelManager.delete(variant);
                            toast(Strings.t("نموذج الكلمات الموجود تالف فحُذف. جهّزه من قسم الكلمات."));
                        }
                        if (screen == Screen.LYRICS_HOME) {
                            showLyricsHome();
                        } else if (screen == Screen.SETTINGS) {
                            showSettings();
                        }
                    }
                });
            }
        }, "lyrics-model-verify").start();
    }

    /** Adapts lyrics-model callbacks to a WorkService job body. */
    private abstract static class LyricsModelBody
            implements WorkService.Body {
        WorkService.Progress progress;
        WorkService.Result result;

        LyricsModelManager.Listener listener(final String doneTitle,
                                             final String doneMessage) {
            return new LyricsModelManager.Listener() {
                @Override public void onProgress(long done, long total) {
                    if (progress != null && total > 0) {
                        progress.report((float) done / (float) total,
                                null);
                    }
                }
                @Override public void onDone() {
                    result = WorkService.Result.done(doneTitle,
                            doneMessage).open("lyrics_home", null);
                }
                @Override public void onError(String message) {
                    result = WorkService.Result.error(
                            Strings.t("حدث خطأ"), message)
                            .open("lyrics_home", null);
                }
                @Override public void onCancelled() {
                    result = WorkService.Result.cancelled(
                            Strings.t("أُلغي العمل"),
                            Strings.t("أُلغي العمل."))
                            .open("lyrics_home", null);
                }
            };
        }
    }

    private void startLyricsModelDownload() {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final LyricsModelInfo.Variant variant =
                LyricsModelInfo.variant(prefs.lyricsVariant());
        final LyricsModelBody body = new LyricsModelBody() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                this.progress = progress;
                progress.report(0.01f,
                        tr("جارٍ تنزيل نموذج الكلمات…"));
                lyricsModelManager.download(variant, listener(
                        tr("اكتمل تنزيل نموذج الكلمات"),
                        tr("أصبح نموذج الكلمات جاهزًا")));
                if (result != null
                        && result.status == WorkState.Status.DONE) {
                    lyricsModelVerified = true;
                }
                return result;
            }
            @Override public void onCancel() {
                lyricsModelManager.cancel();
            }
        };
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.DOWNLOAD, tr("تنزيل نموذج الكلمات"),
                tr("نموذج الكلمات"), body);
        submitWork(job, new Runnable() {
            @Override public void run() { refreshForWorkState(); }
        });
    }

    private void exportLyricsModel(final boolean share) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        if (!share && DownloadsSaver.isSupported()) {
            String desired = tr("نموذج-الكلمات.zip");
            LyricsModelInfo.Variant variant =
                    LyricsModelInfo.variant(prefs.lyricsVariant());
            SaveItem saveItem = new SaveItem(
                    Strings.t("نموذج الكلمات"), desired, "ZIP",
                    variant.totalSize());
            showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
                @Override public void onChoice(String[] names,
                                               SavePlan.Action[] actions) {
                    startExportLyricsModel(false, names[0], actions[0]);
                }
            });
            return;
        }
        startExportLyricsModel(share, null, null);
    }

    private void startExportLyricsModel(final boolean share,
                                        final String saveName,
                                        final SavePlan.Action saveAction) {
        final Context appContext = getApplicationContext();
        final LyricsModelInfo.Variant variant =
                LyricsModelInfo.variant(prefs.lyricsVariant());
        final File zipFile = new File(shareDir(appContext),
                saveName != null ? saveName : tr("نموذج-الكلمات.zip"));
        final LyricsModelBody body = new LyricsModelBody() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                this.progress = progress;
                progress.report(0.02f,
                        tr("جارٍ تجهيز ملف نموذج الكلمات المضغوط…"));
                lyricsModelManager.exportZip(variant, zipFile, listener(
                        tr("أصبح ملف نموذج الكلمات جاهزًا"),
                        share ? tr("انقر لاختيار تطبيق المشاركة.")
                                : tr("جارٍ الحفظ في مجلد التنزيلات…")));
                if (result == null
                        || result.status != WorkState.Status.DONE) {
                    return result;
                }
                if (share || !DownloadsSaver.isSupported()) {
                    result.sharePath = zipFile.getAbsolutePath();
                    result.shareMime = "application/zip";
                    return result;
                }
                try {
                    DownloadsSaver.Saved saved = DownloadsSaver.save(
                            appContext, zipFile, zipFile.getName(),
                            "application/zip",
                            saveAction != null ? saveAction
                                    : SavePlan.Action.SAVE);
                    result.message = tr("حُفظ في ") + saved.displayPath;
                } catch (IOException e) {
                    return WorkService.Result.error(tr("تعذّر الحفظ"),
                            e.getMessage()).open("lyrics_home", null);
                }
                return result;
            }
            @Override public void onCancel() {
                lyricsModelManager.cancel();
            }
        };
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.MODEL_FILE,
                tr("تجهيز ملف نموذج الكلمات المضغوط"),
                zipFile.getName(), body);
        submitWork(job, new Runnable() {
            @Override public void run() { refreshForWorkState(); }
        });
    }

    private void pickLyricsModelFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/zip", "application/x-zip-compressed",
                "application/octet-stream"});
        try {
            startActivityForResult(intent, REQ_IMPORT_LYRICS_MODEL);
        } catch (Exception e) {
            toast(tr("لم يتم العثور على تطبيق ملفات لفتح المنتقي."));
        }
    }

    private void startImportLyricsModel(final Uri uri) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final Context appContext = getApplicationContext();
        final LyricsModelBody body = new LyricsModelBody() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                this.progress = progress;
                progress.report(0.02f,
                        tr("جارٍ استيراد نموذج الكلمات والتحقق منه…"));
                final File copy = new File(appContext.getCacheDir(),
                        "import-lyrics-model.zip");
                try {
                    InputStream in = appContext.getContentResolver()
                            .openInputStream(uri);
                    if (in == null) {
                        throw new IOException(
                                tr("تعذّرت قراءة الملف المختار."));
                    }
                    OutputStream out = new FileOutputStream(copy);
                    try {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (progress.isCancelled()) {
                                throw new IOException("cancelled");
                            }
                            out.write(buf, 0, n);
                        }
                    } finally {
                        in.close();
                        out.close();
                    }
                } catch (IOException e) {
                    //noinspection ResultOfMethodCallIgnored
                    copy.delete();
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي الاستيراد"), tr("أُلغي الاستيراد."))
                                .open("lyrics_home", null);
                    }
                    return WorkService.Result.error(tr("تعذّر الاستيراد"),
                            e.getMessage()).open("lyrics_home", null);
                }
                final WorkService.Progress outer = progress;
                LyricsModelManager.Listener base = listener(
                        tr("اكتمل استيراد نموذج الكلمات"),
                        tr("تم استيراد نموذج الكلمات وأصبح جاهزًا"));
                lyricsModelManager.importZip(copy,
                        new LyricsModelManager.Listener() {
                    @Override public void onProgress(long done,
                                                     long total) {
                        if (total > 0) {
                            outer.report(0.3f + 0.7f
                                    * Math.min(1f, (float) done / total),
                                    null);
                        }
                    }
                    @Override public void onDone() { base.onDone(); }
                    @Override public void onError(String m) {
                        base.onError(m);
                    }
                    @Override public void onCancelled() {
                        base.onCancelled();
                    }
                });
                //noinspection ResultOfMethodCallIgnored
                copy.delete();
                if (result != null
                        && result.status == WorkState.Status.DONE
                        && lyricsModelManager.lastImported != null) {
                    prefs.setLyricsVariant(
                            lyricsModelManager.lastImported);
                    lyricsModelVerified = true;
                }
                return result;
            }
            @Override public void onCancel() {
                lyricsModelManager.cancel();
            }
        };
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.MODEL_FILE,
                tr("استيراد نموذج الكلمات والتحقق منه"),
                displayName(uri), body);
        submitWork(job, new Runnable() {
            @Override public void run() { refreshForWorkState(); }
        });
    }

    private void confirmDeleteLyricsModel() {
        final LyricsModelInfo.Variant variant =
                LyricsModelInfo.variant(prefs.lyricsVariant());
        dialogBuilder()
                .setTitle(Strings.t("حذف نموذج الكلمات؟"))
                .setMessage(Strings.t("ستحتاج إلى تنزيله أو استيراده من جديد (")
                        + formatSize(variant.totalSize())
                        + Strings.t(") قبل استخراج كلمات أخرى."))
                .setPositiveButton(Strings.t("حذف"),
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d,
                                                  int w) {
                        lyricsModelManager.delete(variant);
                        lyricsModelVerified = false;
                        refreshForWorkState();
                    }
                })
                .setNegativeButton(Strings.t("إلغاء"), null)
                .show();
    }

    /**
     * Starts lyrics extraction in the background. Recognition runs
     * on {@code recognitionUri} (the isolated vocals when coming
     * from a result, for accuracy); playback uses
     * {@code displayUri} (the original video when there is one).
     */
    private void startLyrics(final Uri recognitionUri,
                             final String name,
                             final Uri displayUri,
                             final ResultStore.Item fromResult) {
        boolean isolate = prefs.lyricsIsolateFirst()
                && fromResult == null;
        if (isolate && !modelManager.isPresent()) {
            toast(tr("نموذج العزل غير منزّل بعد. نزّله يدويًا من الإعدادات أولًا، ولن يُنزَّل تلقائيًا."));
            showSettings();
            return;
        }
        startLyricsJob(null, recognitionUri, name, displayUri,
                fromResult, null, isolate);
    }

    /** Resumes a partial lyrics item from its saved window. */
    private void resumeLyrics(final LyricsStore.Item item) {
        String recog = item.recognitionUri != null
                && !item.recognitionUri.isEmpty()
                ? item.recognitionUri : item.sourceUri;
        if (recog == null || recog.isEmpty()) {
            toast(tr("تعذّر العثور على الملف الأصلي للاستئناف."));
            return;
        }
        Uri display = item.sourceUri != null
                && !item.sourceUri.isEmpty()
                ? Uri.parse(item.sourceUri) : Uri.parse(recog);
        startLyricsJob(item, Uri.parse(recog), item.name, display,
                null, null, item.isolateFirst && !item.isolatedDone);
    }

    /**
     * Starts or resumes lyrics extraction in the background (v1.6.1).
     * A partial item is created before work begins and every
     * finished window is saved immediately, so a failure, a cancel,
     * or the system killing the process never loses completed
     * lines. A heavy failure is retried once with lighter settings;
     * a final failure opens the partial item with a persistent,
     * readable error and resume/copy-diagnostics actions.
     */
    /**
     * RMS energy per 100 ms of the raw stereo float file, for
     * sync calibration onsets. Null when unreadable (calibration
     * then repairs density only).
     */
    private float[] energyProfile(File rawFile, long durationMs) {
        if (durationMs <= 0) return null;
        int frames = (int) Math.min(12000,
                (durationMs + 99) / 100);
        float[] profile = new float[Math.max(1, frames)];
        java.io.RandomAccessFile raw = null;
        try {
            raw = new java.io.RandomAccessFile(rawFile, "r");
            long framesPerBin = Dsp.SAMPLE_RATE / 10;
            byte[] buf = new byte[8192 * 8];
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int bin = 0; bin < profile.length; bin++) {
                raw.seek(bin * framesPerBin * 8L);
                double sumSq = 0;
                long count = 0;
                long remaining = framesPerBin;
                while (remaining > 0) {
                    int want = (int) Math.min(8192, remaining);
                    int read = 0;
                    while (read < want * 8) {
                        int n = raw.read(buf, read,
                                want * 8 - read);
                        if (n < 0) break;
                        read += n;
                    }
                    int got = read / 8;
                    if (got <= 0) break;
                    bb.position(0);
                    java.nio.FloatBuffer fb = bb.asFloatBuffer();
                    for (int i = 0; i < got; i++) {
                        double mono = (fb.get(i * 2)
                                + fb.get(i * 2 + 1)) * 0.5;
                        sumSq += mono * mono;
                        count++;
                    }
                    remaining -= got;
                    if (got < want) break;
                }
                profile[bin] = count > 0
                        ? (float) Math.sqrt(sumSq / count) : 0f;
            }
            return profile;
        } catch (IOException e) {
            return null;
        } finally {
            if (raw != null) {
                try { raw.close(); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Re-calibrates a saved item's sync from its audio energy
     * (v1.7.1), without re-extracting: for items made by v1.7
     * whose first lines race ahead of the singer. Uses the
     * isolated vocals when that is what recognition ran on.
     */
    private void fixLyricsSync(final LyricsStore.Item item) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final String recog = item.isolatedDone
                && item.recognitionUri != null
                && !item.recognitionUri.isEmpty()
                ? item.recognitionUri : item.sourceUri;
        if (recog == null || recog.isEmpty()) {
            toast(tr("تعذّر العثور على الملف الأصلي للاستئناف."));
            return;
        }
        final Context appContext = getApplicationContext();
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.LYRICS, tr("جارٍ إصلاح التزامن"),
                item.name, new WorkService.Body() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                File rawFile = new File(appContext.getCacheDir(),
                        "lyrics-sync-raw.f32");
                try {
                    progress.report(0.1f,
                            tr("جارٍ قراءة الملف…"));
                    AudioDecoder.Result decoded = AudioDecoder.decode(
                            appContext, Uri.parse(recog), rawFile,
                            decoderProgress(progress, 0.1f, 0.8f,
                                    tr("جارٍ قراءة الملف…")));
                    if (progress.isCancelled()) {
                        throw new IOException("cancelled");
                    }
                    long durationMs = item.durationMs > 0
                            ? item.durationMs : decoded.durationMs;
                    progress.report(0.9f,
                            tr("جارٍ معايرة تزامن الكلمات…"));
                    item.lines = Lyrics.calibrate(item.lines,
                            energyProfile(rawFile, durationMs),
                            100, durationMs);
                    item.syncCalibrated = true;
                    lyricsStore.save(item);
                    return WorkService.Result.done(
                            tr("اكتمل إصلاح التزامن"),
                            tr("عُيّرت بدايات الأسطر على بداية الغناء الفعلية."))
                            .open("lyrics", item.id);
                } catch (Throwable e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي إصلاح التزامن"),
                                tr("أُلغي إصلاح التزامن."))
                                .open("lyrics", item.id);
                    }
                    return WorkService.Result.error(
                            tr("تعذّر إصلاح التزامن"),
                            tr("تعذّرت قراءة هذا الملف. استخدم ملفًا آخر أو صيغة أخرى."))
                            .open("lyrics", item.id);
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    rawFile.delete();
                }
            }
            @Override public void onCancel() {}
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                showProcessingForCurrentJob();
            }
        });
    }

    /** RMS/peak check so silent gaps are not re-recognized. */
    private boolean gapHasEnergy(File rawFile, long startMs,
                                 long endMs) {
        java.io.RandomAccessFile raw = null;
        try {
            raw = new java.io.RandomAccessFile(rawFile, "r");
            long startFrame = Math.max(0,
                    startMs * Dsp.SAMPLE_RATE / 1000L);
            long frames = Math.max(0, (endMs - startMs)
                    * Dsp.SAMPLE_RATE / 1000L);
            raw.seek(startFrame * 8L);
            byte[] buf = new byte[8192 * 8];
            double sumSq = 0;
            double peak = 0;
            long count = 0;
            long remaining = frames;
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            while (remaining > 0) {
                int want = (int) Math.min(8192, remaining);
                int read = 0;
                while (read < want * 8) {
                    int n = raw.read(buf, read, want * 8 - read);
                    if (n < 0) break;
                    read += n;
                }
                int got = read / 8;
                if (got <= 0) break;
                bb.position(0);
                java.nio.FloatBuffer fb = bb.asFloatBuffer();
                for (int i = 0; i < got * 2; i++) {
                    double v = fb.get(i);
                    sumSq += v * v;
                    peak = Math.max(peak, Math.abs(v));
                    count++;
                }
                remaining -= got;
                if (got < want) break;
            }
            if (count == 0) return false;
            double rms = Math.sqrt(sumSq / count);
            return rms > 0.008 && peak > 0.04;
        } catch (IOException e) {
            return false;
        } finally {
            if (raw != null) {
                try { raw.close(); } catch (IOException ignored) {}
            }
        }
    }

    /** Re-extracts the same item with a forced language. */
    private void reextractLyrics(final LyricsStore.Item item,
                                 String language) {
        String recog = item.recognitionUri != null
                && !item.recognitionUri.isEmpty()
                ? item.recognitionUri : item.sourceUri;
        if (recog == null || recog.isEmpty()) {
            toast(tr("تعذّر العثور على الملف الأصلي للاستئناف."));
            return;
        }
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        item.lines = new ArrayList<Lyrics.Line>();
        item.nextWindow = 0;
        item.complete = false;
        item.syncCalibrated = false;
        item.detectedLanguage = "";
        try { lyricsStore.save(item); } catch (IOException ignored) {}
        Uri display = item.sourceUri != null
                && !item.sourceUri.isEmpty()
                ? Uri.parse(item.sourceUri) : Uri.parse(recog);
        startLyricsJob(item, Uri.parse(recog), item.name, display,
                null, language,
                item.isolateFirst && !item.isolatedDone);
    }

    private void startLyricsJob(final LyricsStore.Item existing,
                                final Uri recognitionUri,
                                final String name,
                                final Uri displayUri,
                                final ResultStore.Item fromResult,
                                final String forcedLanguage,
                                final boolean isolateFirst) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final Context appContext = getApplicationContext();
        final LyricsModelInfo.Variant variant = existing != null
                && existing.variant != null
                && !existing.variant.isEmpty()
                ? LyricsModelInfo.variant(existing.variant)
                : LyricsModelInfo.variant(prefs.lyricsVariant());
        final String language = forcedLanguage != null
                ? forcedLanguage
                : existing != null ? existing.language
                : prefs.lyricsLanguage();
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.LYRICS, tr("جارٍ استخراج الكلمات"),
                name, new WorkService.Body() {
            private LyricsStore.Item item = existing;
            private String stage = "model";
            private float recogBase = 0.15f;

            @Override public WorkService.Result run(
                    final WorkService.Progress progress) {
                File rawFile = new File(appContext.getCacheDir(),
                        "lyrics-raw.f32");
                try {
                    if (item == null) {
                        AudioDecoder.Probe displayProbe = null;
                        try {
                            displayProbe = AudioDecoder.probe(
                                    appContext, displayUri);
                        } catch (IOException ignored) {
                        }
                        boolean hasVideo = displayProbe != null
                                && displayProbe.hasVideo;
                        long durationMs = displayProbe != null
                                ? displayProbe.durationMs : 0;
                        if (fromResult != null) {
                            hasVideo = fromResult.hasVideo;
                            durationMs = fromResult.durationMs;
                        }
                        if (durationMs > 20 * 60 * 1000L) {
                            return WorkService.Result.error(
                                    tr("تعذّر استخراج الكلمات"),
                                    tr("المقطع أطول من 20 دقيقة. قصّه من شاشة التجهيز وحاول من جديد."))
                                    .open("lyrics_home", null);
                        }
                        item = lyricsStore.createPartial(name,
                                displayUri != null
                                        ? displayUri.toString() : "",
                                recognitionUri != null
                                        ? recognitionUri.toString()
                                        : "",
                                hasVideo, durationMs, language,
                                variant.id);
                    }
                    item.complete = false;
                    item.language = language;
                    if (isolateFirst) item.isolateFirst = true;
                    item.errorStage = "";
                    item.errorCause = "";
                    item.errorMessage = "";
                    item.errorDetail = "";
                    item.errorTech = "";
                    lyricsStore.save(item);

                    // Model integrity before any heavy work: exact
                    // sizes first, then the full checksum. Repair is
                    // manual only; nothing downloads by itself.
                    stage = "model";
                    progress.report(0.01f,
                            tr("جارٍ التحقق من نموذج الكلمات…"));
                    if (!lyricsModelManager.isPresent(variant)
                            || !lyricsModelManager.verify(variant)) {
                        lyricsModelVerified = false;
                        return fail(progress,
                                LyricsRecovery.Cause.MODEL,
                                new IOException(tr("نموذج الكلمات ناقص أو تالف.")));
                    }
                    lyricsModelVerified = true;
                    if (progress.isCancelled()) {
                        throw new IOException("cancelled");
                    }

                    stage = "read";
                    progress.report(0.02f, tr("جارٍ قراءة الملف…"));
                    AudioDecoder.Result decoded = AudioDecoder.decode(
                            appContext, recognitionUri, rawFile,
                            decoderProgress(progress, 0.02f, 0.15f,
                                    tr("جارٍ قراءة الملف…")));
                    if (progress.isCancelled()) {
                        throw new IOException("cancelled");
                    }
                    if (isolateFirst && !item.isolatedDone) {
                        stage = "model";
                        if (!modelManager.isPresent()
                                || !modelManager.verify()) {
                            modelVerified = false;
                            return fail(progress,
                                    LyricsRecovery.Cause.MODEL,
                                    new IOException(tr("نموذج العزل ناقص أو تالف. جهّزه من الإعدادات.")));
                        }
                        stage = "isolate";
                        progress.report(0.15f, tr(
                                "جارٍ عزل الصوت لتحسين دقة الكلمات…"));
                        File vocalWav = new File(item.dir,
                                "isolated-vocals.wav");
                        File instrWav = new File(appContext
                                .getCacheDir(), "lyrics-instr.wav");
                        Separator separator = new Separator();
                        activeSeparator = separator;
                        try {
                            separator.separate(rawFile,
                                    decoded.frames,
                                    modelManager.modelFile(),
                                    vocalWav, instrWav, false,
                                    new Separator.Progress() {
                                @Override public void onProgress(
                                        float f) {
                                    progress.report(0.15f + f * 0.28f,
                                            tr("جارٍ عزل الصوت لتحسين دقة الكلمات…"));
                                }
                                @Override public void onChunk(
                                        int done, int total) {
                                    progress.reportDetail(
                                            tr("المقطع ") + done
                                                    + tr(" من ")
                                                    + total);
                                }
                            });
                        } finally {
                            activeSeparator = null;
                            //noinspection ResultOfMethodCallIgnored
                            instrWav.delete();
                        }
                        if (progress.isCancelled()) {
                            throw new IOException("cancelled");
                        }
                        // Recognition now runs on isolated vocals;
                        // playback stays on the original displayUri.
                        decoded = AudioDecoder.decode(appContext,
                                Uri.fromFile(vocalWav), rawFile,
                                decoderProgress(progress, 0.43f,
                                        0.45f, tr("جارٍ قراءة الملف…")));
                        item.recognitionUri =
                                Uri.fromFile(vocalWav).toString();
                        item.isolatedDone = true;
                        recogBase = 0.45f;
                        lyricsStore.save(item);
                    }
                    if (item.durationMs <= 0) {
                        item.durationMs = decoded.durationMs;
                    }
                    item.totalWindows = LyricsRecovery.windowCount(
                            decoded.frames, 30);
                    if (item.nextWindow > item.totalWindows) {
                        item.nextWindow = item.totalWindows;
                    }
                    lyricsStore.save(item);
                    progress.reportDetail(WhisperEngine.windowDetail(
                            item.nextWindow, item.totalWindows));

                    LyricsRecovery.SessionProfile profile =
                            LyricsRecovery.SessionProfile.XNNPACK;
                    while (true) {
                        stage = "model";
                        WhisperEngine engine = null;
                        try {
                            engine = new WhisperEngine(variant,
                                    lyricsModelManager, profile);
                        } catch (IOException e) {
                            // Vocabulary/model load failure: walk
                            // the same profile chain, then report.
                            LyricsRecovery.Cause cause =
                                    LyricsRecovery.classify(e);
                            if (LyricsRecovery.shouldRetryProfile(
                                    cause, profile)) {
                                profile = LyricsRecovery
                                        .nextProfile(profile);
                                continue;
                            }
                            return fail(progress, cause, e);
                        }
                        activeLyricsEngine = engine;
                        stage = "decoder";
                        progress.report(recogBase
                                        + (0.97f - recogBase)
                                        * item.nextWindow
                                        / Math.max(1,
                                                item.totalWindows),
                                tr("جارٍ استخراج الكلمات على هاتفك…"));
                        try {
                            engine.transcribe(rawFile, decoded.frames,
                                    language, item.nextWindow,
                                    new WhisperEngine.Progress() {
                                @Override public void onProgress(
                                        float f, String detail) {
                                    progress.report(recogBase + f * (0.97f - recogBase),
                                            tr("جارٍ استخراج الكلمات على هاتفك…"));
                                    if (detail != null) {
                                        progress.reportDetail(detail);
                                    }
                                }
                                @Override public boolean isCancelled() {
                                    return progress.isCancelled();
                                }
                                @Override public void onWindowDone(
                                        int window, int total,
                                        List<Lyrics.Line> segments) {
                                    try {
                                        item.lines = LyricsRecovery
                                                .mergeLines(item.lines,
                                                Lyrics.fromSegments(
                                                        segments,
                                                        item.durationMs));
                                        item.nextWindow = window + 1;
                                        item.totalWindows = total;
                                        lyricsStore.save(item);
                                    } catch (IOException ignored) {
                                        // Next window save retries;
                                        // lines also stay in memory.
                                    }
                                }
                            });
                            if (!engine.detectedLanguage().isEmpty()) {
                                item.detectedLanguage =
                                        engine.detectedLanguage();
                            }
                            break;
                        } catch (WhisperEngine.Failure failure) {
                            if (progress.isCancelled()) {
                                throw new IOException("cancelled");
                            }
                            item.nextWindow = failure.window;
                            item.totalWindows = failure.totalWindows;
                            try { lyricsStore.save(item); }
                            catch (IOException ignored) {}
                            stage = failure.stage;
                            if (LyricsRecovery.shouldRetryProfile(
                                    failure.cause, profile)) {
                                profile = LyricsRecovery
                                        .nextProfile(profile);
                                stage = "retry";
                                progress.reportDetail(
                                        WhisperEngine.windowDetail(
                                                failure.window,
                                                failure.totalWindows));
                                progress.report(progressFraction(item),
                                        tr("حدثت مشكلة، وتجري إعادة المحاولة بإعدادات أخف…"));
                                continue;
                            }
                            return fail(progress, failure.cause,
                                    failure.getCause() != null
                                            ? failure.getCause()
                                            : failure);
                        } finally {
                            activeLyricsEngine = null;
                        }
                    }
                    // Gap recovery: re-recognize long stretches
                    // between lines (fixed windows can skip sung
                    // phrases at boundaries or under loud music).
                    stage = "gap";
                    java.util.List<long[]> gapList = Lyrics
                            .coverageCandidates(item.lines,
                                    item.durationMs);
                    // Long candidates split into overlapping
                    // chunks so no sung stretch is left outside
                    // a recognition window.
                    java.util.List<long[]> chunked =
                            new ArrayList<long[]>();
                    for (long[] c : gapList) {
                        long at = c[0];
                        while (true) {
                            long end = Math.min(c[1], at + 24000);
                            chunked.add(new long[]{at, end});
                            if (end >= c[1]) break;
                            at += 20000;
                        }
                    }
                    gapList = chunked;
                    int gapDone = 0;
                    for (long[] gap : gapList) {
                        if (gapDone >= 24) break;
                        if (progress.isCancelled()) {
                            throw new IOException("cancelled");
                        }
                        if (!gapHasEnergy(rawFile, gap[0], gap[1])) {
                            continue;
                        }
                        gapDone++;
                        progress.report(0.97f + 0.02f * gapDone
                                        / Math.max(1, gapList.size()),
                                tr("جارٍ البحث عن مقاطع مغناة فاتت بين الأسطر…"));
                        long[] win = LyricsRecovery.gapWindow(
                                gap[0], gap[1], item.durationMs);
                        WhisperEngine gapEngine = new WhisperEngine(
                                variant, lyricsModelManager, profile);
                        activeLyricsEngine = gapEngine;
                        try {
                            java.util.List<Lyrics.Line> found =
                                    gapEngine.transcribeRange(rawFile,
                                            decoded.frames, win[0],
                                            win[1], language,
                                            new WhisperEngine.Progress() {
                                @Override public void onProgress(
                                        float f, String detail) {}
                                @Override public boolean isCancelled() {
                                    return progress.isCancelled();
                                }
                                @Override public void onWindowDone(
                                        int w, int t,
                                        java.util.List<Lyrics.Line> seg) {}
                            });
                            if (!gapEngine.detectedLanguage()
                                    .isEmpty()) {
                                item.detectedLanguage = gapEngine
                                        .detectedLanguage();
                            }
                            // Keep only lines inside/near the gap.
                            java.util.List<Lyrics.Line> near =
                                    new ArrayList<Lyrics.Line>();
                            for (Lyrics.Line line : Lyrics
                                    .fromSegments(found,
                                            item.durationMs)) {
                                if (line.endMs > gap[0] - 500
                                        && line.startMs
                                                < gap[1] + 500) {
                                    near.add(line);
                                }
                            }
                            item.lines = LyricsRecovery
                                    .mergeGapLines(item.lines, near);
                            lyricsStore.save(item);
                        } catch (WhisperEngine.Failure gf) {
                            if (progress.isCancelled()) {
                                throw new IOException("cancelled");
                            }
                            // A failed gap pass must not lose the
                            // completed main extraction.
                        } finally {
                            activeLyricsEngine = null;
                        }
                    }
                    // Sync calibration (v1.7.1): repair collapsed
                    // early segments against the recognition
                    // audio's energy (isolated vocals when that
                    // option ran, so the onset is the singer's).
                    stage = "sync";
                    progress.report(0.99f,
                            tr("جارٍ معايرة تزامن الكلمات…"));
                    item.lines = Lyrics.calibrate(item.lines,
                            energyProfile(rawFile, item.durationMs),
                            100, item.durationMs);
                    item.syncCalibrated = true;
                    item.complete = true;
                    item.nextWindow = item.totalWindows;
                    item.errorStage = "";
                    item.errorCause = "";
                    item.errorMessage = "";
                    item.errorDetail = "";
                    item.errorTech = "";
                    lyricsStore.save(item);
                    String message = item.lines.isEmpty()
                            ? tr("لم يتم العثور على كلمات واضحة في هذا الملف.")
                            : tr("أصبحت الكلمات جاهزة.") + " "
                                    + item.lines.size() + " "
                                    + tr("سطر كلمات");
                    return WorkService.Result.done(
                            tr("اكتمل استخراج الكلمات"), message)
                            .open("lyrics", item.id);
                } catch (Throwable e) {
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        saveFailure(LyricsRecovery.Cause.CANCELLED, e);
                        return WorkService.Result.cancelled(
                                tr("أُلغي استخراج الكلمات"),
                                tr("أُلغي استخراج الكلمات."))
                                .open("lyrics",
                                        item != null ? item.id : null);
                    }
                    if (item == null) {
                        return WorkService.Result.error(
                                tr("تعذّر استخراج الكلمات"),
                                LyricsRecovery.causeText(
                                        LyricsRecovery.classify(e),
                                        LyricsModelInfo
                                                .VARIANT_ACCURATE
                                                .equals(variant.id)))
                                .open("lyrics_home", null);
                    }
                    return fail(progress,
                            LyricsRecovery.classify(e), e);
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    rawFile.delete();
                    activeLyricsEngine = null;
                }
            }

            private float progressFraction(LyricsStore.Item it) {
                return recogBase + (0.97f - recogBase) * it.nextWindow
                        / Math.max(1, it.totalWindows);
            }

            private void saveFailure(LyricsRecovery.Cause cause,
                                     Throwable error) {
                if (item == null) return;
                item.complete = false;
                item.errorStage = stage;
                item.errorCause = cause.name();
                item.errorMessage = LyricsRecovery.causeText(cause,
                        LyricsModelInfo.VARIANT_ACCURATE
                                .equals(variant.id));
                item.errorDetail = LyricsRecovery.diagnostic(
                        "1.9", variant.id, stage, item.nextWindow,
                        item.totalWindows, cause, error, null);
                item.errorTech = LyricsRecovery.techSummary(error);
                try { lyricsStore.save(item); }
                catch (IOException ignored) {}
            }

            private WorkService.Result fail(
                    WorkService.Progress progress,
                    LyricsRecovery.Cause cause, Throwable error) {
                saveFailure(cause, error);
                String message = item.errorMessage;
                if (!item.lines.isEmpty()) {
                    message += " " + tr("حُفظ") + " "
                            + item.lines.size() + " "
                            + tr("سطر كلمات حتى الآن.");
                }
                return WorkService.Result.error(
                        tr("تعذّر استخراج الكلمات"), message)
                        .open("lyrics", item.id);
            }

            @Override public void onCancel() {
                WhisperEngine engine = activeLyricsEngine;
                if (engine != null) engine.cancel();
            }
        });
        submitWork(job, new Runnable() {
            @Override public void run() {
                showProcessingForCurrentJob();
            }
        });
    }

    // ------------------------------------------- lyrics player

    /**
     * Persistent partial/error card (v1.6.1): what happened, how far
     * it got, and resume / save-partial / copy-diagnostics actions.
     * It stays on screen until the item completes or is deleted.
     */
    private LinearLayout lyricsPartialCard(
            final LyricsStore.Item item) {
        LinearLayout card = card();
        card.addView(text(tr("استخراج الكلمات غير مكتمل"), 17,
                cDanger, true));
        String message = item.errorMessage != null
                && !item.errorMessage.isEmpty()
                ? item.errorMessage
                : tr("توقف الاستخراج قبل اكتماله. الجزء المكتمل محفوظ ويمكنك الاستئناف.");
        card.addView(text(message, 14, cText, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        if (item.totalWindows > 0) {
            card.addView(text(WhisperEngine.windowDetail(
                            Math.min(item.nextWindow,
                                    item.totalWindows - 1),
                            item.totalWindows)
                            + "  •  "
                            + LyricsRecovery.percent(item.nextWindow,
                                    item.totalWindows)
                            + tr("٪") + "  •  " + item.lines.size()
                            + " " + tr("سطر كلمات"),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        }
        String tech = item.errorTech != null
                && !item.errorTech.isEmpty() ? item.errorTech
                : LyricsRecovery.techFromDiagnostic(item.errorDetail);
        if (!tech.isEmpty()) {
            TextView techView = text(tr("السبب التقني") + ": " + tech,
                    12, cSecondary, false);
            techView.setTextDirection(View.TEXT_DIRECTION_LTR);
            techView.setMaxLines(3);
            techView.setEllipsize(
                    android.text.TextUtils.TruncateAt.END);
            card.addView(techView, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        }
        final LyricsModelInfo.Variant itemVariant =
                LyricsModelInfo.variant(LyricsModelInfo
                        .validVariant(item.variant));
        if (!lyricsModelManager.isPresent(itemVariant)) {
            long missing = lyricsModelManager
                    .missingBytes(itemVariant);
            Button compatible = primaryButton(
                    tr("تنزيل الملف المتوافق") + " (" + missing
                            + " " + tr("بايت") + ")");
            compatible.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs.setLyricsVariant(itemVariant.id);
                    lyricsModelVerified = false;
                    startLyricsModelDownload();
                }
            });
            card.addView(compatible, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12));
            card.addView(text(tr("التنزيل يدوي فقط، والملفات السليمة الموجودة لن تُنزَّل من جديد. بعد اكتماله ارجع إلى هنا وأعد المحاولة من حيث توقف."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        }
        Button resume = primaryButton(
                tr("إعادة المحاولة من حيث توقف"));
        resume.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                resumeLyrics(item);
            }
        });
        card.addView(resume, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));
        LinearLayout actions = row();
        Button savePartial = plainButton(tr("حفظ الجزئي"), cAccent);
        savePartial.setTypeface(Typeface.DEFAULT_BOLD);
        savePartial.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                chooseSaveLyrics(item);
            }
        });
        actions.addView(savePartial, weightLp());
        Button copyDiag = plainButton(tr("نسخ تفاصيل الخطأ"),
                cAccent);
        copyDiag.setTypeface(Typeface.DEFAULT_BOLD);
        copyDiag.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                chooseCopyLyricsDiagnostics(item);
            }
        });
        actions.addView(copyDiag, weightLp());
        card.addView(actions, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));
        if (LyricsModelInfo.VARIANT_ACCURATE.equals(item.variant)
                && ("MEMORY".equals(item.errorCause)
                        || "MODEL".equals(item.errorCause)
                        || "UNSUPPORTED".equals(item.errorCause))) {
            Button small = plainButton(
                    tr("استخدام النموذج الصغير السريع"), cAccent);
            small.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs.setLyricsVariant(
                            LyricsModelInfo.VARIANT_SMALL);
                    item.variant = LyricsModelInfo.VARIANT_SMALL;
                    try { lyricsStore.save(item); }
                    catch (IOException ignored) {}
                    lyricsModelVerified = false;
                    checkLyricsModelInBackground();
                    showLyricsHome();
                }
            });
            card.addView(small, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        }
        if ("MODEL".equals(item.errorCause)) {
            Button repair = plainButton(
                    tr("إصلاح النموذج من قسم الكلمات"), cAccent);
            repair.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showLyricsHome();
                }
            });
            card.addView(repair, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
        }
        return card;
    }

    /** Diagnostics copy: file name only if the user chooses it. */
    private void chooseCopyLyricsDiagnostics(
            final LyricsStore.Item item) {
        dialogBuilder()
                .setTitle(tr("نسخ تفاصيل الخطأ"))
                .setMessage(tr("تتضمن التفاصيل مرحلة التوقف ورقم المقطع وسبب الخطأ فقط. هل تريد تضمين اسم الملف أيضًا؟"))
                .setPositiveButton(tr("دون اسم الملف"),
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d,
                                                  int w) {
                        copyLyricsDiagnostics(item, false);
                    }
                })
                .setNegativeButton(tr("مع اسم الملف"),
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d,
                                                  int w) {
                        copyLyricsDiagnostics(item, true);
                    }
                })
                .setNeutralButton(tr("إلغاء"), null)
                .show();
    }

    private void copyLyricsDiagnostics(LyricsStore.Item item,
                                       boolean includeName) {
        String detail = item.errorDetail != null
                && !item.errorDetail.isEmpty()
                ? item.errorDetail
                : LyricsRecovery.diagnostic("1.9", item.variant,
                        item.errorStage, item.nextWindow,
                        item.totalWindows,
                        LyricsRecovery.Cause.UNKNOWN, null, null);
        if (includeName) {
            detail += "file=" + Names.baseName(item.name) + "\n";
        }
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText(
                            "lyrics-error", detail));
            toast(tr("نُسخت تفاصيل الخطأ."));
        }
    }

    private void showLyricsPlayer(final LyricsStore.Item item) {
        screen = Screen.LYRICS;
        stopPlayer();
        releaseLyricsPlayer();
        currentLyrics = item;
        // v1.7: old long lines split into short display lines.
        java.util.List<Lyrics.Line> shortLines = Lyrics
                .displayLines(item.lines, item.durationMs);
        if (shortLines.size() != item.lines.size()) {
            item.lines = shortLines;
            try { lyricsStore.save(item); }
            catch (IOException ignored) {}
        }
        LinearLayout content = headerWithBack(Strings.t("الكلمات"),
                Names.baseName(item.name), 20, 2);
        if (item.hasVideo && item.sourceUri != null
                && !item.sourceUri.isEmpty()) {
            lyricsSurface = new SurfaceView(this);
            lyricsSurface.setBackgroundColor(Color.BLACK);
            content.addView(lyricsSurface, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(220), 14));
        } else {
            LinearLayout info = card();
            TextView infoTitle = text(Names.baseName(item.name), 17,
                    cText, true);
            infoTitle.setMaxLines(2);
            infoTitle.setEllipsize(
                    android.text.TextUtils.TruncateAt.END);
            info.addView(infoTitle);
            info.addView(text(formatTime(item.durationMs) + "  •  "
                    + item.lines.size() + " " + Strings.t("سطر كلمات"),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            content.addView(info, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14));
        }

        if (!item.complete) {
            content.addView(lyricsPartialCard(item), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14));
        }

        String langShown = item.detectedLanguage != null
                && !item.detectedLanguage.isEmpty()
                ? item.detectedLanguage : item.language;
        String langName = "ar".equals(langShown)
                ? Strings.t("العربية")
                : "en".equals(langShown)
                ? Strings.t("الإنجليزية")
                : Strings.t("اكتشاف تلقائي");
        String modelName = LyricsModelInfo.VARIANT_SMALL
                .equals(item.variant)
                ? Strings.t("الصغير السريع")
                : Strings.t("الأدق");
        content.addView(text(Strings.t("اللغة: ") + langName
                        + "  •  " + Strings.t("النموذج: ")
                        + modelName
                        + (item.isolateFirst
                                ? "  •  " + Strings.t(
                                        "عُزل الصوت أولًا")
                                : ""),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        LinearLayout reRow = row();
        reRow.addView(text(Strings.t("إعادة الاستخراج بلغة مفروضة"),
                13, cSecondary, false), weightLp());
        Button reAr = plainButton(Strings.t("العربية"), cAccent);
        reAr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                reextractLyrics(item, "ar");
            }
        });
        reRow.addView(reAr);
        Button reEn = plainButton(Strings.t("الإنجليزية"), cAccent);
        reEn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                reextractLyrics(item, "en");
            }
        });
        reRow.addView(reEn);
        content.addView(reRow, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        // Manual sync offset + one-tap calibration (v1.7.1).
        LinearLayout syncRow = row();
        syncRow.addView(text(Strings.t("ضبط التزامن"),
                13, cSecondary, false), weightLp());
        Button syncEarlier = plainButton(
                Strings.t("تقديم") + " 0.5", cAccent);
        syncEarlier.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                adjustLyricsOffset(item, -500);
            }
        });
        syncRow.addView(syncEarlier);
        final TextView syncValue = text(
                formatSyncOffset(item.syncOffsetMs),
                14, cText, true);
        syncValue.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        syncRow.addView(syncValue);
        Button syncLater = plainButton(
                Strings.t("تأخير") + " 0.5", cAccent);
        syncLater.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                adjustLyricsOffset(item, 500);
            }
        });
        syncRow.addView(syncLater);
        Button syncReset = plainButton(
                Strings.t("إعادة للصفر"), cAccent);
        syncReset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                item.syncOffsetMs = 0;
                try { lyricsStore.save(item); }
                catch (IOException ignored) {}
                showLyricsPlayer(item);
            }
        });
        syncRow.addView(syncReset);
        content.addView(syncRow, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        if (!item.lines.isEmpty()) {
            Button fixSync = plainButton(
                    Strings.t("إصلاح التزامن"), cAccent);
            fixSync.setTypeface(Typeface.DEFAULT_BOLD);
            fixSync.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    fixLyricsSync(item);
                }
            });
            LinearLayout fixRow = row();
            fixRow.addView(text(Strings.t("إذا انطلقت الأسطر قبل بدء الغناء، يعاير هذا الزر بداياتها على الصوت الفعلي دون إعادة استخراج."),
                    13, cSecondary, false), weightLp());
            fixRow.addView(fixSync);
            content.addView(fixRow, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        }

        LinearLayout transport = column();
        transport.setGravity(Gravity.CENTER_HORIZONTAL);
        lyricsSeek = new SeekBar(this);
        tintSlider(lyricsSeek);
        lyricsSeek.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        lyricsSeek.setMax(1000);
        lyricsSeek.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb,
                    int progress, boolean fromUser) {
                if (fromUser && lyricsPlayer != null && lyricsReady) {
                    long pos = lyricsPlayer.getDuration()
                            * progress / 1000L;
                    lyricsTimeCurrent.setText(formatTime(pos));
                    highlightLyricsLine(pos, true);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {
                lyricsSeeking = true;
            }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                lyricsSeeking = false;
                if (lyricsPlayer != null && lyricsReady) {
                    long pos = lyricsPlayer.getDuration()
                            * sb.getProgress() / 1000L;
                    lyricsPlayer.seekTo((int) pos);
                    highlightLyricsLine(pos, true);
                }
            }
        });
        transport.addView(lyricsSeek, lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout times = row();
        times.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        lyricsTimeCurrent = text("0:00", 13, cSecondary, false);
        times.addView(lyricsTimeCurrent, weightLp());
        lyricsTimeTotal = text(formatTime(item.durationMs), 13,
                cSecondary, false);
        times.addView(lyricsTimeTotal);
        transport.addView(times, lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        lyricsPlayButton = new ImageButton(this);
        lyricsPlayButton.setImageResource(R.drawable.ic_play);
        lyricsPlayButton.setContentDescription(tr("تشغيل"));
        lyricsPlayButton.setPadding(dp(18), dp(18), dp(18), dp(18));
        lyricsPlayButton.setScaleType(ImageView.ScaleType.FIT_CENTER);
        lyricsPlayButton.setBackground(rounded(cAccentButton, 32));
        LinearLayout.LayoutParams playLp = lp(dp(64), dp(64));
        playLp.topMargin = dp(10);
        playLp.gravity = Gravity.CENTER_HORIZONTAL;
        lyricsPlayButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleLyricsPlay();
            }
        });
        transport.addView(lyricsPlayButton, playLp);
        content.addView(transport, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));

        lyricsScroll = new ScrollView(this);
        lyricsScroll.setBackground(cardBackground());
        lyricsLinesBox = column();
        lyricsLinesBox.setPadding(dp(18), dp(14), dp(18), dp(14));
        lyricsScroll.addView(lyricsLinesBox);
        content.addView(lyricsScroll, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(340), 14));
        buildLyricsLines(item);

        LinearLayout actions = row();
        Button copy = plainButton(Strings.t("نسخ الكلمات"), cAccent);
        copy.setTypeface(Typeface.DEFAULT_BOLD);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                android.content.ClipboardManager clipboard =
                        (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(
                            android.content.ClipData.newPlainText(
                                    "lyrics", Lyrics.toTxt(item.lines)));
                    toast(tr("نُسخت الكلمات."));
                }
            }
        });
        actions.addView(copy, weightLp());
        Button share = plainButton(Strings.t("مشاركة"), cAccent);
        share.setTypeface(Typeface.DEFAULT_BOLD);
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("text/plain");
                intent.putExtra(Intent.EXTRA_SUBJECT,
                        Names.baseName(item.name));
                intent.putExtra(Intent.EXTRA_TEXT,
                        Lyrics.toTxt(item.lines));
                try {
                    startActivity(Intent.createChooser(intent,
                            tr("مشاركة")));
                } catch (Exception e) {
                    toast(tr("لم يتم العثور على تطبيق للمشاركة."));
                }
            }
        });
        actions.addView(share, weightLp());
        Button save = plainButton(Strings.t("حفظ"), cAccent);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                chooseSaveLyrics(item);
            }
        });
        actions.addView(save, weightLp());
        content.addView(actions, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        content.addView(text(Strings.t("يتلون السطر الحالي كاملًا عند غنائه، والتزامن تقريبي. انقر سطرًا للانتقال إلى وقته، واضغط مطولًا لتعديل نصه ووقته."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6));

        setContent(content);
        setupLyricsPlayer(item);
        highlightLyricsLine(0, false);
    }

    private void buildLyricsLines(final LyricsStore.Item item) {
        lyricsLinesBox.removeAllViews();
        lyricsLineViews = new ArrayList<TextView>();
        if (item.lines.isEmpty()) {
            lyricsLinesBox.addView(text(
                    Strings.t("لم يتم العثور على كلمات واضحة في هذا الملف."),
                    15, cSecondary, false));
            return;
        }
        for (int i = 0; i < item.lines.size(); i++) {
            final int index = i;
            final Lyrics.Line line = item.lines.get(i);
            TextView view = text(line.text, 17, cSecondary, false);
            view.setPadding(0, dp(7), 0, dp(7));
            view.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    long target = Math.max(0,
                            line.startMs + item.syncOffsetMs);
                    if (lyricsPlayer != null && lyricsReady) {
                        lyricsPlayer.seekTo((int) target);
                    }
                    highlightLyricsLine(target, true);
                }
            });
            view.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    editLyricsLine(item, index);
                    return true;
                }
            });
            lyricsLineViews.add(view);
            lyricsLinesBox.addView(view);
        }
        lyricsActiveIndex = -2;
    }

    /** "+1.5" / "-0.5" / "0.0" seconds for the sync offset. */
    private String formatSyncOffset(long offsetMs) {
        return String.format(java.util.Locale.US, "%+.1f",
                offsetMs / 1000.0);
    }

    private void adjustLyricsOffset(LyricsStore.Item item,
                                    long deltaMs) {
        item.syncOffsetMs = Lyrics.clampOffsetMs(
                item.syncOffsetMs + deltaMs);
        try { lyricsStore.save(item); }
        catch (IOException ignored) {}
        showLyricsPlayer(item);
    }

    private void highlightLyricsLine(long positionMs, boolean scroll) {
        if (currentLyrics == null || lyricsLineViews == null) return;
        // Manual offset shifts every line together (v1.7.1).
        int active = Lyrics.activeIndex(currentLyrics.lines,
                positionMs - currentLyrics.syncOffsetMs);
        if (active == lyricsActiveIndex) return;
        lyricsActiveIndex = active;
        // Whole current line colored (user's choice, v1.7.1):
        // no per-word coloring anymore.
        for (int i = 0; i < lyricsLineViews.size(); i++) {
            TextView view = lyricsLineViews.get(i);
            view.setText(currentLyrics.lines.get(i).text);
            if (i == active) {
                view.setTextColor(cAccent);
                view.setTextSize(20);
                view.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                view.setTextColor(cSecondary);
                view.setTextSize(17);
                view.setTypeface(Typeface.DEFAULT);
            }
        }
        if (scroll && active >= 0 && lyricsScroll != null) {
            final TextView target = lyricsLineViews.get(active);
            lyricsScroll.post(new Runnable() {
                @Override public void run() {
                    int y = Math.max(0, target.getTop() - dp(90));
                    lyricsScroll.smoothScrollTo(0, y);
                }
            });
        }
    }

    private void editLyricsLine(final LyricsStore.Item item,
                                final int index) {
        if (index < 0 || index >= item.lines.size()) return;
        final Lyrics.Line line = item.lines.get(index);
        LinearLayout box = column();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText textField = new EditText(this);
        textField.setText(line.text);
        textField.setTextSize(16);
        textField.setTextColor(cText);
        box.addView(textField);
        LinearLayout times = row();
        final EditText startField = new EditText(this);
        startField.setText(Trim.formatMs(line.startMs));
        startField.setHint(Strings.t("البداية"));
        startField.setSingleLine(true);
        times.addView(startField, weightLp());
        final EditText endField = new EditText(this);
        endField.setText(Trim.formatMs(line.endMs));
        endField.setHint(Strings.t("النهاية"));
        endField.setSingleLine(true);
        times.addView(endField, weightLp());
        box.addView(times, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        dialogBuilder()
                .setTitle(Strings.t("تعديل السطر"))
                .setView(box)
                .setPositiveButton(Strings.t("حفظ"),
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d,
                                                  int w) {
                        long start = Trim.parseToMs(
                                startField.getText().toString());
                        long end = Trim.parseToMs(
                                endField.getText().toString());
                        if (start < 0) start = line.startMs;
                        if (end < 0) end = line.endMs;
                        Lyrics.editLine(item.lines, index,
                                textField.getText().toString(),
                                start, end);
                        try {
                            lyricsStore.save(item);
                        } catch (IOException ignored) {
                        }
                        buildLyricsLines(item);
                        highlightLyricsLine(
                                lyricsPlayer != null && lyricsReady
                                        ? lyricsPlayer
                                                .getCurrentPosition()
                                        : 0, false);
                    }
                })
                .setNegativeButton(Strings.t("إلغاء"), null)
                .show();
    }

    private void chooseSaveLyrics(final LyricsStore.Item item) {
        dialogBuilder()
                .setTitle(Strings.t("حفظ الكلمات"))
                .setItems(new String[]{"TXT", "SRT", "LRC"},
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d,
                                                  int which) {
                        String ext = which == 0 ? "txt"
                                : which == 1 ? "srt" : "lrc";
                        String body = which == 0
                                ? Lyrics.toTxt(item.lines)
                                : which == 1
                                ? Lyrics.toSrt(item.lines, item.syncOffsetMs)
                                : Lyrics.toLrc(item.lines,
                                        Names.baseName(item.name),
                                        item.syncOffsetMs);
                        String fileName = Names.outputName(item.name,
                                tr("كلمات"), ext);
                        File staged = new File(shareDir(), fileName);
                        try {
                            FileOutputStream out =
                                    new FileOutputStream(staged);
                            try {
                                out.write(body.getBytes("UTF-8"));
                            } finally {
                                out.close();
                            }
                        } catch (IOException e) {
                            toast(tr("تعذّر الحفظ. حاول في مكان آخر."));
                            return;
                        }
                        savePlainFile(staged, fileName,
                                "text/plain", null);
                    }
                })
                .setNegativeButton(Strings.t("إلغاء"), null)
                .show();
    }

    private void setupLyricsPlayer(final LyricsStore.Item item) {
        releaseLyricsPlayer();
        if (item.sourceUri == null || item.sourceUri.isEmpty()) return;
        try {
            lyricsPlayer = new MediaPlayer();
            lyricsPlayer.setDataSource(this, Uri.parse(item.sourceUri));
            if (lyricsSurface != null) {
                lyricsSurface.getHolder().addCallback(
                        new SurfaceHolder.Callback() {
                    @Override public void surfaceCreated(
                            SurfaceHolder holder) {
                        if (lyricsPlayer != null) {
                            try {
                                lyricsPlayer.setDisplay(holder);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    @Override public void surfaceChanged(
                            SurfaceHolder holder, int format,
                            int width, int height) {}
                    @Override public void surfaceDestroyed(
                            SurfaceHolder holder) {
                        if (lyricsPlayer != null) {
                            try {
                                lyricsPlayer.setDisplay(null);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                });
            }
            lyricsPlayer.setOnPreparedListener(
                    new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer mp) {
                    lyricsReady = true;
                    if (lyricsTimeTotal != null) {
                        lyricsTimeTotal.setText(
                                formatTime(mp.getDuration()));
                    }
                }
            });
            lyricsPlayer.setOnCompletionListener(
                    new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) {
                    lyricsPlaying = false;
                    updateLyricsPlayButton();
                    ui.removeCallbacks(lyricsTicker);
                }
            });
            lyricsPlayer.setOnErrorListener(
                    new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer mp,
                                                 int what, int extra) {
                    toast(tr("تعذّرت معاينة هذا الملف"));
                    return true;
                }
            });
            lyricsPlayer.prepareAsync();
        } catch (Exception e) {
            toast(tr("تعذّرت معاينة هذا الملف"));
        }
    }

    private void toggleLyricsPlay() {
        if (lyricsPlayer == null || !lyricsReady) return;
        if (lyricsPlaying) {
            pauseLyrics();
        } else {
            lyricsPlayer.start();
            lyricsPlaying = true;
            ui.removeCallbacks(lyricsTicker);
            ui.postDelayed(lyricsTicker, 100);
        }
        updateLyricsPlayButton();
    }

    private void pauseLyrics() {
        if (lyricsPlayer != null && lyricsPlaying) {
            try { lyricsPlayer.pause(); } catch (Exception ignored) {}
        }
        lyricsPlaying = false;
        ui.removeCallbacks(lyricsTicker);
        updateLyricsPlayButton();
    }

    private void releaseLyricsPlayer() {
        ui.removeCallbacks(lyricsTicker);
        lyricsPlaying = false;
        lyricsReady = false;
        if (lyricsPlayer != null) {
            try { lyricsPlayer.stop(); } catch (Exception ignored) {}
            lyricsPlayer.release();
            lyricsPlayer = null;
        }
        lyricsSurface = null;
    }

    private void updateLyricsPlayButton() {
        if (lyricsPlayButton != null) {
            lyricsPlayButton.setImageResource(lyricsPlaying
                    ? R.drawable.ic_pause : R.drawable.ic_play);
            lyricsPlayButton.setContentDescription(
                    tr(lyricsPlaying ? "إيقاف" : "تشغيل"));
        }
    }

    private void tickLyrics() {
        if (screen != Screen.LYRICS || lyricsPlayer == null
                || !lyricsReady || !lyricsPlaying) {
            return;
        }
        long pos = lyricsPlayer.getCurrentPosition();
        long duration = lyricsPlayer.getDuration();
        if (!lyricsSeeking && lyricsSeek != null && duration > 0) {
            lyricsSeek.setProgress((int) (pos * 1000 / duration));
        }
        if (lyricsTimeCurrent != null) {
            lyricsTimeCurrent.setText(formatTime(pos));
        }
        highlightLyricsLine(pos, true);
        ui.postDelayed(lyricsTicker, 100);
    }

    // ------------------------------------------------------------- settings
    private void showSettings() {
        final int keepScroll = (screen == Screen.SETTINGS
                && contentFrame.getChildCount() > 0
                && contentFrame.getChildAt(0) instanceof ScrollView)
                ? ((ScrollView) contentFrame.getChildAt(0)).getScrollY() : 0;
        screen = Screen.SETTINGS;
        stopPlayer();
        leavePrepare();
        LinearLayout content = headerWithBack(Strings.t("الرئيسية"), Strings.t("الإعدادات"));

        content.addView(sectionTitle(tr("اللغة والمظهر")), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16));
        LinearLayout appearanceCard = card();
        appearanceCard.addView(text(tr("اللغة"), 16, cText, true));
        appearanceCard.addView(languageSelector(new Runnable() {
            @Override public void run() { showSettings(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        appearanceCard.addView(text(tr("المظهر"), 16, cText, true), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        appearanceCard.addView(themeSelector(new Runnable() {
            @Override public void run() { showSettings(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        appearanceCard.addView(text(tr("الثيمات"), 16, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        appearanceCard.addView(styleSelector(new Runnable() {
            @Override public void run() { showSettings(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        appearanceCard.addView(text(tr("اللون المميز"), 16, cText, true),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 18));
        appearanceCard.addView(accentSelector(new Runnable() {
            @Override public void run() { showSettings(); }
        }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        content.addView(appearanceCard, lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        // Battery exemption row: only while the system may throttle
        // background work; disappears once the user allows it.
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean batteryExempt = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        if (!batteryExempt) {
            content.addView(sectionTitle(tr("السماح بالعمل في الخلفية")),
                    lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 24));
            LinearLayout batteryCard = card();
            batteryCard.addView(text(tr("بعض الهواتف توقف العمل في الخلفية لتوفير البطارية. اسمح للتطبيق بالعمل في الخلفية حتى لا يتوقف العزل أو التنزيل."),
                    14, cSecondary, false));
            Button openBattery = plainButton(tr("فتح إعدادات البطارية")
                    + " " + forwardChevron(), cAccent);
            openBattery.setTypeface(Typeface.DEFAULT_BOLD);
            openBattery.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Exception e) {
                        try {
                            startActivity(new Intent(
                                    Settings.ACTION_SETTINGS));
                        } catch (Exception ignored) {
                        }
                    }
                }
            });
            batteryCard.addView(openBattery, lpMargins(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 6));
            content.addView(batteryCard, lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        }

        content.addView(sectionTitle(Strings.t("نموذج العزل")), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16));
        content.addView(modelSettingsCard(), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        content.addView(sectionTitle(Strings.t("الكلمات")), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        content.addView(lyricsModelCard(), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        content.addView(sectionTitle(Strings.t("الحفظ")), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        LinearLayout saveCard = card();
        saveCard.addView(text(Strings.t("صيغة الحفظ الافتراضية"), 16, cText, true));
        saveCard.addView(text(Strings.t("تُحفظ النتائج والصوت المستخرج في Download/")
                + DownloadsSaver.FOLDER + Strings.t("/ مباشرةً."), 13, cSecondary, false),
                lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        String chosenId = chosenFormat().id;
        for (final OutFormats.Format f : availableFormats) {
            LinearLayout row = row();
            row.setPadding(0, dp(8), 0, dp(8));
            row.addView(text(Strings.t(f.label), 15, cText, false), weightLp());
            if (f.id.equals(chosenId)) {
                ImageView check = new ImageView(this);
                check.setImageResource(R.drawable.ic_check);
                check.setColorFilter(cAccent);
                row.addView(check, lp(dp(22), dp(22)));
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs.setFormatId(f.id);
                    showSettings();
                }
            });
            saveCard.addView(row);
        }
        saveCard.addView(separator());
        saveCard.addView(text(Strings.t("جودة الصيغ المضغوطة"), 16, cText, true));
        saveCard.addView(segmented(
                new String[]{Strings.t("اقتصادية"), Strings.t("متوازنة"), Strings.t("عالية")},
                prefs.bitrateQuality(),
                new SegmentPick() {
                    @Override public void onPick(int index) {
                        prefs.setBitrateQuality(index);
                        showSettings();
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        saveCard.addView(text(Strings.t("الاقتصادية حجم أصغر، والعالية صوت أنقى. ")
                + Strings.t("لا يؤثر ذلك في WAV وFLAC لأنهما دون فقدان.\n")
                + Strings.t("ملحوظة: إخراج MP3 غير متاح لأن أندرويد لا يحتوي على مرمّز MP3 مدمج؛ ")
                + Strings.t("ويُعد M4A بديلًا أصغر حجمًا وأوسع تشغيلًا."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        saveCard.addView(separator());
        saveCard.addView(text(Strings.t("عند وجود ملف بالاسم نفسه"),
                16, cText, true));
        String[] policyLabels = new String[]{
                Strings.t("اسألني"), Strings.t("استبدل دائمًا"),
                Strings.t("احفظ باسم جديد دائمًا")};
        for (int i = 0; i < policyLabels.length; i++) {
            final int policy = i;
            LinearLayout row = row();
            row.setPadding(0, dp(8), 0, dp(8));
            row.addView(text(policyLabels[i], 15, cText, false), weightLp());
            if (prefs.conflictPolicy() == policy) {
                ImageView check = new ImageView(this);
                check.setImageResource(R.drawable.ic_check);
                check.setColorFilter(cAccent);
                row.addView(check, lp(dp(22), dp(22)));
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs.setConflictPolicy(policy);
                    showSettings();
                }
            });
            saveCard.addView(row);
        }
        content.addView(saveCard, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        content.addView(sectionTitle(Strings.t("العزل")), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        LinearLayout qualityCard = card();
        qualityCard.addView(text(Strings.t("وضع الجودة"), 16, cText, true));
        qualityCard.addView(segmented(
                new String[]{Strings.t("عالية"), Strings.t("سريعة")},
                prefs.fastMode() ? 1 : 0,
                new SegmentPick() {
                    @Override public void onPick(int index) {
                        prefs.setFastMode(index == 1);
                        showSettings();
                    }
                }), lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        qualityCard.addView(text(Strings.t("العالية هي نفس جودة النسخة الأولى. ")
                + Strings.t("أما السريعة فتنتهي أسرع بنحو الربع، مع احتمال خشونة بسيطة عند فواصل المقاطع."),
                13, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        content.addView(qualityCard, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        content.addView(sectionTitle(Strings.t("حول")), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        LinearLayout aboutCard = card();
        aboutCard.addView(text(Strings.t("يفصل تطبيق عزل الصوت صوت المغني عن الموسيقى ويستخرج صوت مقاطع الفيديو، ")
                + Strings.t("ويجري العمل كله على هاتفك. لا تُرفع ملفاتك إلى أي خادم أبدًا، ")
                + Strings.t("ولا يُستخدم الاتصال بالإنترنت إلا مرة واحدة لتنزيل النموذج إذا ضغطت زر التنزيل بنفسك."),
                15, cText, false));
        aboutCard.addView(text(Strings.t("النسخة 2.0"), 14, cSecondary, false), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12));
        aboutCard.addView(separator());
        LinearLayout legalRow = row();
        legalRow.setPadding(0, dp(6), 0, dp(6));
        legalRow.addView(text(Strings.t("إشعارات قانونية"), 14, cSecondary, false),
                weightLp());
        legalRow.addView(text(forwardChevron(), 18, cSecondary, false));
        legalRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showLegalNotices(); }
        });
        aboutCard.addView(legalRow);
        content.addView(aboutCard, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        // Developer credits and contact, same order as My Phone,
        // in this app's own palette and both languages.
        content.addView(sectionTitle(Strings.t("معلوماتي")), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24));
        content.addView(DevInfo.card(this, cCard, cBg, cText,
                cSecondary, 20), lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8));

        setContent(content);
        if (keepScroll > 0) {
            final ScrollView sv = (ScrollView) contentFrame.getChildAt(0);
            sv.post(new Runnable() {
                @Override public void run() { sv.scrollTo(0, keepScroll); }
            });
        }
    }

    /** Required third-party notices, only from About's last row. */
    private void showLegalNotices() {
        TextView body = text(LegalNotices.appText(), 14, cText, false);
        body.setPadding(dp(24), dp(16), dp(24), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        dialogBuilder()
                .setView(scroll)
                .setPositiveButton(Strings.t("تم"), null)
                .show();
    }

    private TextView sectionTitle(String title) {
        return text(title, 15, cSecondary, true);
    }

    private LinearLayout modelSettingsCard() {
        LinearLayout card = card();
        WorkService.Job job = WorkService.currentJob();
        boolean busy = job != null && job.state.isRunning()
                && (job.kind == WorkState.Kind.DOWNLOAD
                || job.kind == WorkState.Kind.MODEL_FILE);
        if (busy) {
            card.addView(text(job.title + "…", 16, cText, true));
            card.addView(text(tr("يعمل في الخلفية حتى لو غادرت التطبيق أو أطفأت الشاشة."),
                    13, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            ProgressBar bar = new ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgressTintList(ColorStateList.valueOf(cAccent));
            bar.setProgress(Math.round(job.state.fraction() * 1000));
            bar.setTag("modelBar");
            card.addView(bar, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10));
            TextView pct = text("", 14, cSecondary, false);
            pct.setTag("modelPct");
            card.addView(pct, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            Button cancel = plainButton(Strings.t("إلغاء"), cDanger);
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    modelManager.cancelDownload();
                    modelManager.cancelArchive();
                }
            });
            card.addView(cancel, lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            return card;
        }

        if (modelVerified) {
            card.addView(text(Strings.t("النموذج جاهز  •  ") + formatSize(ModelInfo.MODEL_SIZE),
                    16, cSuccess, true));
            card.addView(text(Strings.t("يعمل العزل على هاتفك دون اتصال بالإنترنت."),
                    14, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            card.addView(separator());
            card.addView(modelActionRow(Strings.t("تصدير النموذج مضغوطًا (الحفظ في مجلد التنزيلات)"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { exportModel(false); }
                    }));
            card.addView(modelActionRow(Strings.t("مشاركة النموذج المضغوط مع صديق"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { exportModel(true); }
                    }));
            card.addView(modelActionRow(Strings.t("استرداد/استيراد النموذج من ملف"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { pickModelFile(); }
                    }));
            card.addView(modelActionRow(Strings.t("حذف النموذج من الجهاز"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { confirmDeleteModel(); }
                    }));
        } else if (modelChecking) {
            card.addView(text(Strings.t("جارٍ التحقق من نموذج العزل…"), 15, cSecondary, false));
        } else {
            card.addView(text(Strings.t("النموذج غير موجود بعد"), 16, cText, true));
            card.addView(text(Strings.t("نزّله مرة واحدة فقط (") + formatSize(ModelInfo.MODEL_SIZE)
                    + Strings.t(") وبعد ذلك يعمل العزل على هاتفك دون اتصال بالإنترنت، ولا تغادر ملفاتك الجهاز أبدًا. ")
                    + Strings.t("أو استورده من ملف مضغوط أرسله إليك صديق."),
                    14, cSecondary, false), lpMargins(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 4));
            Button download = primaryButton(modelManager.partSize() > 0
                    ? tr("استئناف تنزيل النموذج")
                    : Strings.t("تنزيل النموذج (")
                            + formatSize(ModelInfo.MODEL_SIZE) + ")");
            download.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { startDownload(); }
            });
            card.addView(download, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12));
            card.addView(modelActionRow(Strings.t("استرداد/استيراد النموذج من ملف"),
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { pickModelFile(); }
                    }));
        }
        return card;
    }

    private LinearLayout modelActionRow(String label, View.OnClickListener listener) {
        LinearLayout row = row();
        row.setPadding(0, dp(8), 0, dp(8));
        row.addView(text(label, 15, cAccent, false), weightLp());
        row.addView(text(forwardChevron(), 20, cSecondary, false));
        row.setOnClickListener(listener);
        return row;
    }

    private void confirmDeleteModel() {
        dialogBuilder()
                .setTitle(Strings.t("حذف النموذج؟"))
                .setMessage(Strings.t("ستحتاج إلى تنزيله أو استيراده من جديد (")
                        + formatSize(ModelInfo.MODEL_SIZE) + Strings.t(") قبل أي عملية عزل أخرى."))
                .setPositiveButton(Strings.t("حذف"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        modelManager.delete();
                        modelVerified = false;
                        if (screen == Screen.SETTINGS) showSettings();
                        else showHome();
                    }
                })
                .setNegativeButton(Strings.t("إلغاء"), null)
                .show();
    }

    private void checkModelInBackground() {
        if (!modelManager.isPresent()) {
            modelVerified = false;
            return;
        }
        modelChecking = true;
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = modelManager.verify();
                modelChecking = false;
                modelVerified = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!ok && modelManager.isPresent()) {
                            modelManager.delete();
                            toast(Strings.t("النموذج الموجود تالف فحُذف. جهّزه من الإعدادات."));
                        }
                        if (screen == Screen.HOME) showHome();
                        else if (screen == Screen.SETTINGS) showSettings();
                        else if (screen == Screen.PREPARE) showPrepare();
                    }
                });
            }
        }, "model-verify").start();
    }

    private void refreshModelUi() {
        if (screen == Screen.SETTINGS) showSettings();
        else if (screen == Screen.HOME) showHome();
        else if (screen == Screen.PREPARE) showPrepare();
    }

    private void updateModelProgress(final long done, final long total) {
        ui.post(new Runnable() {
            @Override public void run() {
                View bar = root.findViewWithTag("modelBar");
                View pct = root.findViewWithTag("modelPct");
                if (bar instanceof ProgressBar) {
                    ((ProgressBar) bar).setProgress(
                            (int) (done * 1000 / Math.max(1, total)));
                }
                if (pct instanceof TextView) {
                    int percent = (int) (done * 100 / Math.max(1, total));
                    ((TextView) pct).setText(percent + tr("٪"));
                }
            }
        });
    }

    /** Adapts ModelManager callbacks to a WorkService job body. */
    private abstract static class ModelBody implements WorkService.Body {
        WorkService.Progress progress;
        WorkService.Result result;

        ModelManager.DownloadListener listener(final String doneTitle,
                                               final String doneMessage,
                                               final String openKind) {
            return new ModelManager.DownloadListener() {
                @Override public void onProgress(long done, long total) {
                    if (progress != null && total > 0) {
                        progress.report((float) done / (float) total, null);
                    }
                }
                @Override public void onDone() {
                    result = WorkService.Result.done(doneTitle, doneMessage)
                            .open(openKind, null);
                }
                @Override public void onError(String message) {
                    result = WorkService.Result.error(
                            Strings.t("حدث خطأ"), message)
                            .open("settings", null);
                }
                @Override public void onCancelled() {
                    result = WorkService.Result.cancelled(
                            Strings.t("أُلغي العمل"), Strings.t("أُلغي العمل."))
                            .open("settings", null);
                }
            };
        }
    }

    private void startDownload() {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final ModelBody body = new ModelBody() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                this.progress = progress;
                progress.report(0.01f, tr("جارٍ تنزيل نموذج العزل…"));
                modelManager.download(listener(tr("اكتمل تنزيل النموذج"),
                        tr("أصبح نموذج العزل جاهزًا"), "settings"));
                return result;
            }
            @Override public void onCancel() {
                modelManager.cancelDownload();
            }
        };
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.DOWNLOAD, tr("تنزيل نموذج العزل"),
                tr("نموذج العزل"), body);
        submitWork(job, new Runnable() {
            @Override public void run() { refreshModelUi(); }
        });
    }

    private void exportModel(final boolean share) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        if (!share && DownloadsSaver.isSupported()) {
            String desired = tr("نموذج-عزل-الصوت.zip");
            long modelBytes = modelManager.modelFile().length();
            SaveItem saveItem = new SaveItem(
                    Strings.t("نموذج العزل"), desired, "ZIP",
                    modelBytes > 0 ? modelBytes : 66762490L);
            showSaveDialog(new SaveItem[]{saveItem}, new SaveChoice() {
                @Override public void onChoice(String[] names,
                                               SavePlan.Action[] actions) {
                    startExportModel(false, names[0], actions[0]);
                }
            });
            return;
        }
        startExportModel(share, null, null);
    }

    private void startExportModel(final boolean share,
                                  final String saveName,
                                  final SavePlan.Action saveAction) {
        final Context appContext = getApplicationContext();
        final File zipFile = new File(shareDir(appContext),
                saveName != null ? saveName : tr("نموذج-عزل-الصوت.zip"));
        final ModelBody body = new ModelBody() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                this.progress = progress;
                progress.report(0.02f,
                        tr("جارٍ تجهيز ملف النموذج المضغوط…"));
                modelManager.exportZip(zipFile, listener(
                        tr("أصبح ملف النموذج جاهزًا"),
                        share ? tr("انقر لاختيار تطبيق المشاركة.")
                                : tr("جارٍ الحفظ في مجلد التنزيلات…"),
                        "settings"));
                if (result == null
                        || result.status != WorkState.Status.DONE) {
                    return result;
                }
                if (share) {
                    result.sharePath = zipFile.getAbsolutePath();
                    result.shareMime = "application/zip";
                    return result;
                }
                if (!DownloadsSaver.isSupported()) {
                    result.message = tr("أصبح ملف النموذج جاهزًا.");
                    result.sharePath = zipFile.getAbsolutePath();
                    result.shareMime = "application/zip";
                    return result;
                }
                try {
                    DownloadsSaver.Saved saved = DownloadsSaver.save(
                            appContext, zipFile, zipFile.getName(),
                            "application/zip",
                            saveAction != null ? saveAction
                                    : SavePlan.Action.SAVE);
                    result.message = tr("حُفظ في ") + saved.displayPath;
                } catch (IOException e) {
                    return WorkService.Result.error(tr("تعذّر الحفظ"),
                            e.getMessage()).open("settings", null);
                }
                return result;
            }
            @Override public void onCancel() {
                modelManager.cancelArchive();
            }
        };
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.MODEL_FILE,
                tr("تجهيز ملف النموذج المضغوط"), zipFile.getName(), body);
        submitWork(job, new Runnable() {
            @Override public void run() { refreshModelUi(); }
        });
    }

    private void pickModelFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/zip", "application/x-zip-compressed",
                "application/octet-stream"});
        try {
            startActivityForResult(intent, REQ_IMPORT_MODEL);
        } catch (Exception e) {
            toast(tr("لم يتم العثور على تطبيق ملفات لفتح المنتقي."));
        }
    }

    private void startImportModel(final Uri uri) {
        if (WorkService.isRunning()) {
            toast(tr("توجد عملية أخرى قيد التنفيذ. انتظر حتى تنتهي."));
            return;
        }
        final Context appContext = getApplicationContext();
        final ModelBody body = new ModelBody() {
            @Override public WorkService.Result run(
                    WorkService.Progress progress) {
                this.progress = progress;
                progress.report(0.02f,
                        tr("جارٍ استيراد النموذج والتحقق منه…"));
                final File copy = new File(appContext.getCacheDir(),
                        "import-model.bin");
                try {
                    long total = querySize(uri);
                    InputStream in = appContext.getContentResolver()
                            .openInputStream(uri);
                    if (in == null) {
                        throw new IOException(
                                tr("تعذّرت قراءة الملف المختار."));
                    }
                    OutputStream out = new FileOutputStream(copy);
                    try {
                        byte[] buf = new byte[1 << 16];
                        long done = 0;
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (progress.isCancelled()) {
                                throw new IOException("cancelled");
                            }
                            out.write(buf, 0, n);
                            done += n;
                            if (total > 0) {
                                progress.report(
                                        0.02f + 0.48f * done / total, null);
                            }
                        }
                    } finally {
                        in.close();
                        out.close();
                    }
                } catch (IOException e) {
                    //noinspection ResultOfMethodCallIgnored
                    copy.delete();
                    if ("cancelled".equals(e.getMessage())
                            || progress.isCancelled()) {
                        return WorkService.Result.cancelled(
                                tr("أُلغي الاستيراد"), tr("أُلغي الاستيراد."))
                                .open("settings", null);
                    }
                    return WorkService.Result.error(tr("تعذّر الاستيراد"),
                            e.getMessage()).open("settings", null);
                }
                // Import progress occupies the second half.
                final WorkService.Progress outer = progress;
                ModelManager.DownloadListener base = listener(
                        tr("اكتمل استيراد النموذج"),
                        tr("تم استيراد النموذج وأصبح جاهزًا"), "settings");
                modelManager.importModel(copy,
                        new ModelManager.DownloadListener() {
                            @Override public void onProgress(long done,
                                                             long total) {
                                if (total > 0) {
                                    outer.report(0.5f + 0.5f * done / total,
                                            null);
                                }
                            }
                            @Override public void onDone() { base.onDone(); }
                            @Override public void onError(String m) {
                                base.onError(m);
                            }
                            @Override public void onCancelled() {
                                base.onCancelled();
                            }
                        });
                //noinspection ResultOfMethodCallIgnored
                copy.delete();
                return result;
            }
            @Override public void onCancel() {
                modelManager.cancelArchive();
            }
        };
        WorkService.Job job = new WorkService.Job(
                WorkState.Kind.MODEL_FILE,
                tr("استيراد النموذج والتحقق منه"), displayName(uri), body);
        submitWork(job, new Runnable() {
            @Override public void run() { refreshModelUi(); }
        });
    }
}
