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
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.util.ArrayList;
import java.util.Locale;

public class VlcPlayerActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_URL = "video_url";
    public static final String EXTRA_VIDEO_TITLE = "video_title";

    private static final String PREFS_NAME = "jj_vlc_prefs";
    private static final String KEY_SUB_SIZE = "sub_rel_fontsize";
    private static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String SITE_REFERRER = "https://jj-movies.pages.dev/";

    private static final int[] SUB_SIZE_VALUES = { 22, 16, 13, 10 };
    private static final String[] SUB_SIZE_LABELS = { "Small", "Normal", "Large", "XL" };

    private static final float[] SPEED_VALUES = { 0.75f, 1.0f, 1.25f, 1.5f, 2.0f };
    private static final String[] SPEED_LABELS = { "0.75x", "1x", "1.25x", "1.5x", "2x" };

    private LibVLC libVLC;
    private MediaPlayer mediaPlayer;
    private VLCVideoLayout videoLayout;
    private RelativeLayout controlsOverlay;
    private LinearLayout loadingBrandContainer;
    private TextView tvLoadingSub, tvGestureHud;
    private SeekBar seekBar;
    private TextView tvCurrentTime, tvTotalTime, tvTitle;
    private ImageButton btnPlayPause, btnUnlock, btnRotate;
    private AudioManager audioManager;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String videoUrl = "";
    private String movieDisplayTitle = "JJ Movies";
    private String resumePrefsKey = "";

    private int currentSubFontSize = 16;
    private int speedIndex = 1;
    private int aspectMode = 0;

    private boolean isUserSeeking = false;
    private boolean controlsVisible = true;
    private boolean isLocked = false;
    private boolean isOrientationLocked = false;
    private boolean pausedByLifecycle = false;
    private boolean isActivityFinished = false;
    private long lastSavedPositionMs = 0L;
    private String pendingBufferText = "Buffering...";

    private int savedAudioTrackId = Integer.MIN_VALUE;
    private int savedSpuTrackId = Integer.MIN_VALUE;
    private long pendingResumeMs = 0L;
    private boolean pendingResumeCheck = false;
    private boolean pendingTrackRestore = false;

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

    private final MediaPlayer.ScaleType[] scaleTypes = {
            MediaPlayer.ScaleType.SURFACE_BEST_FIT,
            MediaPlayer.ScaleType.SURFACE_FILL,
            MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
            MediaPlayer.ScaleType.SURFACE_16_9
    };
    private final String[] scaleNames = { "Best Fit", "Fill Screen", "Zoom / Crop", "16:9" };

    private final Runnable hideControlsRunnable = () -> {
        if (controlsOverlay != null && mediaPlayer != null && mediaPlayer.isPlaying()) {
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
        if (!isActivityFinished && loadingBrandContainer != null) {
            if (tvLoadingSub != null) tvLoadingSub.setText(pendingBufferText);
            loadingBrandContainer.setVisibility(View.VISIBLE);
        }
    };

    private final Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && !isUserSeeking) {
                long total = mediaPlayer.getLength();
                long current = mediaPlayer.getTime();
                if (total > 0) {
                    seekBar.setMax((int) total);
                    seekBar.setProgress((int) Math.max(0, current));
                    tvCurrentTime.setText(formatTime(current));
                    tvTotalTime.setText(formatTime(total));
                }
                if (current > 3000L && (total <= 0L || current < total - 8000L)) {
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
        return "resume_ms_" + base;
    }

    private void saveWatchPosition(long currentMs, long totalMs) {
        if (resumePrefsKey.isEmpty() || currentMs < 3000L) return;
        if (totalMs > 15000L && currentMs >= totalMs - 8000L) {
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

    private void snapshotState() {
        if (mediaPlayer != null) {
            long cur = mediaPlayer.getTime();
            long len = mediaPlayer.getLength();
            if (cur > 3000L) saveWatchPosition(cur, len);
            int a = mediaPlayer.getAudioTrack();
            if (a != Integer.MIN_VALUE) savedAudioTrackId = a;
            int s = mediaPlayer.getSpuTrack();
            if (s != Integer.MIN_VALUE) savedSpuTrackId = s;
        }
    }

    private void ensureMusicAudioHealthy() {
        if (audioManager == null) return;
        try {
            int curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (curVol <= 0 && maxVolume > 0) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(1, maxVolume / 3), 0);
            }
        } catch (Exception ignored) {}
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

    private String formatTrackLabel(MediaPlayer.TrackDescription tr, boolean isAudio, int fallbackNum) {
        if (tr.id == -1) return "Disable track";
        String cleaned = cleanRipperTags(tr.name);
        cleaned = cleaned.replaceAll("(?i)^jj\\s*[-:|]?\\s*", "").trim();
        cleaned = cleaned.replaceAll("[\\[\\]]", "").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return isAudio ? ("JJ - Dolby Audio " + fallbackNum) : ("JJ - Subtitle " + fallbackNum);
        }
        return "JJ - " + cleaned;
    }

    private MediaPlayer.TrackDescription findBestDolbyAudioTrack(MediaPlayer.TrackDescription[] tracks) {
        if (tracks == null) return null;
        MediaPlayer.TrackDescription firstValid = null;
        for (MediaPlayer.TrackDescription tr : tracks) {
            if (tr == null || tr.id == -1) continue;
            if (firstValid == null) firstValid = tr;
            String n = tr.name != null ? tr.name.toLowerCase(Locale.US) : "";
            if (n.contains("atmos") || n.contains("truehd") || n.contains("dts")
                    || n.contains("eac3") || n.contains("ddp") || n.contains("ac3")
                    || n.contains("dolby") || n.contains("7.1") || n.contains("5.1")) {
                return tr;
            }
        }
        return firstValid;
    }

    private void restoreSavedTracksIfReady() {
        if (mediaPlayer == null || !pendingTrackRestore) return;
        try {
            if (savedAudioTrackId != Integer.MIN_VALUE) {
                mediaPlayer.setAudioTrack(savedAudioTrackId);
            } else if (mediaPlayer.getAudioTrack() <= 0) {
                MediaPlayer.TrackDescription best = findBestDolbyAudioTrack(mediaPlayer.getAudioTracks());
                if (best != null) mediaPlayer.setAudioTrack(best.id);
            }
            if (savedSpuTrackId != Integer.MIN_VALUE) {
                mediaPlayer.setSpuTrack(savedSpuTrackId);
            }
            mediaPlayer.setAudioDelay(0L);
            pendingTrackRestore = false;
        } catch (Exception ignored) {}
    }

    private void ensureVlcEngine(boolean forceRecreate) {
        if (forceRecreate) {
            if (mediaPlayer != null) {
                try { mediaPlayer.stop(); } catch (Exception ignored) {}
                try { mediaPlayer.detachViews(); } catch (Exception ignored) {}
                try { mediaPlayer.release(); } catch (Exception ignored) {}
                mediaPlayer = null;
            }
            if (libVLC != null) {
                try { libVLC.release(); } catch (Exception ignored) {}
                libVLC = null;
            }
        }
        if (libVLC != null && mediaPlayer != null) return;

        ArrayList<String> options = new ArrayList<>();
        options.add("--aout=audiotrack");
        options.add("--avcodec-hw=any");
        options.add("--avcodec-fast");
        options.add("--audio-time-stretch");
        options.add("--drop-late-frames");
        options.add("--skip-frames");
        options.add("--network-caching=1200");
        options.add("--file-caching=500");
        options.add("--http-reconnect");
        options.add("--http-user-agent=" + MOBILE_UA);
        options.add("--http-referrer=" + SITE_REFERRER);
        options.add("--freetype-rel-fontsize=" + currentSubFontSize);
        options.add("--sub-margin=45");

        libVLC = new LibVLC(this, options);
        mediaPlayer = new MediaPlayer(libVLC);
        mediaPlayer.attachViews(videoLayout, null, false, false);
        mediaPlayer.setVideoScale(scaleTypes[aspectMode]);

        mediaPlayer.setEventListener(event -> runOnUiThread(() -> {
            if (isActivityFinished || mediaPlayer == null) return;
            if (event.type == MediaPlayer.Event.Playing) {
                hideBrandOverlay();
                ensureMusicAudioHealthy();
                if (speedIndex != 1) {
                    try { mediaPlayer.setRate(SPEED_VALUES[speedIndex]); } catch (Exception ignored) {}
                }
                if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_pause);
                if (pendingResumeCheck) {
                    pendingResumeCheck = false;
                    if (pendingResumeMs > 2000L && mediaPlayer.getTime() < 2000L) {
                        mediaPlayer.setTime(pendingResumeMs, false);
                    }
                }
                restoreSavedTracksIfReady();
                scheduleHideControls();
            } else if (event.type == MediaPlayer.Event.TimeChanged) {
                if (loadingBrandContainer != null && loadingBrandContainer.getVisibility() == View.VISIBLE && mediaPlayer.isPlaying()) {
                    hideBrandOverlay();
                }
            } else if (event.type == MediaPlayer.Event.Paused) {
                snapshotState();
                if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_play);
                showControls();
            } else if (event.type == MediaPlayer.Event.Buffering) {
                float pct = event.getBuffering();
                if (pct >= 100f) {
                    hideBrandOverlay();
                } else {
                    int rounded = Math.round(pct);
                    pendingBufferText = rounded >= 5 ? ("Buffering " + rounded + "%") : "Buffering...";
                    if (loadingBrandContainer != null && loadingBrandContainer.getVisibility() == View.VISIBLE) {
                        if (tvLoadingSub != null) tvLoadingSub.setText(pendingBufferText);
                    } else {
                        handler.removeCallbacks(showBufferingDelayedRunnable);
                        handler.postDelayed(showBufferingDelayedRunnable, 450);
                    }
                }
            } else if (event.type == MediaPlayer.Event.EndReached) {
                hideBrandOverlay();
                clearWatchPosition();
                if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_play);
                showControls();
            } else if (event.type == MediaPlayer.Event.EncounteredError) {
                snapshotState();
                hideBrandOverlay();
                Toast.makeText(this, "Playback error. Try another server.", Toast.LENGTH_LONG).show();
            }
        }));
    }

    private void playDirectMedia(long resumeMs, boolean forceRecreate) {
        ensureVlcEngine(forceRecreate);
        pendingResumeMs = resumeMs;
        pendingResumeCheck = true;
        pendingTrackRestore = true;

        Media media = new Media(libVLC, Uri.parse(videoUrl));
        media.setHWDecoderEnabled(true, false);
        media.addOption(":network-caching=1200");
        media.addOption(":file-caching=500");
        media.addOption(":http-reconnect");
        media.addOption(":http-referrer=" + SITE_REFERRER);
        media.addOption(":http-user-agent=" + MOBILE_UA);
        media.addOption(":freetype-rel-fontsize=" + currentSubFontSize);

        if (resumeMs > 2000L) {
            media.addOption(String.format(Locale.US, ":start-time=%.2f", resumeMs / 1000.0f));
        }

        mediaPlayer.setMedia(media);
        media.release();

        showBrandOverlay(resumeMs > 2000L ? ("Resuming " + formatTime(resumeMs) + "...") : "Loading...");
        mediaPlayer.play();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        hideSystemUi();
        setContentView(R.layout.activity_vlc_player);

        String rawUrl = getIntent().getStringExtra(EXTRA_VIDEO_URL);
        String rawTitle = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            Toast.makeText(this, "Invalid video URL", Toast.LENGTH_SHORT).show();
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
        currentSubFontSize = prefs.getInt(KEY_SUB_SIZE, 16);

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            maxVolume = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        }

        RelativeLayout root = findViewById(R.id.vlc_root);
        videoLayout = findViewById(R.id.vlc_video_layout);
        controlsOverlay = findViewById(R.id.controls_overlay);
        loadingBrandContainer = findViewById(R.id.loading_brand_container);
        tvLoadingSub = findViewById(R.id.tv_loading_sub);
        tvGestureHud = findViewById(R.id.tv_gesture_hud);
        seekBar = findViewById(R.id.vlc_seekbar);
        tvCurrentTime = findViewById(R.id.tv_current_time);
        tvTotalTime = findViewById(R.id.tv_total_time);
        tvTitle = findViewById(R.id.tv_video_title);
        btnPlayPause = findViewById(R.id.btn_play_pause);
        btnUnlock = findViewById(R.id.btn_unlock);
        btnRotate = findViewById(R.id.btn_rotate);

        ImageButton btnBack = findViewById(R.id.btn_back);
        ImageButton btnTracks = findViewById(R.id.btn_tracks);
        ImageButton btnAspect = findViewById(R.id.btn_aspect);
        ImageButton btnLock = findViewById(R.id.btn_lock);

        if (tvTitle != null) tvTitle.setText(movieDisplayTitle);

        GestureDetector gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                toggleControls();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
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
                if (mediaPlayer != null) {
                    swipeSeekStartMs = Math.max(0L, mediaPlayer.getTime());
                    swipeSeekTotalMs = Math.max(0L, mediaPlayer.getLength());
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
                    } else if (Math.abs(dx) > swipeThreshold && Math.abs(dx) > Math.abs(dy) && mediaPlayer != null && swipeSeekTotalMs > 0L) {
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
                } else if (gestureMode == 3 && mediaPlayer != null && swipeSeekTotalMs > 0L) {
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
                if (gestureMode == 3 && mediaPlayer != null) {
                    isUserSeeking = false;
                    if (action == MotionEvent.ACTION_UP && swipeSeekTotalMs > 0L) {
                        mediaPlayer.setTime(swipeSeekTargetMs, false);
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
            snapshotState();
            finish();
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
                if (mediaPlayer != null) {
                    mediaPlayer.setTime(sb.getProgress(), false);
                    saveWatchPosition(sb.getProgress(), mediaPlayer.getLength());
                }
                scheduleHideControls();
            }
        });

        playDirectMedia(getSavedWatchPosition(), true);
        handler.post(progressUpdater);
        scheduleHideControls();
    }

    private void showSideBySideTracksDialog() {
        if (mediaPlayer == null) return;
        handler.removeCallbacks(hideControlsRunnable);

        MediaPlayer.TrackDescription[] audioTracks = mediaPlayer.getAudioTracks();
        MediaPlayer.TrackDescription[] spuTracks = mediaPlayer.getSpuTracks();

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

        int initIdx = getCurrentSubSizeIndex();
        LinearLayout sizeHeaderRow = new LinearLayout(this);
        sizeHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeHeaderRow.setPadding(itemPadH, Math.round(12 * density), itemPadH, Math.round(2 * density));

        TextView sizeTitle = new TextView(this);
        sizeTitle.setText("Subtitle Size");
        sizeTitle.setTextColor(Color.parseColor("#94A3B8"));
        sizeTitle.setTextSize(12f);
        sizeTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView sizeValueTv = new TextView(this);
        sizeValueTv.setText(SUB_SIZE_LABELS[initIdx]);
        sizeValueTv.setTextColor(Color.parseColor("#FF6B00"));
        sizeValueTv.setTextSize(12f);
        sizeValueTv.setTypeface(null, Typeface.BOLD);

        sizeHeaderRow.addView(sizeTitle);
        sizeHeaderRow.addView(sizeValueTv);
        rightCol.addView(sizeHeaderRow);

        SeekBar sizeSlider = new SeekBar(this);
        sizeSlider.setMax(SUB_SIZE_VALUES.length - 1);
        sizeSlider.setProgress(initIdx);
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

        int currentAudioId = mediaPlayer.getAudioTrack();
        if (audioTracks != null && audioTracks.length > 0) {
            int aNum = 1;
            for (MediaPlayer.TrackDescription tr : audioTracks) {
                final String label = formatTrackLabel(tr, true, tr.id == -1 ? 0 : aNum++);
                TextView row = buildTrackRow(label, tr.id == currentAudioId, itemPadH, itemPadV);
                row.setOnClickListener(v -> {
                    savedAudioTrackId = tr.id;
                    mediaPlayer.setAudioTrack(tr.id);
                    mediaPlayer.setAudioDelay(0L);
                    ensureMusicAudioHealthy();
                    showGestureHud("🔊 " + label);
                    dialog.dismiss();
                });
                audioList.addView(row);
            }
        }

        int currentSpuId = mediaPlayer.getSpuTrack();
        if (spuTracks != null && spuTracks.length > 0) {
            int sNum = 1;
            for (MediaPlayer.TrackDescription tr : spuTracks) {
                final String label = formatTrackLabel(tr, false, tr.id == -1 ? 0 : sNum++);
                TextView row = buildTrackRow(label, tr.id == currentSpuId, itemPadH, itemPadV);
                row.setOnClickListener(v -> {
                    savedSpuTrackId = tr.id;
                    mediaPlayer.setSpuTrack(tr.id);
                    showGestureHud("💬 " + label);
                    dialog.dismiss();
                });
                subList.addView(row);
            }
        }

        sizeSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (progress >= 0 && progress < SUB_SIZE_LABELS.length) {
                    sizeValueTv.setText(SUB_SIZE_LABELS[progress]);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {}

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                int idx = sb.getProgress();
                int newSize = SUB_SIZE_VALUES[idx];
                if (currentSubFontSize != newSize) {
                    snapshotState();
                    currentSubFontSize = newSize;
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putInt(KEY_SUB_SIZE, newSize).apply();
                    long pos = (mediaPlayer != null && mediaPlayer.getTime() > 0L) ? mediaPlayer.getTime() : getSavedWatchPosition();
                    dialog.dismiss();
                    showGestureHud("Subtitle Size: " + SUB_SIZE_LABELS[idx]);
                    playDirectMedia(pos, true);
                }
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

    private int getCurrentSubSizeIndex() {
        for (int i = 0; i < SUB_SIZE_VALUES.length; i++) {
            if (SUB_SIZE_VALUES[i] == currentSubFontSize) return i;
        }
        return 1;
    }

    private void togglePlayPause() {
        if (mediaPlayer == null) return;
        if (mediaPlayer.isPlaying()) {
            snapshotState();
            mediaPlayer.pause();
            btnPlayPause.setImageResource(R.drawable.ic_vlc_play);
        } else {
            ensureMusicAudioHealthy();
            mediaPlayer.play();
            btnPlayPause.setImageResource(R.drawable.ic_vlc_pause);
        }
    }

    private void seekBy(long deltaMs) {
        if (mediaPlayer == null) return;
        long target = Math.max(0L, mediaPlayer.getTime() + deltaMs);
        mediaPlayer.setTime(target, false);
        saveWatchPosition(target, mediaPlayer.getLength());
    }

    private void cycleAspectRatio() {
        if (mediaPlayer == null) return;
        aspectMode = (aspectMode + 1) % scaleTypes.length;
        mediaPlayer.setVideoScale(scaleTypes[aspectMode]);
        showGestureHud(scaleNames[aspectMode]);
        scheduleHideControls();
    }

    private void cyclePlaybackSpeed() {
        if (mediaPlayer == null) return;
        speedIndex = (speedIndex + 1) % SPEED_VALUES.length;
        try { mediaPlayer.setRate(SPEED_VALUES[speedIndex]); } catch (Exception ignored) {}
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
        snapshotState();
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (mediaPlayer != null && !isLocked) {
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
        snapshotState();
        if (mediaPlayer != null && mediaPlayer.isPlaying()) {
            pausedByLifecycle = true;
            mediaPlayer.pause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        ensureMusicAudioHealthy();
        if (isActivityFinished) return;

        long resumePos = getSavedWatchPosition();
        if (mediaPlayer == null || libVLC == null || (pausedByLifecycle && mediaPlayer.getLength() <= 0L)) {
            pausedByLifecycle = false;
            playDirectMedia(resumePos, false);
            return;
        }
        try {
            mediaPlayer.detachViews();
            mediaPlayer.attachViews(videoLayout, null, false, false);
            mediaPlayer.setVideoScale(scaleTypes[aspectMode]);
            if (pausedByLifecycle || !mediaPlayer.isPlaying()) {
                mediaPlayer.play();
            }
        } catch (Exception e) {
            playDirectMedia(resumePos, true);
        }
        pausedByLifecycle = false;
    }

    @Override
    protected void onStop() {
        super.onStop();
        snapshotState();
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Exception ignored) {}
            pausedByLifecycle = true;
        }
    }

    @Override
    protected void onDestroy() {
        isActivityFinished = true;
        snapshotState();
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (mediaPlayer != null) {
            try { mediaPlayer.detachViews(); } catch (Exception ignored) {}
            try { mediaPlayer.release(); } catch (Exception ignored) {}
            mediaPlayer = null;
        }
        if (libVLC != null) {
            try { libVLC.release(); } catch (Exception ignored) {}
            libVLC = null;
        }
    }
}
