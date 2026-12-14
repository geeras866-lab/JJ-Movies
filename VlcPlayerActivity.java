package com.jj.movies;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONArray;
import org.json.JSONObject;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class VlcPlayerActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_URL = "video_url";
    public static final String EXTRA_SAVER_URL = "saver_url";
    public static final String EXTRA_AUDIO_TRACKS_JSON = "audio_tracks_json";
    public static final String EXTRA_VIDEO_TITLE = "video_title";

    private static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String SITE_REFERRER = "https://jj-movies.pages.dev/";

    private LibVLC libVLC;
    private MediaPlayer mediaPlayer;
    private VLCVideoLayout videoLayout;

    private RelativeLayout controlsOverlay;
    private View loadingBox;
    private TextView tvBufferingText, tvTitle, tvCurrentTime, tvTotalTime, tvGestureInfo;
    private SeekBar seekBar;
    private ImageButton btnPlayPause, btnBack, btnTracks, btnAspect, btnRew, btnFwd;

    private SharedPreferences resumePrefs;
    private String resumeKey = "";
    private String movieDisplayTitle = "JJ Movies";
    private String activePlaybackUrl = "";

    private static class QualityOption {
        final String label;
        final String url;
        QualityOption(String label, String url) {
            this.label = label;
            this.url = url;
        }
    }

    private static class ExternalAudioTrack {
        final String label;
        final String url;
        boolean attached = false;
        int assignedTrackId = Integer.MIN_VALUE;
        ExternalAudioTrack(String label, String url) {
            this.label = label;
            this.url = url;
        }
    }

    private final List<QualityOption> qualityOptions = new ArrayList<>();
    private final List<ExternalAudioTrack> externalAudioTracks = new ArrayList<>();
    private final Set<Integer> trackIdsBeforeSlave = new HashSet<>();

    private int selectedQualityIndex = 0;
    private int activeExternalAudioIndex = -1;
    private int pendingSlaveTrackIndex = -1;
    private int subtitleSizeIndex = 1;
    private final String[] subSizeLabels = { "Small", "Normal", "Large", "Extra Large" };
    private final String[] subRelValues = { "24", "18", "14", "10" };

    private final MediaPlayer.ScaleType[] scaleTypes = {
        MediaPlayer.ScaleType.SURFACE_BEST_FIT,
        MediaPlayer.ScaleType.SURFACE_FILL,
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
        MediaPlayer.ScaleType.SURFACE_16_9
    };
    private final String[] scaleNames = { "Best Fit", "Fill Screen", "Zoom / Crop", "16:9" };
    private int aspectMode = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audioManager;
    private GestureDetector gestureDetector;

    private boolean isActivityFinished = false;
    private boolean isUserSeeking = false;
    private boolean controlsVisible = true;
    private boolean audioTrackInitialized = false;
    private boolean userDisabledAudio = false;
    private String userSelectedAudioName = "";
    private int userSelectedAudioIndex = -1;

    // Horizontal swipe seek state
    private float touchDownX = 0f;
    private float touchDownY = 0f;
    private boolean isSwipeSeeking = false;
    private long swipeSeekStartMs = 0L;
    private long swipeSeekTotalMs = 0L;
    private long swipeSeekTargetMs = 0L;

    private final Runnable hideControlsRunnable = () -> {
        if (controlsOverlay != null && mediaPlayer != null && mediaPlayer.isPlaying() && !isUserSeeking) {
            controlsOverlay.setVisibility(View.GONE);
            controlsVisible = false;
            hideSystemUi();
        }
    };

    private final Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            if (!isActivityFinished && !isUserSeeking && !isSwipeSeeking && mediaPlayer != null) {
                long total = mediaPlayer.getLength();
                long current = mediaPlayer.getTime();
                if (total > 0) {
                    seekBar.setMax((int) total);
                    seekBar.setProgress((int) Math.max(0, current));
                    tvCurrentTime.setText(formatTime(current));
                    tvTotalTime.setText(formatTime(total));
                    saveWatchPosition(current, total);
                }
                if (!userDisabledAudio && mediaPlayer.isPlaying() && (!audioTrackInitialized || mediaPlayer.getAudioTrack() <= 0)) {
                    ensureActiveAudioTrack();
                }
            }
            if (!isActivityFinished) {
                handler.postDelayed(this, 500);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();
        setContentView(R.layout.activity_vlc_player);

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        String hdUrl = normalizeStreamTarget(getIntent().getStringExtra(EXTRA_VIDEO_URL));
        String saverUrl = normalizeStreamTarget(getIntent().getStringExtra(EXTRA_SAVER_URL));
        String audioJson = getIntent().getStringExtra(EXTRA_AUDIO_TRACKS_JSON);
        String titleExtra = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
        if (titleExtra != null && !titleExtra.trim().isEmpty()) {
            movieDisplayTitle = titleExtra.trim();
        }

        videoLayout = findViewById(R.id.vlc_video_layout);
        controlsOverlay = findViewById(R.id.controls_overlay);
        loadingBox = findViewById(R.id.vlc_loading_box);
        tvBufferingText = findViewById(R.id.tv_buffering_text);
        tvTitle = findViewById(R.id.tv_video_title);
        tvCurrentTime = findViewById(R.id.tv_current_time);
        tvTotalTime = findViewById(R.id.tv_total_time);
        tvGestureInfo = findViewById(R.id.tv_gesture_info);
        seekBar = findViewById(R.id.vlc_seekbar);
        btnPlayPause = findViewById(R.id.btn_play_pause);
        btnBack = findViewById(R.id.btn_back);
        btnTracks = findViewById(R.id.btn_tracks);
        btnAspect = findViewById(R.id.btn_aspect);
        btnRew = findViewById(R.id.btn_rewind);
        btnFwd = findViewById(R.id.btn_forward);

        if (tvTitle != null) tvTitle.setText(movieDisplayTitle);

        setupQualityList(hdUrl, saverUrl);
        parseExternalAudioTracks(audioJson);

        if (activePlaybackUrl.isEmpty()) {
            Toast.makeText(this, "Invalid video URL", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        SharedPreferences prefs = getSharedPreferences("jj_mobile_player", MODE_PRIVATE);
        resumePrefs = getSharedPreferences("jj_mobile_resume_pos", MODE_PRIVATE);
        resumeKey = "pos_" + movieDisplayTitle.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_");
        subtitleSizeIndex = Math.max(0, Math.min(3, prefs.getInt("sub_size_idx", 1)));

        setupTouchGestures();
        setupButtons(prefs);

        long savedPos = resumePrefs.getLong(resumeKey, 0L);
        if (savedPos > 15000L) {
            new AlertDialog.Builder(this)
                .setTitle("Continue Watching?")
                .setMessage("Resume \"" + movieDisplayTitle + "\" from " + formatTime(savedPos) + "?")
                .setCancelable(false)
                .setPositiveButton("Continue", (d, w) -> {
                    ensureVlcEngine(savedPos);
                    scheduleHideControls();
                })
                .setNegativeButton("Start Over", (d, w) -> {
                    resumePrefs.edit().remove(resumeKey).apply();
                    ensureVlcEngine(0L);
                    scheduleHideControls();
                })
                .show();
        } else {
            ensureVlcEngine(0L);
            scheduleHideControls();
        }

        handler.post(progressUpdater);
    }

    private void setupButtons(SharedPreferences prefs) {
        if (btnBack != null) btnBack.setOnClickListener(v -> finish());
        if (btnPlayPause != null) btnPlayPause.setOnClickListener(v -> { togglePlayPause(); scheduleHideControls(); });
        if (btnRew != null) btnRew.setOnClickListener(v -> { seekBy(-10000L); scheduleHideControls(); });
        if (btnFwd != null) btnFwd.setOnClickListener(v -> { seekBy(10000L); scheduleHideControls(); });
        if (btnTracks != null) btnTracks.setOnClickListener(v -> showTracksDialog(prefs));
        if (btnAspect != null) {
            btnAspect.setOnClickListener(v -> {
                aspectMode = (aspectMode + 1) % scaleTypes.length;
                if (mediaPlayer != null) mediaPlayer.setVideoScale(scaleTypes[aspectMode]);
                Toast.makeText(this, scaleNames[aspectMode], Toast.LENGTH_SHORT).show();
                scheduleHideControls();
            });
        }

        if (seekBar != null) {
            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                    if (fromUser && tvCurrentTime != null) {
                        tvCurrentTime.setText(formatTime(progress));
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
                        safeSeekTo(sb.getProgress());
                    }
                    scheduleHideControls();
                }
            });
        }
    }

    private void setupTouchGestures() {
        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                toggleControls();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                int w = videoLayout.getWidth();
                if (w > 0) {
                    if (e.getX() < w / 2f) {
                        seekBy(-10000L);
                        showGestureHint("⏪ -10s");
                    } else {
                        seekBy(10000L);
                        showGestureHint("⏩ +10s");
                    }
                }
                return true;
            }
        });

        videoLayout.setOnTouchListener((v, event) -> {
            gestureDetector.onTouchEvent(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touchDownX = event.getX();
                touchDownY = event.getY();
                isSwipeSeeking = false;
                swipeSeekStartMs = mediaPlayer != null ? Math.max(0L, mediaPlayer.getTime()) : 0L;
                swipeSeekTotalMs = mediaPlayer != null ? Math.max(0L, mediaPlayer.getLength()) : 0L;
                swipeSeekTargetMs = swipeSeekStartMs;
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = event.getX() - touchDownX;
                float dy = event.getY() - touchDownY;
                if (!isSwipeSeeking && Math.abs(dx) > 45 && Math.abs(dx) > Math.abs(dy) * 1.5f && swipeSeekTotalMs > 0L) {
                    isSwipeSeeking = true;
                    handler.removeCallbacks(hideControlsRunnable);
                }
                if (isSwipeSeeking) {
                    long deltaMs = (long) ((dx / Math.max(1, videoLayout.getWidth())) * 180000L);
                    swipeSeekTargetMs = Math.max(0L, Math.min(swipeSeekTotalMs, swipeSeekStartMs + deltaMs));
                    showGestureHint(formatTime(swipeSeekTargetMs) + " / " + formatTime(swipeSeekTotalMs));
                    if (seekBar != null) seekBar.setProgress((int) swipeSeekTargetMs);
                    if (tvCurrentTime != null) tvCurrentTime.setText(formatTime(swipeSeekTargetMs));
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (isSwipeSeeking) {
                    isSwipeSeeking = false;
                    if (action == MotionEvent.ACTION_UP && swipeSeekTotalMs > 0L) {
                        safeSeekTo(swipeSeekTargetMs);
                    }
                    hideGestureHint();
                    scheduleHideControls();
                }
            }
            return true;
        });
    }

    private void showGestureHint(String msg) {
        if (tvGestureInfo == null) return;
        tvGestureInfo.setText(msg);
        tvGestureInfo.setVisibility(View.VISIBLE);
        handler.removeCallbacks(this::hideGestureHint);
        if (!isSwipeSeeking) {
            handler.postDelayed(this::hideGestureHint, 900);
        }
    }

    private void hideGestureHint() {
        if (tvGestureInfo != null) tvGestureInfo.setVisibility(View.GONE);
    }

    private void safeSeekTo(long targetMs) {
        if (mediaPlayer == null) return;
        long total = mediaPlayer.getLength();
        long clamped = Math.max(0L, targetMs);
        if (total > 0L) clamped = Math.min(total, clamped);

        if (activeExternalAudioIndex >= 0) {
            boolean wasPlaying = mediaPlayer.isPlaying();
            if (wasPlaying) {
                mediaPlayer.pause();
            }
            mediaPlayer.setTime(clamped, false);
            saveWatchPosition(clamped, total);
            if (wasPlaying) {
                handler.postDelayed(() -> {
                    if (mediaPlayer != null && !isActivityFinished) {
                        mediaPlayer.setAudioDelay(0L);
                        mediaPlayer.play();
                    }
                }, 150);
            }
        } else {
            mediaPlayer.setTime(clamped, false);
            saveWatchPosition(clamped, total);
        }
    }

    private void seekBy(long deltaMs) {
        if (mediaPlayer == null) return;
        safeSeekTo(mediaPlayer.getTime() + deltaMs);
    }

    private void ensureVlcEngine(long resumePositionMs) {
        int prevSpu = mediaPlayer != null ? mediaPlayer.getSpuTrack() : -2;
        audioTrackInitialized = false;
        resetExternalAudioAttachmentFlags();

        if (mediaPlayer != null) {
            mediaPlayer.stop();
            mediaPlayer.detachViews();
            mediaPlayer.release();
            mediaPlayer = null;
        }
        if (libVLC != null) {
            libVLC.release();
            libVLC = null;
        }

        ArrayList<String> options = new ArrayList<>();
        options.add("--aout=audiotrack");
        options.add("--avcodec-hw=any");
        options.add("--audio-time-stretch");
        options.add("--network-caching=1200");
        options.add("--clock-jitter=0");
        options.add("--file-caching=800");
        options.add("--http-reconnect");
        options.add("--freetype-rel-fontsize=" + subRelValues[subtitleSizeIndex]);

        libVLC = new LibVLC(this, options);
        mediaPlayer = new MediaPlayer(libVLC);
        mediaPlayer.attachViews(videoLayout, null, false, false);

        final long targetResume = resumePositionMs;
        final boolean[] seekApplied = { false };

        mediaPlayer.setEventListener(event -> runOnUiThread(() -> {
            if (isActivityFinished || mediaPlayer == null) return;
            if (event.type == MediaPlayer.Event.Playing) {
                if (loadingBox != null) loadingBox.setVisibility(View.GONE);
                if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_pause);
                mediaPlayer.setVolume(100);
                if (!userDisabledAudio) ensureActiveAudioTrack();
                if (targetResume > 2000L && !seekApplied[0]) {
                    seekApplied[0] = true;
                    handler.postDelayed(() -> {
                        if (mediaPlayer != null && !isActivityFinished) {
                            long syncPos = Math.abs(mediaPlayer.getTime() - targetResume) > 3000L
                                ? targetResume
                                : mediaPlayer.getTime();
                            mediaPlayer.setTime(syncPos, false);
                            mediaPlayer.setAudioDelay(0L);
                            if (!userDisabledAudio) ensureActiveAudioTrack();
                            if (prevSpu != -2) mediaPlayer.setSpuTrack(prevSpu);
                        }
                    }, 350);
                }
                scheduleHideControls();
            } else if (event.type == MediaPlayer.Event.ESAdded) {
                bindNewlyAttachedExternalTrackId();
                if (!userDisabledAudio) ensureActiveAudioTrack();
            } else if (event.type == MediaPlayer.Event.Paused) {
                if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_play);
                showControls();
            } else if (event.type == MediaPlayer.Event.EndReached) {
                if (resumePrefs != null && !resumeKey.isEmpty()) resumePrefs.edit().remove(resumeKey).apply();
                finish();
            } else if (event.type == MediaPlayer.Event.Buffering) {
                float buf = event.getBuffering();
                if (loadingBox != null) {
                    if (buf >= 100f) {
                        loadingBox.setVisibility(View.GONE);
                    } else {
                        loadingBox.setVisibility(View.VISIBLE);
                        if (tvBufferingText != null) tvBufferingText.setText("Buffering " + Math.max(0, (int) buf) + "%");
                    }
                }
            } else if (event.type == MediaPlayer.Event.EncounteredError) {
                if (loadingBox != null) loadingBox.setVisibility(View.GONE);
                Toast.makeText(this, "Playback error. Try switching quality.", Toast.LENGTH_LONG).show();
            }
        }));

        try {
            Media media = new Media(libVLC, Uri.parse(activePlaybackUrl));
            media.setHWDecoderEnabled(true, true);
            media.addOption(":network-caching=1200");
            media.addOption(":file-caching=800");
            media.addOption(":http-reconnect");
            media.addOption(":http-user-agent=" + MOBILE_UA);
            media.addOption(":http-referrer=" + SITE_REFERRER);
            media.addOption(":freetype-rel-fontsize=" + subRelValues[subtitleSizeIndex]);
            if (resumePositionMs > 2000L) {
                media.addOption(String.format(Locale.US, ":start-time=%.2f", resumePositionMs / 1000.0f));
            }
            mediaPlayer.setMedia(media);
            media.release();
            mediaPlayer.play();
        } catch (Exception ex) {
            Toast.makeText(this, "Media Init Error: " + ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showTracksDialog(SharedPreferences prefs) {
        if (mediaPlayer == null) return;
        handler.removeCallbacks(hideControlsRunnable);

        String[] menu = { "🎬 Quality", "🔊 Audio Track", "💬 Subtitles", "🔠 Subtitle Size (" + subSizeLabels[subtitleSizeIndex] + ")" };
        new AlertDialog.Builder(this)
            .setTitle("Player Settings")
            .setItems(menu, (d, which) -> {
                if (which == 0) showQualityPicker();
                else if (which == 1) showAudioPicker();
                else if (which == 2) showSubtitlePicker();
                else showSubtitleSizePicker(prefs);
            })
            .setOnDismissListener(d -> scheduleHideControls())
            .show();
    }

    private void showQualityPicker() {
        String[] labels = new String[qualityOptions.size()];
        for (int i = 0; i < qualityOptions.size(); i++) labels[i] = qualityOptions.get(i).label;
        new AlertDialog.Builder(this)
            .setTitle("Select Quality")
            .setSingleChoiceItems(labels, selectedQualityIndex, (d, which) -> {
                d.dismiss();
                if (which == selectedQualityIndex) return;
                selectedQualityIndex = which;
                activePlaybackUrl = qualityOptions.get(which).url;
                long pos = mediaPlayer != null ? Math.max(0L, mediaPlayer.getTime()) : 0L;
                Toast.makeText(this, "🎬 " + qualityOptions.get(which).label, Toast.LENGTH_SHORT).show();
                ensureVlcEngine(pos);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showAudioPicker() {
        if (mediaPlayer == null) return;
        List<String> labels = new ArrayList<>();
        List<Integer> internalIds = new ArrayList<>();
        List<Integer> externalIndices = new ArrayList<>();

        int currentAudioId = mediaPlayer.getAudioTrack();
        int checked = 0;

        labels.add("Disable");
        internalIds.add(-1);
        externalIndices.add(-1);
        if (currentAudioId == -1 && activeExternalAudioIndex < 0) checked = 0;

        MediaPlayer.TrackDescription[] audioTracks = mediaPlayer.getAudioTracks();
        int aIdx = 1;
        if (audioTracks != null) {
            for (MediaPlayer.TrackDescription td : audioTracks) {
                if (td.id == -1 || findExternalByAssignedId(td.id) != null) continue;
                String clean = formatTrackLabel(td, true, aIdx++);
                if (activeExternalAudioIndex < 0 && td.id == currentAudioId) checked = labels.size();
                labels.add(clean);
                internalIds.add(td.id);
                externalIndices.add(-1);
            }
        }

        for (int i = 0; i < externalAudioTracks.size(); i++) {
            ExternalAudioTrack ext = externalAudioTracks.get(i);
            if (activeExternalAudioIndex == i || (ext.attached && ext.assignedTrackId == currentAudioId)) {
                checked = labels.size();
            }
            labels.add("🔊 " + ext.label);
            internalIds.add(Integer.MIN_VALUE);
            externalIndices.add(i);
        }

        new AlertDialog.Builder(this)
            .setTitle("Audio Track")
            .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                d.dismiss();
                int extIdx = externalIndices.get(which);
                if (extIdx >= 0) {
                    activateExternalAudioTrack(extIdx, true);
                } else {
                    int id = internalIds.get(which);
                    activeExternalAudioIndex = -1;
                    pendingSlaveTrackIndex = -1;
                    userDisabledAudio = (id == -1);
                    userSelectedAudioName = id == -1 ? "" : labels.get(which);
                    userSelectedAudioIndex = id == -1 ? -1 : (which - 1);
                    mediaPlayer.setAudioTrack(id);
                    mediaPlayer.setAudioDelay(0L);
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showSubtitlePicker() {
        if (mediaPlayer == null) return;
        List<String> labels = new ArrayList<>();
        List<Integer> ids = new ArrayList<>();
        int curSpu = mediaPlayer.getSpuTrack();
        int checked = 0;

        labels.add("Disable");
        ids.add(-1);

        MediaPlayer.TrackDescription[] spuTracks = mediaPlayer.getSpuTracks();
        int sIdx = 1;
        if (spuTracks != null) {
            for (MediaPlayer.TrackDescription td : spuTracks) {
                if (td.id == -1) continue;
                if (td.id == curSpu) checked = labels.size();
                labels.add(formatTrackLabel(td, false, sIdx++));
                ids.add(td.id);
            }
        }

        new AlertDialog.Builder(this)
            .setTitle("Subtitles")
            .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                d.dismiss();
                mediaPlayer.setSpuTrack(ids.get(which));
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showSubtitleSizePicker(SharedPreferences prefs) {
        new AlertDialog.Builder(this)
            .setTitle("Subtitle Size")
            .setSingleChoiceItems(subSizeLabels, subtitleSizeIndex, (d, which) -> {
                d.dismiss();
                if (which != subtitleSizeIndex) {
                    subtitleSizeIndex = which;
                    prefs.edit().putInt("sub_size_idx", which).apply();
                    long pos = mediaPlayer != null ? Math.max(0L, mediaPlayer.getTime()) : 0L;
                    ensureVlcEngine(pos);
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void setupQualityList(String hdUrl, String saverUrl) {
        qualityOptions.clear();
        if (!hdUrl.isEmpty()) qualityOptions.add(new QualityOption("Auto (HD • Dolby)", hdUrl));
        if (!saverUrl.isEmpty() && !saverUrl.equals(hdUrl)) qualityOptions.add(new QualityOption("Data Saver (480p)", saverUrl));
        selectedQualityIndex = 0;
        activePlaybackUrl = qualityOptions.isEmpty() ? "" : qualityOptions.get(0).url;
    }

    private void parseExternalAudioTracks(String jsonStr) {
        externalAudioTracks.clear();
        activeExternalAudioIndex = -1;
        pendingSlaveTrackIndex = -1;
        if (jsonStr == null || jsonStr.trim().isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(jsonStr);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String url = normalizeStreamTarget(obj.optString("url", ""));
                if (url.isEmpty()) continue;
                String label = obj.optString("label", "").trim();
                if (label.isEmpty()) label = "Audio " + (i + 1);
                externalAudioTracks.add(new ExternalAudioTrack(label, url));
            }
        } catch (Exception ignored) {}
    }

    private void resetExternalAudioAttachmentFlags() {
        for (ExternalAudioTrack ext : externalAudioTracks) {
            ext.attached = false;
            ext.assignedTrackId = Integer.MIN_VALUE;
        }
        pendingSlaveTrackIndex = -1;
        trackIdsBeforeSlave.clear();
    }

    private ExternalAudioTrack findExternalByAssignedId(int trackId) {
        if (trackId == Integer.MIN_VALUE || trackId == -1) return null;
        for (ExternalAudioTrack ext : externalAudioTracks) {
            if (ext.attached && ext.assignedTrackId == trackId) return ext;
        }
        return null;
    }

    private boolean hasTrackId(MediaPlayer.TrackDescription[] tracks, int id) {
        if (tracks == null || id == Integer.MIN_VALUE) return false;
        for (MediaPlayer.TrackDescription tr : tracks) {
            if (tr != null && tr.id == id) return true;
        }
        return false;
    }

    private void bindNewlyAttachedExternalTrackId() {
        if (mediaPlayer == null || pendingSlaveTrackIndex < 0 || pendingSlaveTrackIndex >= externalAudioTracks.size()) return;
        MediaPlayer.TrackDescription[] tracks = mediaPlayer.getAudioTracks();
        if (tracks == null) return;
        ExternalAudioTrack ext = externalAudioTracks.get(pendingSlaveTrackIndex);
        for (MediaPlayer.TrackDescription tr : tracks) {
            if (tr == null || tr.id == -1) continue;
            if (!trackIdsBeforeSlave.contains(tr.id)) {
                ext.assignedTrackId = tr.id;
                ext.attached = true;
                if (activeExternalAudioIndex == pendingSlaveTrackIndex) {
                    try {
                        mediaPlayer.setAudioTrack(tr.id);
                        mediaPlayer.setAudioDelay(0L);
                    } catch (Exception ignored) {}
                }
                pendingSlaveTrackIndex = -1;
                return;
            }
        }
    }

    private void activateExternalAudioTrack(int extIdx, boolean showFeedback) {
        if (mediaPlayer == null || extIdx < 0 || extIdx >= externalAudioTracks.size()) return;
        ExternalAudioTrack ext = externalAudioTracks.get(extIdx);

        activeExternalAudioIndex = extIdx;
        userDisabledAudio = false;
        userSelectedAudioName = ext.label;

        MediaPlayer.TrackDescription[] currentTracks = mediaPlayer.getAudioTracks();
        if (ext.attached && hasTrackId(currentTracks, ext.assignedTrackId)) {
            mediaPlayer.setAudioTrack(ext.assignedTrackId);
            mediaPlayer.setAudioDelay(0L);
            if (showFeedback) Toast.makeText(this, "🔊 Audio: " + ext.label, Toast.LENGTH_SHORT).show();
            return;
        }

        trackIdsBeforeSlave.clear();
        if (currentTracks != null) {
            for (MediaPlayer.TrackDescription tr : currentTracks) {
                if (tr != null && tr.id != -1) trackIdsBeforeSlave.add(tr.id);
            }
        }

        pendingSlaveTrackIndex = extIdx;
        try {
            boolean ok = mediaPlayer.addSlave(Media.Slave.Type.Audio, Uri.parse(ext.url), true);
            ext.attached = ok;
            if (showFeedback) Toast.makeText(this, "🔊 Loading " + ext.label + "...", Toast.LENGTH_SHORT).show();
            handler.postDelayed(this::bindNewlyAttachedExternalTrackId, 450);
            handler.postDelayed(this::bindNewlyAttachedExternalTrackId, 1200);
            handler.postDelayed(this::bindNewlyAttachedExternalTrackId, 2400);
        } catch (Exception e) {
            pendingSlaveTrackIndex = -1;
            if (showFeedback) Toast.makeText(this, "Audio load failed: " + ext.label, Toast.LENGTH_SHORT).show();
        }
    }

    private void ensureActiveAudioTrack() {
        if (mediaPlayer == null || userDisabledAudio) return;

        if (activeExternalAudioIndex >= 0 && activeExternalAudioIndex < externalAudioTracks.size()) {
            ExternalAudioTrack ext = externalAudioTracks.get(activeExternalAudioIndex);
            if (!ext.attached) {
                activateExternalAudioTrack(activeExternalAudioIndex, false);
            } else if (hasTrackId(mediaPlayer.getAudioTracks(), ext.assignedTrackId)
                    && mediaPlayer.getAudioTrack() != ext.assignedTrackId) {
                mediaPlayer.setAudioTrack(ext.assignedTrackId);
                mediaPlayer.setAudioDelay(0L);
            }
            audioTrackInitialized = true;
            return;
        }

        MediaPlayer.TrackDescription[] tracks = mediaPlayer.getAudioTracks();
        if (tracks == null || tracks.length == 0) return;

        int cur = mediaPlayer.getAudioTrack();
        int validIdx = 0, matchedByName = -1, matchedByIndex = -1, bestDolbyId = -1, firstValidId = -1;

        for (MediaPlayer.TrackDescription td : tracks) {
            if (td == null || td.id == -1) continue;
            if (firstValidId == -1) firstValidId = td.id;
            String cleanLabel = formatTrackLabel(td, true, validIdx + 1);
            if (!userSelectedAudioName.isEmpty() && cleanLabel.equalsIgnoreCase(userSelectedAudioName)) matchedByName = td.id;
            if (userSelectedAudioIndex >= 0 && validIdx == userSelectedAudioIndex) matchedByIndex = td.id;

            String n = td.name != null ? td.name.toLowerCase(Locale.US) : "";
            if (bestDolbyId == -1 && (n.contains("atmos") || n.contains("truehd") || n.contains("dts")
                    || n.contains("eac3") || n.contains("ddp") || n.contains("ac3")
                    || n.contains("dolby") || n.contains("7.1") || n.contains("5.1"))) {
                bestDolbyId = td.id;
            }
            validIdx++;
        }

        int targetId = matchedByName != -1 ? matchedByName
            : (matchedByIndex != -1 ? matchedByIndex
            : (bestDolbyId != -1 ? bestDolbyId : firstValidId));

        if (targetId != -1 && cur != targetId) {
            mediaPlayer.setAudioTrack(targetId);
            mediaPlayer.setAudioDelay(0L);
        }
        audioTrackInitialized = true;
    }

    private String normalizeStreamTarget(String input) {
        String s = input == null ? "" : input.trim();
        if (s.isEmpty()) return "";
        int qIdx = s.indexOf('?');
        String pathPart = qIdx >= 0 ? s.substring(0, qIdx) : s;
        String queryPart = qIdx >= 0 ? s.substring(qIdx) : "";
        pathPart = pathPart.replace(" ", "%20").replace("(", "%28").replace(")", "%29");
        return pathPart + queryPart;
    }

    private void saveWatchPosition(long currentMs, long totalMs) {
        if (resumePrefs == null || resumeKey.isEmpty() || totalMs <= 0) return;
        if (currentMs > 15000L && currentMs < (totalMs - 30000L)) {
            resumePrefs.edit().putLong(resumeKey, currentMs).apply();
        } else if (currentMs >= (totalMs - 30000L)) {
            resumePrefs.edit().remove(resumeKey).apply();
        }
    }

    private String matchSingleLangKeyword(String segment) {
        if (segment == null || segment.isEmpty()) return "";
        String low = segment.toLowerCase(Locale.US).trim();
        if (low.contains("telugu") || Pattern.compile("\\b(tel)\\b").matcher(low).find()) return "Telugu";
        if (low.contains("tamil") || Pattern.compile("\\b(tam)\\b").matcher(low).find()) return "Tamil";
        if (low.contains("hindi") || Pattern.compile("\\b(hin)\\b").matcher(low).find()) return "Hindi";
        if (low.contains("malayalam") || Pattern.compile("\\b(mal)\\b").matcher(low).find()) return "Malayalam";
        if (low.contains("kannada") || Pattern.compile("\\b(kan)\\b").matcher(low).find()) return "Kannada";
        if (low.contains("english") || Pattern.compile("\\b(eng)\\b").matcher(low).find()) return "English";
        if (low.contains("japanese") || Pattern.compile("\\b(jpn|jap)\\b").matcher(low).find()) return "Japanese";
        if (low.contains("korean") || Pattern.compile("\\b(kor)\\b").matcher(low).find()) return "Korean";
        return "";
    }

    private String detectTrackLanguage(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        Matcher endBracket = Pattern.compile("\\[([^\\[\\]]+)\\]\\s*$").matcher(raw);
        if (endBracket.find()) {
            String lang = matchSingleLangKeyword(endBracket.group(1));
            if (!lang.isEmpty()) return lang;
        }
        String low = raw.toLowerCase(Locale.US);
        String[][] langs = {
            {"telugu", "Telugu"}, {"tamil", "Tamil"}, {"hindi", "Hindi"},
            {"malayalam", "Malayalam"}, {"kannada", "Kannada"}, {"english", "English"},
            {"japanese", "Japanese"}, {"korean", "Korean"}
        };
        int bestPos = -1;
        String bestLang = "";
        for (String[] pair : langs) {
            int pos = low.lastIndexOf(pair[0]);
            if (pos > bestPos) {
                bestPos = pos;
                bestLang = pair[1];
            }
        }
        return bestLang;
    }

    private String detectChannelBadge(String text) {
        if (text == null || text.isEmpty()) return "";
        String low = text.toLowerCase(Locale.US);
        if (low.contains("atmos")) return "Atmos";
        if (low.contains("7.1") || low.contains("truehd") || low.contains("dts-hd")) return "7.1";
        if (low.contains("5.1") || low.contains("dd5") || low.contains("dd+5") || low.contains("eac3") || low.contains("ac3")) return "5.1";
        if (low.contains("2.0") || low.contains("stereo")) return "2.0";
        return "";
    }

    private String formatTrackLabel(MediaPlayer.TrackDescription tr, boolean isAudio, int trackNum) {
        if (tr == null || tr.id == -1) return "Disable";
        if (isAudio) {
            ExternalAudioTrack matchedExt = findExternalByAssignedId(tr.id);
            if (matchedExt != null) {
                String ch = detectChannelBadge(tr.name + " " + matchedExt.label);
                return ch.isEmpty() ? matchedExt.label : (matchedExt.label + " (" + ch + ")");
            }
        }
        String raw = tr.name != null ? tr.name.trim() : "";
        String lang = detectTrackLanguage(raw);
        if (!isAudio) return !lang.isEmpty() ? lang : (trackNum == 1 ? "English" : ("Subtitle " + trackNum));
        String ch = detectChannelBadge(raw);
        String base = lang.isEmpty() ? ("Audio " + trackNum) : lang;
        return ch.isEmpty() ? base : (base + " (" + ch + ")");
    }

    private void togglePlayPause() {
        if (mediaPlayer == null) return;
        if (mediaPlayer.isPlaying()) {
            mediaPlayer.pause();
            if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_play);
        } else {
            mediaPlayer.play();
            if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_pause);
        }
    }

    private void toggleControls() {
        if (controlsVisible) {
            if (controlsOverlay != null) controlsOverlay.setVisibility(View.GONE);
            controlsVisible = false;
            hideSystemUi();
        } else {
            showControls();
        }
    }

    private void showControls() {
        if (controlsOverlay != null) {
            controlsOverlay.setVisibility(View.VISIBLE);
            controlsVisible = true;
        }
        scheduleHideControls();
    }

    private void scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable);
        handler.postDelayed(hideControlsRunnable, 4000);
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

    private String formatTime(long ms) {
        if (ms <= 0) return "0:00";
        long totalSec = ms / 1000;
        long hours = totalSec / 3600;
        long mins = (totalSec % 3600) / 60;
        long secs = totalSec % 60;
        if (hours > 0) return String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs);
        return String.format(Locale.US, "%d:%02d", mins, secs);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (mediaPlayer != null) {
            saveWatchPosition(mediaPlayer.getTime(), mediaPlayer.getLength());
            try { mediaPlayer.pause(); } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onDestroy() {
        isActivityFinished = true;
        handler.removeCallbacksAndMessages(null);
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
        super.onDestroy();
    }
}
