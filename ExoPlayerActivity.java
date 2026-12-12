package com.jjmovies.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@OptIn(markerClass = UnstableApi.class)
public class ExoPlayerActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_URL = "video_url";
    public static final String EXTRA_VIDEO_TITLE = "video_title";

    private static final String PREFS_NAME = "jj_exo_prefs";
    private static final String KEY_SUB_SIZE = "sub_size_idx";
    private static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String SITE_REFERRER = "https://jj-movies.pages.dev/";

    private static final float[] SUB_SIZE_SP = { 15f, 19f, 24f, 29f };
    private static final String[] SUB_SIZE_LABELS = { "Small", "Normal", "Large", "XL" };

    private static final float[] SPEED_VALUES = { 0.75f, 1.0f, 1.25f, 1.5f, 2.0f };
    private static final String[] SPEED_LABELS = { "0.75x", "1x", "1.25x", "1.5x", "2x" };

    private static final int[] RESIZE_MODES = {
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    };
    private static final String[] RESIZE_NAMES = { "Best Fit", "Fill Screen", "Zoom / Crop" };

    private static class QualityItem {
        final String shortLabel;
        final String subLabel;
        final int sortRank;
        final boolean isAuto;
        final TrackGroup group;
        final int trackIndex;

        QualityItem(String shortLabel, String subLabel, int sortRank, boolean isAuto, TrackGroup group, int trackIndex) {
            this.shortLabel = shortLabel;
            this.subLabel = subLabel;
            this.sortRank = sortRank;
            this.isAuto = isAuto;
            this.group = group;
            this.trackIndex = trackIndex;
        }
    }

    private static class TrackItem {
        final String label;
        final boolean isDisable;
        final boolean isSelected;
        final TrackGroup group;
        final int trackIndex;

        TrackItem(String label, boolean isDisable, boolean isSelected, TrackGroup group, int trackIndex) {
            this.label = label;
            this.isDisable = isDisable;
            this.isSelected = isSelected;
            this.group = group;
            this.trackIndex = trackIndex;
        }
    }

    private ExoPlayer player;
    private DefaultTrackSelector trackSelector;
    private PlayerView playerView;
    private RelativeLayout controlsOverlay;
    private LinearLayout loadingBrandContainer;
    private TextView tvLoadingSub, tvGestureHud;
    private SeekBar seekBar;
    private TextView tvCurrentTime, tvTotalTime, tvTitle, btnQuality;
    private ImageButton btnPlayPause, btnUnlock, btnRotate;
    private AudioManager audioManager;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String videoUrl = "";
    private String movieDisplayTitle = "JJ Movies";
    private String resumePrefsKey = "";

    private final List<QualityItem> qualityItems = new ArrayList<>();
    private String selectedQualityLabel = "Auto";
    private int subSizeIdx = 1;
    private int speedIndex = 1;
    private int aspectMode = 0;

    private boolean isUserSeeking = false;
    private boolean controlsVisible = true;
    private boolean isLocked = false;
    private boolean isOrientationLocked = false;
    private boolean isActivityFinished = false;
    private boolean wasPlayingBeforePause = false;
    private long lastSavedPositionMs = 0L;

    // Gesture states: 0=none, 1=brightness, 2=volume, 3=horizontal seek
    private float touchStartX = 0f;
    private float touchStartY = 0f;
    private int gestureMode = 0;
    private float startBrightness = 0.5f;
    private int startVolume = 0;
    private int maxVolume = 15;
    private long swipeSeekStartMs = 0L;
    private long swipeSeekTargetMs = 0L;
    private long swipeSeekTotalMs = 0L;

    private final Runnable hideControlsRunnable = () -> {
        if (controlsOverlay != null && player != null && player.isPlaying()) {
            controlsOverlay.setVisibility(View.GONE);
            controlsVisible = false;
            hideSystemUi();
        }
    };

    private final Runnable hideUnlockRunnable = () -> {
        if (btnUnlock != null) {
            btnUnlock.setVisibility(View.GONE);
            hideSystemUi();
        }
    };

    private final Runnable hideHudRunnable = () -> {
        if (tvGestureHud != null) tvGestureHud.setVisibility(View.GONE);
    };

    private final Runnable showBufferingDelayedRunnable = () -> {
        if (!isActivityFinished && loadingBrandContainer != null && player != null
                && player.getPlaybackState() == Player.STATE_BUFFERING) {
            if (tvLoadingSub != null) tvLoadingSub.setText("Buffering...");
            loadingBrandContainer.setVisibility(View.VISIBLE);
        }
    };

    private final Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            if (player != null && !isUserSeeking) {
                long total = player.getDuration();
                long current = player.getCurrentPosition();
                if (total > 0 && total != C.TIME_UNSET) {
                    seekBar.setMax((int) total);
                    seekBar.setProgress((int) Math.max(0L, current));
                    tvCurrentTime.setText(formatTime(current));
                    tvTotalTime.setText(formatTime(total));
                }
                if (current > 3000L && (total <= 0L || total == C.TIME_UNSET || current < total - 8000L)) {
                    saveWatchPosition(current, total);
                }
            }
            handler.postDelayed(this, 500);
        }
    };

    private String buildResumeKey(String title) {
        String base = (title != null ? title.trim().toLowerCase(Locale.US) : "jj_movies")
                .replaceAll("[^a-z0-9]+", "_");
        if (base.length() > 60) base = base.substring(0, 60);
        if (base.isEmpty()) base = "jj_movies";
        return "exo_resume_ms_" + base;
    }

    private void saveWatchPosition(long currentMs, long totalMs) {
        if (resumePrefsKey.isEmpty() || currentMs < 3000L) return;
        if (totalMs > 15000L && totalMs != C.TIME_UNSET && currentMs >= totalMs - 8000L) {
            clearWatchPosition();
            return;
        }
        lastSavedPositionMs = currentMs;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putLong(resumePrefsKey, currentMs)
                .apply();
    }

    private long getSavedWatchPosition() {
        if (resumePrefsKey.isEmpty()) return 0L;
        long saved = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getLong(resumePrefsKey, 0L);
        return Math.max(saved, lastSavedPositionMs);
    }

    private void clearWatchPosition() {
        lastSavedPositionMs = 0L;
        if (!resumePrefsKey.isEmpty()) {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .remove(resumePrefsKey)
                    .apply();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        hideSystemUi();
        setContentView(R.layout.activity_exo_player);

        String rawUrl = getIntent().getStringExtra(EXTRA_VIDEO_URL);
        String rawTitle = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            Toast.makeText(this, "Invalid stream URL", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (rawTitle != null && !rawTitle.trim().isEmpty()) {
            movieDisplayTitle = rawTitle.trim();
        }
        resumePrefsKey = buildResumeKey(movieDisplayTitle);
        videoUrl = rawUrl.trim()
                .replace(" ", "%20")
                .replace("(", "%28")
                .replace(")", "%29");

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        subSizeIdx = Math.max(0, Math.min(SUB_SIZE_SP.length - 1, prefs.getInt(KEY_SUB_SIZE, 1)));

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            maxVolume = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        }

        RelativeLayout root = findViewById(R.id.vlc_root);
        playerView = findViewById(R.id.exo_player_view);
        controlsOverlay = findViewById(R.id.controls_overlay);
        loadingBrandContainer = findViewById(R.id.loading_brand_container);
        tvLoadingSub = findViewById(R.id.tv_loading_sub);
        tvGestureHud = findViewById(R.id.tv_gesture_hud);
        seekBar = findViewById(R.id.vlc_seekbar);
        tvCurrentTime = findViewById(R.id.tv_current_time);
        tvTotalTime = findViewById(R.id.tv_total_time);
        tvTitle = findViewById(R.id.tv_video_title);
        btnQuality = findViewById(R.id.btn_quality);
        btnPlayPause = findViewById(R.id.btn_play_pause);
        btnUnlock = findViewById(R.id.btn_unlock);
        btnRotate = findViewById(R.id.btn_rotate);

        ImageButton btnBack = findViewById(R.id.btn_back);
        ImageButton btnTracks = findViewById(R.id.btn_tracks);
        ImageButton btnAspect = findViewById(R.id.btn_aspect);
        ImageButton btnLock = findViewById(R.id.btn_lock);

        if (tvTitle != null) tvTitle.setText(movieDisplayTitle);
        applySubtitleStyle();

        GestureDetector gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                toggleControls();
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                if (isLocked) return true;
                int width = root.getWidth();
                if (e.getX() < width / 2f) {
                    seekBy(-10000L);
                    showGestureHud("⏪ -10s");
                } else {
                    seekBy(10000L);
                    showGestureHud("⏩ +10s");
                }
                return true;
            }
        });

        float swipeThreshold = 24f * getResources().getDisplayMetrics().density;

        View.OnTouchListener touchListener = (v, event) -> {
            gestureDetector.onTouchEvent(event);
            if (isLocked) return true;

            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touchStartX = event.getX();
                touchStartY = event.getY();
                gestureMode = 0;
                startBrightness = getCurrentBrightness();
                if (audioManager != null) {
                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                }
                if (player != null) {
                    swipeSeekStartMs = Math.max(0L, player.getCurrentPosition());
                    long dur = player.getDuration();
                    swipeSeekTotalMs = (dur > 0 && dur != C.TIME_UNSET) ? dur : 0L;
                    swipeSeekTargetMs = swipeSeekStartMs;
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = event.getX() - touchStartX;
                float dy = touchStartY - event.getY();
                int w = Math.max(1, root.getWidth());
                int h = Math.max(1, root.getHeight());

                if (gestureMode == 0) {
                    if (Math.abs(dy) > swipeThreshold && Math.abs(dy) > Math.abs(dx)) {
                        gestureMode = (touchStartX < w / 2f) ? 1 : 2;
                    } else if (Math.abs(dx) > swipeThreshold && Math.abs(dx) > Math.abs(dy) && player != null && swipeSeekTotalMs > 0L) {
                        gestureMode = 3;
                        isUserSeeking = true;
                    }
                }

                if (gestureMode == 1) {
                    float delta = dy / (h * 0.65f);
                    float newB = Math.max(0.02f, Math.min(1.0f, startBrightness + delta));
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = newB;
                    getWindow().setAttributes(lp);
                    showGestureHud("☀ Brightness: " + Math.round(newB * 100) + "%");
                } else if (gestureMode == 2 && audioManager != null) {
                    float delta = dy / (h * 0.65f);
                    int newVol = Math.max(0, Math.min(maxVolume, Math.round(startVolume + delta * maxVolume)));
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0);
                    int pct = Math.round((newVol * 100f) / maxVolume);
                    showGestureHud("🔊 Volume: " + pct + "%");
                } else if (gestureMode == 3 && player != null && swipeSeekTotalMs > 0L) {
                    long deltaMs = (long) ((dx / (float) w) * 120000f);
                    swipeSeekTargetMs = Math.max(0L, Math.min(swipeSeekTotalMs, swipeSeekStartMs + deltaMs));
                    long actualDelta = swipeSeekTargetMs - swipeSeekStartMs;
                    String sign = actualDelta >= 0L ? "+" : "-";
                    showGestureHud(sign + formatTime(Math.abs(actualDelta)) + "  (" + formatTime(swipeSeekTargetMs) + ")");
                    if (seekBar != null && tvCurrentTime != null) {
                        seekBar.setProgress((int) swipeSeekTargetMs);
                        tvCurrentTime.setText(formatTime(swipeSeekTargetMs));
                    }
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (gestureMode == 3 && player != null) {
                    isUserSeeking = false;
                    if (action == MotionEvent.ACTION_UP && swipeSeekTotalMs > 0L) {
                        player.seekTo(swipeSeekTargetMs);
                        saveWatchPosition(swipeSeekTargetMs, swipeSeekTotalMs);
                    }
                }
                gestureMode = 0;
            }
            return true;
        };

        root.setOnTouchListener(touchListener);
        controlsOverlay.setOnTouchListener(touchListener);

        if (btnBack != null) btnBack.setOnClickListener(v -> {
            snapshotPosition();
            finish();
        });
        if (btnQuality != null) btnQuality.setOnClickListener(v -> {
            showControls();
            showQualitySelectorDialog();
        });
        if (btnTracks != null) btnTracks.setOnClickListener(v -> {
            showControls();
            showSideBySideTracksDialog();
        });
        if (btnRotate != null) {
            btnRotate.setImageResource(R.drawable.ic_vlc_rotate);
            btnRotate.setOnClickListener(v -> toggleOrientationLock());
            btnRotate.setOnLongClickListener(v -> { manualFlipOrientation(); return true; });
        }
        if (btnPlayPause != null) btnPlayPause.setOnClickListener(v -> {
            togglePlayPause();
            scheduleHideControls();
        });
        if (btnAspect != null) {
            btnAspect.setOnClickListener(v -> cycleAspectRatio());
            btnAspect.setOnLongClickListener(v -> { cyclePlaybackSpeed(); return true; });
        }
        if (btnLock != null) btnLock.setOnClickListener(v -> lockScreen());
        if (btnUnlock != null) btnUnlock.setOnClickListener(v -> unlockScreen());

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    String t = formatTime(progress);
                    tvCurrentTime.setText(t);
                    showGestureHud("⏩ " + t);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                isUserSeeking = true;
                handler.removeCallbacks(hideControlsRunnable);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                isUserSeeking = false;
                if (player != null) {
                    player.seekTo(sb.getProgress());
                    saveWatchPosition(sb.getProgress(), player.getDuration());
                }
                scheduleHideControls();
            }
        });

        initExoPlayer();
        handler.post(progressUpdater);
        scheduleHideControls();
    }

    private void initExoPlayer() {
        // Hardware Dolby / Atmos first, automatic FFmpeg fallback for Dolby AC3/EAC3/DTS on ALL phones
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true);

        trackSelector = new DefaultTrackSelector(this);
        trackSelector.setParameters(
                trackSelector.buildUponParameters()
                        .setAllowAudioMixedMimeTypeAdaptiveness(true)
                        .setAllowVideoMixedMimeTypeAdaptiveness(true)
                        .setExceedAudioConstraintsIfNecessary(true)
                        .setExceedRendererCapabilitiesIfNecessary(true)
                        .build()
        );

        DefaultLoadControl fastLoadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(10000, 30000, 500, 1200)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();

        DefaultBandwidthMeter fastBandwidth = new DefaultBandwidthMeter.Builder(this)
                .setInitialBitrateEstimate(1_500_000L)
                .build();

        player = new ExoPlayer.Builder(this, renderersFactory)
                .setTrackSelector(trackSelector)
                .setLoadControl(fastLoadControl)
                .setBandwidthMeter(fastBandwidth)
                .build();

        playerView.setPlayer(player);
        playerView.setResizeMode(RESIZE_MODES[aspectMode]);

        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", SITE_REFERRER);

        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent(MOBILE_UA)
                .setDefaultRequestProperties(headers)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000);

        MediaItem mediaItem = MediaItem.fromUri(Uri.parse(videoUrl));
        MediaSource mediaSource;
        if (videoUrl.toLowerCase(Locale.US).contains(".m3u8")) {
            mediaSource = new HlsMediaSource.Factory(httpFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem);
        } else {
            mediaSource = new DefaultMediaSourceFactory(httpFactory)
                    .createMediaSource(mediaItem);
        }

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (isActivityFinished) return;
                if (playbackState == Player.STATE_BUFFERING) {
                    handler.removeCallbacks(showBufferingDelayedRunnable);
                    handler.postDelayed(showBufferingDelayedRunnable, 450);
                } else if (playbackState == Player.STATE_READY) {
                    hideBrandOverlay();
                    rebuildQualityOptions();
                } else if (playbackState == Player.STATE_ENDED) {
                    hideBrandOverlay();
                    clearWatchPosition();
                    if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_play);
                    showControls();
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (isActivityFinished) return;
                if (btnPlayPause != null) {
                    btnPlayPause.setImageResource(isPlaying ? R.drawable.ic_vlc_pause : R.drawable.ic_vlc_play);
                }
                if (isPlaying) {
                    hideBrandOverlay();
                    scheduleHideControls();
                } else {
                    snapshotPosition();
                    showControls();
                }
            }

            @Override
            public void onTracksChanged(@NonNull Tracks tracks) {
                if (isActivityFinished) return;
                rebuildQualityOptions();
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (isActivityFinished) return;
                snapshotPosition();
                hideBrandOverlay();
                Toast.makeText(ExoPlayerActivity.this, "Playback error. Try another server.", Toast.LENGTH_LONG).show();
            }
        });

        long savedPos = getSavedWatchPosition();
        showBrandOverlay(savedPos > 3000L ? ("Resuming " + formatTime(savedPos) + "...") : "Loading...");

        player.setMediaSource(mediaSource);
        if (savedPos > 3000L) {
            player.seekTo(savedPos);
        }
        player.setPlayWhenReady(true);
        player.prepare();
    }

    private void applySubtitleStyle() {
        if (playerView == null) return;
        SubtitleView subView = playerView.getSubtitleView();
        if (subView == null) return;
        subView.setApplyEmbeddedStyles(false);
        subView.setApplyEmbeddedFontSizes(false);
        subView.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, SUB_SIZE_SP[subSizeIdx]);
        subView.setStyle(new CaptionStyleCompat(
                Color.WHITE,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                Typeface.DEFAULT_BOLD
        ));
    }

    private void rebuildQualityOptions() {
        if (player == null) return;
        Tracks tracks = player.getCurrentTracks();
        List<QualityItem> found = new ArrayList<>();
        Set<String> seenLabels = new HashSet<>();

        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_VIDEO) continue;
            TrackGroup mediaGroup = group.getMediaTrackGroup();
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                Format fmt = group.getTrackFormat(i);
                int w = Math.max(0, fmt.width);
                int h = Math.max(0, fmt.height);
                int longSide = Math.max(w, h);
                int shortSide = Math.min(w, h);

                String shortLabel;
                String subLabel;
                int rank;
                if (longSide >= 3200 || shortSide >= 1800) {
                    shortLabel = "4K UHD";
                    subLabel = "Up to 2160p";
                    rank = 2160;
                } else if (longSide >= 1600 || shortSide >= 960) {
                    shortLabel = "Full HD";
                    subLabel = "Up to 1080p";
                    rank = 1080;
                } else if (longSide >= 1100 || shortSide >= 650) {
                    shortLabel = "HD";
                    subLabel = "Up to 720p";
                    rank = 720;
                } else if (longSide >= 780 || shortSide >= 420) {
                    shortLabel = "SD";
                    subLabel = "Up to 480p";
                    rank = 480;
                } else if (longSide >= 580 || shortSide >= 300) {
                    shortLabel = "Data Saver";
                    subLabel = "Up to 360p";
                    rank = 360;
                } else if (longSide > 0) {
                    shortLabel = "Low";
                    subLabel = "Up to 240p";
                    rank = 240;
                } else {
                    continue;
                }

                if (seenLabels.contains(shortLabel)) continue;
                seenLabels.add(shortLabel);
                found.add(new QualityItem(shortLabel, subLabel, rank, false, mediaGroup, i));
            }
        }

        if (found.isEmpty()) return;

        Collections.sort(found, (a, b) -> Integer.compare(b.sortRank, a.sortRank));
        qualityItems.clear();
        qualityItems.add(new QualityItem("Auto", "Recommended", 99999, true, null, -1));
        qualityItems.addAll(found);

        if (btnQuality != null) {
            btnQuality.setText("⚙ " + selectedQualityLabel);
            btnQuality.setVisibility(View.VISIBLE);
        }
    }

    private void showQualitySelectorDialog() {
        if (qualityItems.isEmpty() || trackSelector == null) return;
        handler.removeCallbacks(hideControlsRunnable);

        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(16 * density);
        int itemPadV = Math.round(11 * density);
        int itemPadH = Math.round(14 * density);

        GradientDrawable dialogBg = new GradientDrawable();
        dialogBg.setColor(Color.parseColor("#EB0D111C"));
        dialogBg.setCornerRadius(16 * density);
        dialogBg.setStroke(Math.round(1.4f * density), Color.parseColor("#B3FF2450"));

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setBackground(dialogBg);
        container.setPadding(pad, pad, pad, pad);

        TextView header = new TextView(this);
        header.setText("Video Quality");
        header.setTextColor(Color.WHITE);
        header.setTextSize(16.5f);
        header.setTypeface(null, Typeface.BOLD);
        header.setPadding(Math.round(6 * density), Math.round(2 * density), Math.round(6 * density), Math.round(10 * density));
        container.addView(header);

        View topDiv = new View(this);
        topDiv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(1 * density)));
        topDiv.setBackgroundColor(Color.parseColor("#2A3245"));
        container.addView(topDiv);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, Math.round(8 * density), 0, 0);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(container)
                .setOnDismissListener(d -> {
                    hideSystemUi();
                    scheduleHideControls();
                })
                .create();

        for (QualityItem opt : qualityItems) {
            final boolean isSelected = opt.shortLabel.equals(selectedQualityLabel);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rowLp.bottomMargin = Math.round(4 * density);
            row.setLayoutParams(rowLp);
            row.setPadding(itemPadH, itemPadV, itemPadH, itemPadV);

            if (isSelected) {
                GradientDrawable selBg = new GradientDrawable();
                selBg.setColor(Color.parseColor("#2E3A2229"));
                selBg.setCornerRadius(12 * density);
                row.setBackground(selBg);
            }

            TextView tvLeft = new TextView(this);
            tvLeft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tvLeft.setText((isSelected ? "✓   " : "      ") + opt.shortLabel);
            tvLeft.setTextColor(isSelected ? Color.WHITE : Color.parseColor("#E2E8F0"));
            tvLeft.setTextSize(15f);
            tvLeft.setTypeface(null, isSelected ? Typeface.BOLD : Typeface.NORMAL);

            TextView tvBadge = new TextView(this);
            tvBadge.setText(opt.subLabel);
            if (opt.isAuto) {
                GradientDrawable pillBg = new GradientDrawable();
                pillBg.setColor(Color.parseColor("#FF6B00"));
                pillBg.setCornerRadius(12 * density);
                tvBadge.setBackground(pillBg);
                tvBadge.setTextColor(Color.WHITE);
                tvBadge.setPadding(Math.round(10 * density), Math.round(3 * density), Math.round(10 * density), Math.round(3 * density));
                tvBadge.setTextSize(11f);
            } else {
                tvBadge.setTextColor(isSelected ? Color.parseColor("#FF6B00") : Color.parseColor("#94A3B8"));
                tvBadge.setTextSize(12f);
            }
            tvBadge.setTypeface(null, Typeface.BOLD);

            row.addView(tvLeft);
            row.addView(tvBadge);

            row.setOnClickListener(v -> {
                dialog.dismiss();
                if (isSelected) return;
                selectedQualityLabel = opt.shortLabel;
                if (opt.isAuto) {
                    trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                    .build()
                    );
                } else {
                    trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                    .setOverrideForType(new TrackSelectionOverride(opt.group, opt.trackIndex))
                                    .build()
                    );
                }
                if (btnQuality != null) btnQuality.setText("⚙ " + opt.shortLabel);
                showGestureHud("🎬 Quality: " + opt.shortLabel);
            });

            list.addView(row);
        }

        scroll.addView(list);
        container.addView(scroll);

        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams wlp = win.getAttributes();
            wlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            wlp.width = Math.round(330 * density);
            wlp.x = Math.round(18 * density);
            wlp.dimAmount = 0.25f;
            win.setAttributes(wlp);
        }
    }

    private String cleanRipperTags(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceAll("(?i)https?://\\S+", " ");
        s = s.replaceAll("(?i)www\\.[a-z0-9._-]+", " ");
        s = s.replaceAll("(?i)\\b[a-z0-9-]+\\.(cool|com|net|org|in|me|cc|lol|xyz|site|club|live|to|ws|mov|tv|info|pro|top|vip|co|io)\\b", " ");
        s = s.replaceAll("(?i)(@[a-z0-9_]+|t\\.me/\\S+)", " ");
        s = s.replaceAll("(?i)\\b(www|cool)\\b", " ");
        s = s.replaceAll("(?i)team\\s*movies", " ");
        s = s.replaceAll("(?i)1\\s*tamil\\s*mv|tamil\\s*mv|tamil\\s*rockers|movie\\s*rulz|bolly\\s*4u|katmoviehd|vegamovies|uhdmovies|olamovies|filmyzilla|desiremovies|hdhub4u|mkvcinemas|ssrmovies|worldfree4u|telly|hon3y|psa|yify|rarbg|flux|ntb|cmrg|qxr|utr|tigole", " ");
        s = s.replaceAll("(?i)^\\s*(audio|track)\\s*\\d*\\s*[-:|]?\\s*", "");
        s = s.replaceAll("\\[\\s*\\]", "").replaceAll("\\(\\s*\\)", "");
        s = s.replaceAll("\\s*-\\s*-\\s*", " - ");
        s = s.replaceAll("^[\\s\\-:|.]+|[\\s\\-:|.]+$", "");
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    private String resolveLanguageDisplay(String langCode, String rawLabel) {
        String combined = ((rawLabel != null ? rawLabel : "") + " " + (langCode != null ? langCode : "")).toLowerCase(Locale.US);
        if (combined.contains("telugu") || combined.matches(".*\\b(tel|te)\\b.*")) return "Telugu";
        if (combined.contains("hindi") || combined.matches(".*\\b(hin|hi)\\b.*")) return "Hindi";
        if (combined.contains("tamil") || combined.matches(".*\\b(tam|ta)\\b.*")) return "Tamil";
        if (combined.contains("english") || combined.matches(".*\\b(eng|en)\\b.*")) return "English";
        if (combined.contains("malayalam") || combined.matches(".*\\b(mal|ml)\\b.*")) return "Malayalam";
        if (combined.contains("kannada") || combined.matches(".*\\b(kan|kn)\\b.*")) return "Kannada";
        if (combined.contains("bengali") || combined.matches(".*\\b(ben|bn)\\b.*")) return "Bengali";
        if (combined.contains("marathi") || combined.matches(".*\\b(mar|mr)\\b.*")) return "Marathi";
        if (combined.contains("japanese") || combined.matches(".*\\b(jpn|ja)\\b.*")) return "Japanese";
        if (combined.contains("korean") || combined.matches(".*\\b(kor|ko)\\b.*")) return "Korean";
        if (langCode != null && !langCode.trim().isEmpty() && !"und".equalsIgnoreCase(langCode.trim())) {
            String disp = Locale.forLanguageTag(langCode.trim()).getDisplayLanguage(Locale.ENGLISH);
            if (disp != null && !disp.isEmpty()) {
                return disp.substring(0, 1).toUpperCase(Locale.US) + disp.substring(1);
            }
        }
        return "";
    }

    private String formatExoAudioLabel(Format fmt, int fallbackNum) {
        String lang = resolveLanguageDisplay(fmt.language, fmt.label);
        String cleaned = cleanRipperTags(fmt.label);

        String codecTag = "";
        String mime = fmt.sampleMimeType != null ? fmt.sampleMimeType.toLowerCase(Locale.US) : "";
        if (mime.contains("eac3-joc")) codecTag = "Atmos";
        else if (mime.contains("eac3")) codecTag = "DD+";
        else if (mime.contains("ac3")) codecTag = "DD";
        else if (mime.contains("dts")) codecTag = "DTS";
        else if (mime.contains("truehd")) codecTag = "TrueHD";

        String chTag = "";
        if (fmt.channelCount >= 8) chTag = "7.1";
        else if (fmt.channelCount >= 6) chTag = "5.1";
        else if (fmt.channelCount == 2) chTag = "2.0";

        String tech = (codecTag + (codecTag.isEmpty() || chTag.isEmpty() ? "" : " ") + chTag).trim();

        if (!lang.isEmpty()) {
            return tech.isEmpty() ? ("JJ - " + lang) : ("JJ - " + lang + " • " + tech);
        }
        if (!cleaned.isEmpty()) {
            return "JJ - " + cleaned;
        }
        return tech.isEmpty() ? ("JJ - Audio " + fallbackNum) : ("JJ - Audio " + fallbackNum + " • " + tech);
    }

    private String formatExoSubLabel(Format fmt, int fallbackNum) {
        String lang = resolveLanguageDisplay(fmt.language, fmt.label);
        if (!lang.isEmpty()) return "JJ - " + lang;
        String cleaned = cleanRipperTags(fmt.label);
        if (!cleaned.isEmpty()) return "JJ - " + cleaned;
        return "JJ - Subtitle " + fallbackNum;
    }

    private void showSideBySideTracksDialog() {
        if (player == null || trackSelector == null) return;
        handler.removeCallbacks(hideControlsRunnable);

        Tracks tracks = player.getCurrentTracks();
        boolean audioDisabled = trackSelector.getParameters().disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO);
        boolean textDisabled = trackSelector.getParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);

        List<TrackItem> audioItems = new ArrayList<>();
        audioItems.add(new TrackItem("Disable track", true, audioDisabled, null, -1));

        List<TrackItem> subItems = new ArrayList<>();
        boolean anySubSelected = false;

        int aNum = 1;
        int sNum = 1;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() == C.TRACK_TYPE_AUDIO) {
                TrackGroup tg = group.getMediaTrackGroup();
                for (int i = 0; i < group.length; i++) {
                    Format fmt = group.getTrackFormat(i);
                    boolean sel = !audioDisabled && group.isTrackSelected(i);
                    audioItems.add(new TrackItem(formatExoAudioLabel(fmt, aNum++), false, sel, tg, i));
                }
            } else if (group.getType() == C.TRACK_TYPE_TEXT) {
                TrackGroup tg = group.getMediaTrackGroup();
                for (int i = 0; i < group.length; i++) {
                    Format fmt = group.getTrackFormat(i);
                    boolean sel = !textDisabled && group.isTrackSelected(i);
                    if (sel) anySubSelected = true;
                    subItems.add(new TrackItem(formatExoSubLabel(fmt, sNum++), false, sel, tg, i));
                }
            }
        }
        subItems.add(0, new TrackItem("Disable track", true, textDisabled || !anySubSelected, null, -1));

        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(14 * density);
        int itemPadV = Math.round(9 * density);
        int itemPadH = Math.round(10 * density);

        GradientDrawable dialogBg = new GradientDrawable();
        dialogBg.setColor(Color.parseColor("#EB0D111C"));
        dialogBg.setCornerRadius(14 * density);
        dialogBg.setStroke(Math.round(1 * density), Color.parseColor("#2A2F3D"));

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setBackground(dialogBg);
        container.setPadding(pad, pad, pad, pad);

        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        leftCol.setPadding(0, 0, Math.round(8 * density), 0);

        TextView audioHeader = new TextView(this);
        audioHeader.setText("Audio");
        audioHeader.setTextColor(Color.WHITE);
        audioHeader.setTextSize(15f);
        audioHeader.setTypeface(null, Typeface.BOLD);
        audioHeader.setPadding(itemPadH, Math.round(4 * density), itemPadH, Math.round(8 * density));
        leftCol.addView(audioHeader);

        ScrollView audioScroll = new ScrollView(this);
        LinearLayout audioList = new LinearLayout(this);
        audioList.setOrientation(LinearLayout.VERTICAL);
        audioScroll.addView(audioList);
        leftCol.addView(audioScroll);

        View divider = new View(this);
        divider.setLayoutParams(new LinearLayout.LayoutParams(Math.round(1 * density), ViewGroup.LayoutParams.MATCH_PARENT));
        divider.setBackgroundColor(Color.parseColor("#2A2F3D"));

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rightCol.setPadding(Math.round(8 * density), 0, 0, 0);

        TextView subHeader = new TextView(this);
        subHeader.setText("Subtitles");
        subHeader.setTextColor(Color.WHITE);
        subHeader.setTextSize(15f);
        subHeader.setTypeface(null, Typeface.BOLD);
        subHeader.setPadding(itemPadH, Math.round(4 * density), itemPadH, Math.round(8 * density));
        rightCol.addView(subHeader);

        ScrollView subScroll = new ScrollView(this);
        LinearLayout subList = new LinearLayout(this);
        subList.setOrientation(LinearLayout.VERTICAL);
        subScroll.addView(subList);
        rightCol.addView(subScroll);

        LinearLayout sizeHeaderRow = new LinearLayout(this);
        sizeHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeHeaderRow.setPadding(itemPadH, Math.round(12 * density), itemPadH, Math.round(2 * density));

        TextView sizeTitle = new TextView(this);
        sizeTitle.setText("Subtitle Size");
        sizeTitle.setTextColor(Color.parseColor("#94A3B8"));
        sizeTitle.setTextSize(12f);
        sizeTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView sizeValueTv = new TextView(this);
        sizeValueTv.setText(SUB_SIZE_LABELS[subSizeIdx]);
        sizeValueTv.setTextColor(Color.parseColor("#FF6B00"));
        sizeValueTv.setTextSize(12f);
        sizeValueTv.setTypeface(null, Typeface.BOLD);

        sizeHeaderRow.addView(sizeTitle);
        sizeHeaderRow.addView(sizeValueTv);
        rightCol.addView(sizeHeaderRow);

        SeekBar sizeSlider = new SeekBar(this);
        sizeSlider.setMax(SUB_SIZE_SP.length - 1);
        sizeSlider.setProgress(subSizeIdx);
        sizeSlider.setProgressTintList(ColorStateList.valueOf(Color.parseColor("#FF6B00")));
        sizeSlider.setThumbTintList(ColorStateList.valueOf(Color.parseColor("#FF6B00")));
        sizeSlider.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#55FFFFFF")));
        sizeSlider.setPadding(itemPadH, Math.round(4 * density), itemPadH, Math.round(4 * density));
        rightCol.addView(sizeSlider);

        container.addView(leftCol);
        container.addView(divider);
        container.addView(rightCol);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(container)
                .setOnDismissListener(d -> {
                    hideSystemUi();
                    scheduleHideControls();
                })
                .create();

        for (TrackItem item : audioItems) {
            TextView tv = buildTrackRow(item.label, item.isSelected, itemPadH, itemPadV);
            tv.setOnClickListener(v -> {
                if (item.isDisable) {
                    trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                                    .build()
                    );
                    showGestureHud("🔇 Audio Disabled");
                } else {
                    trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                    .setOverrideForType(new TrackSelectionOverride(item.group, item.trackIndex))
                                    .build()
                    );
                    showGestureHud("🔊 " + item.label);
                }
                dialog.dismiss();
            });
            audioList.addView(tv);
        }

        for (TrackItem item : subItems) {
            TextView tv = buildTrackRow(item.label, item.isSelected, itemPadH, itemPadV);
            tv.setOnClickListener(v -> {
                if (item.isDisable) {
                    trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                    .build()
                    );
                    showGestureHud("💬 Subtitles Off");
                } else {
                    trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                    .setOverrideForType(new TrackSelectionOverride(item.group, item.trackIndex))
                                    .build()
                    );
                    showGestureHud("💬 " + item.label);
                }
                dialog.dismiss();
            });
            subList.addView(tv);
        }

        sizeSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (progress >= 0 && progress < SUB_SIZE_LABELS.length) {
                    subSizeIdx = progress;
                    sizeValueTv.setText(SUB_SIZE_LABELS[progress]);
                    applySubtitleStyle();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {}

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_SUB_SIZE, subSizeIdx)
                        .apply();
                showGestureHud("Subtitle Size: " + SUB_SIZE_LABELS[subSizeIdx]);
            }
        });

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
    }

    private TextView buildTrackRow(String label, boolean selected, int padH, int padV) {
        TextView tv = new TextView(this);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setText((selected ? "✓  " : "    ") + label);
        tv.setTextSize(13.5f);
        tv.setTextColor(selected ? Color.WHITE : Color.parseColor("#B5BCCB"));
        tv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        tv.setPadding(padH, padV, padH, padV);
        return tv;
    }

    private void snapshotPosition() {
        if (player != null) {
            long cur = player.getCurrentPosition();
            long dur = player.getDuration();
            if (cur > 3000L) saveWatchPosition(cur, dur);
        }
    }

    private void togglePlayPause() {
        if (player == null) return;
        if (player.isPlaying()) {
            snapshotPosition();
            player.pause();
        } else {
            player.play();
        }
    }

    private void seekBy(long deltaMs) {
        if (player == null) return;
        long dur = player.getDuration();
        long target = Math.max(0L, player.getCurrentPosition() + deltaMs);
        if (dur > 0 && dur != C.TIME_UNSET) target = Math.min(dur, target);
        player.seekTo(target);
        saveWatchPosition(target, dur);
    }

    private void cycleAspectRatio() {
        if (playerView == null) return;
        aspectMode = (aspectMode + 1) % RESIZE_MODES.length;
        playerView.setResizeMode(RESIZE_MODES[aspectMode]);
        showGestureHud(RESIZE_NAMES[aspectMode]);
        scheduleHideControls();
    }

    private void cyclePlaybackSpeed() {
        if (player == null) return;
        speedIndex = (speedIndex + 1) % SPEED_VALUES.length;
        player.setPlaybackParameters(new PlaybackParameters(SPEED_VALUES[speedIndex]));
        showGestureHud("⚡ Speed: " + SPEED_LABELS[speedIndex]);
        scheduleHideControls();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    private void showBrandOverlay(String subText) {
        handler.removeCallbacks(showBufferingDelayedRunnable);
        if (loadingBrandContainer == null) return;
        if (tvLoadingSub != null && subText != null) tvLoadingSub.setText(subText);
        loadingBrandContainer.setVisibility(View.VISIBLE);
    }

    private void hideBrandOverlay() {
        handler.removeCallbacks(showBufferingDelayedRunnable);
        if (loadingBrandContainer != null) loadingBrandContainer.setVisibility(View.GONE);
    }

    private void showGestureHud(String text) {
        if (tvGestureHud == null) return;
        tvGestureHud.setText(text);
        tvGestureHud.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideHudRunnable);
        handler.postDelayed(hideHudRunnable, 1000);
    }

    private void showControls() {
        if (isLocked) return;
        if (controlsOverlay != null) {
            controlsOverlay.setVisibility(View.VISIBLE);
            controlsVisible = true;
        }
        scheduleHideControls();
    }

    private void toggleControls() {
        if (isLocked) {
            if (btnUnlock != null) {
                btnUnlock.setVisibility(View.VISIBLE);
                handler.removeCallbacks(hideUnlockRunnable);
                handler.postDelayed(hideUnlockRunnable, 3000);
            }
            return;
        }
        if (controlsVisible) {
            handler.removeCallbacks(hideControlsRunnable);
            controlsOverlay.setVisibility(View.GONE);
            controlsVisible = false;
            hideSystemUi();
        } else {
            showControls();
        }
    }

    private void lockScreen() {
        isLocked = true;
        handler.removeCallbacks(hideControlsRunnable);
        if (controlsOverlay != null) {
            controlsOverlay.setVisibility(View.GONE);
            controlsVisible = false;
        }
        if (btnUnlock != null) {
            btnUnlock.setVisibility(View.VISIBLE);
            handler.removeCallbacks(hideUnlockRunnable);
            handler.postDelayed(hideUnlockRunnable, 3000);
        }
        hideSystemUi();
        Toast.makeText(this, "Screen Locked", Toast.LENGTH_SHORT).show();
    }

    private void unlockScreen() {
        isLocked = false;
        handler.removeCallbacks(hideUnlockRunnable);
        if (btnUnlock != null) btnUnlock.setVisibility(View.GONE);
        showControls();
        Toast.makeText(this, "Screen Unlocked", Toast.LENGTH_SHORT).show();
    }

    private void toggleOrientationLock() {
        if (!isOrientationLocked) {
            isOrientationLocked = true;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED);
            if (btnRotate != null) btnRotate.setImageResource(R.drawable.ic_vlc_orient_lock);
            showGestureHud("Orientation Locked");
        } else {
            isOrientationLocked = false;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            if (btnRotate != null) btnRotate.setImageResource(R.drawable.ic_vlc_rotate);
            showGestureHud("Landscape Auto-Rotate");
        }
        scheduleHideControls();
    }

    private void manualFlipOrientation() {
        int current = getResources().getConfiguration().orientation;
        isOrientationLocked = true;
        if (current == Configuration.ORIENTATION_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            showGestureHud("Portrait Locked");
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            showGestureHud("Landscape Locked");
        }
        if (btnRotate != null) btnRotate.setImageResource(R.drawable.ic_vlc_orient_lock);
        scheduleHideControls();
    }

    private void scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable);
        handler.postDelayed(hideControlsRunnable, 4000);
    }

    private String formatTime(long ms) {
        if (ms <= 0) return "0:00";
        long totalSec = ms / 1000;
        long hours = totalSec / 3600;
        long mins = (totalSec % 3600) / 60;
        long secs = totalSec % 60;
        if (hours > 0) return String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs);
        return String.format(Locale.US, "%d:%02d", mins, secs);
    }

    private float getCurrentBrightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b >= 0f) return b;
        try {
            int sys = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS);
            return Math.max(0.05f, Math.min(1f, sys / 255f));
        } catch (Exception e) {
            return 0.5f;
        }
    }

    @Override
    public void onBackPressed() {
        if (isLocked) {
            toggleControls();
            return;
        }
        snapshotPosition();
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (player != null && !isLocked) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                togglePlayPause();
                showControls();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                seekBy(10000L);
                showGestureHud("⏩ +10s");
                showControls();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
                seekBy(-10000L);
                showGestureHud("⏪ -10s");
                showControls();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        snapshotPosition();
        if (player != null) {
            wasPlayingBeforePause = player.isPlaying();
            player.pause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        if (player != null && wasPlayingBeforePause) {
            player.play();
        }
        wasPlayingBeforePause = false;
    }

    @Override
    protected void onDestroy() {
        isActivityFinished = true;
        snapshotPosition();
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            player.release();
            player = null;
        }
    }
}
