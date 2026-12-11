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
import android.view.Window;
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

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private static class QualityOption {
        final String shortLabel;
        final String subLabel;
        final String url;
        final String streamInfLine;
        final int height;
        final boolean isAuto;

        QualityOption(String shortLabel, String subLabel, String url, String streamInfLine, int height, boolean isAuto) {
            this.shortLabel = shortLabel;
            this.subLabel = subLabel;
            this.url = url;
            this.streamInfLine = streamInfLine;
            this.height = height;
            this.isAuto = isAuto;
        }
    }

    private static class HlsAudioTrack {
        final String mediaLine;
        final String rawName;
        final String langAttr;
        final String groupId;
        final boolean isDefault;

        HlsAudioTrack(String mediaLine, String rawName, String langAttr, String groupId, boolean isDefault) {
            this.mediaLine = mediaLine;
            this.rawName = rawName;
            this.langAttr = langAttr;
            this.groupId = groupId;
            this.isDefault = isDefault;
        }
    }

    private LibVLC libVLC;
    private MediaPlayer mediaPlayer;
    private VLCVideoLayout videoLayout;
    private RelativeLayout controlsOverlay;
    private LinearLayout loadingBrandContainer;
    private TextView tvLoadingSub, tvGestureHud;
    private SeekBar seekBar;
    private TextView tvCurrentTime, tvTotalTime, tvTitle, btnQuality;
    private ImageButton btnPlayPause, btnUnlock, btnRotate;
    private AudioManager audioManager;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String masterVideoUrl = "";
    private String activePlayUrl = "";
    private boolean playingLocalSingleAudioM3u8 = false;
    private String movieDisplayTitle = "JJ Movies";
    private String resumePrefsKey = "";
    private final List<QualityOption> qualityOptions = new ArrayList<>();
    private final List<HlsAudioTrack> hlsAudioTracks = new ArrayList<>();
    private final List<String> resolvedSubtitleMediaLines = new ArrayList<>();
    private int selectedQualityIndex = 0;
    private int selectedHlsAudioIndex = -1;
    private int playlistToggle = 0;

    private int currentSubFontSize = 16;
    private int speedIndex = 1;
    private boolean isUserSeeking = false;
    private boolean controlsVisible = true;
    private boolean isLocked = false;
    private boolean isOrientationLocked = false;
    private boolean pausedByLifecycle = false;
    private boolean isActivityFinished = false;
    private long lastSavedPositionMs = 0L;
    private String pendingBufferText = "Buffering...";

    // User-locked audio track state
    private boolean userLockedAudio = false;
    private int lastAudioTrackId = Integer.MIN_VALUE;
    private int lastAudioTrackIndex = -1;
    private String lastAudioTrackName = "";
    private boolean lastAudioDisabled = false;

    private int lastSpuTrackId = Integer.MIN_VALUE;
    private int lastSpuTrackIndex = -1;
    private String lastSpuTrackName = "";
    private boolean lastSpuDisabled = false;

    private int aspectMode = 0;

    private long pendingResumeMs = 0L;
    private int pendingAudioId = Integer.MIN_VALUE;
    private int pendingSpuId = Integer.MIN_VALUE;
    private boolean pendingResumeCheck = false;
    private boolean pendingAudioRestore = false;
    private boolean pendingSpuRestore = false;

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

    private final Runnable hideBrandAfterSeekRunnable = () -> {
        if (loadingBrandContainer != null && mediaPlayer != null && mediaPlayer.isPlaying()) {
            loadingBrandContainer.setVisibility(View.GONE);
        }
    };

    private final Runnable showBufferingDelayedRunnable = () -> {
        if (!isActivityFinished && loadingBrandContainer != null) {
            if (tvLoadingSub != null) tvLoadingSub.setText(pendingBufferText);
            loadingBrandContainer.setVisibility(View.VISIBLE);
        }
    };

    private final Runnable clearPendingTrackRestoreRunnable = () -> {
        pendingAudioRestore = false;
        pendingSpuRestore = false;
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
                if (!lastAudioDisabled && mediaPlayer.isPlaying() && mediaPlayer.getAudioTrack() <= 0) {
                    tryRestoreAudioAndSubTracks();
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

    private String extractLangKeyword(String text) {
        if (text == null) return "";
        String t = text.toLowerCase(Locale.US);
        if (t.contains("telugu") || t.matches(".*\\btel\\b.*")) return "telugu";
        if (t.contains("hindi") || t.matches(".*\\bhin\\b.*")) return "hindi";
        if (t.contains("tamil") || t.matches(".*\\btam\\b.*")) return "tamil";
        if (t.contains("english") || t.matches(".*\\beng\\b.*")) return "english";
        if (t.contains("malayalam") || t.matches(".*\\bmal\\b.*")) return "malayalam";
        if (t.contains("kannada") || t.matches(".*\\bkan\\b.*")) return "kannada";
        if (t.contains("bengali") || t.matches(".*\\bben\\b.*")) return "bengali";
        if (t.contains("marathi") || t.matches(".*\\bmar\\b.*")) return "marathi";
        if (t.contains("japanese") || t.matches(".*\\bjpn\\b.*")) return "japanese";
        if (t.contains("korean") || t.matches(".*\\bkor\\b.*")) return "korean";
        return "";
    }

    private int matchHlsAudioIndex(String trackName, int fallbackIdx) {
        if (hlsAudioTracks.isEmpty()) return -1;
        String targetRaw = trackName != null ? trackName.trim().toLowerCase(Locale.US) : "";
        String targetClean = cleanRipperTags(targetRaw).toLowerCase(Locale.US);
        String targetLang = extractLangKeyword(targetRaw);

        if (!targetRaw.isEmpty()) {
            for (int i = 0; i < hlsAudioTracks.size(); i++) {
                HlsAudioTrack tr = hlsAudioTracks.get(i);
                String nRaw = tr.rawName.toLowerCase(Locale.US);
                String nClean = cleanRipperTags(nRaw).toLowerCase(Locale.US);
                if (!nRaw.isEmpty() && (nRaw.equals(targetRaw) || targetRaw.contains(nRaw) || nRaw.contains(targetRaw))) {
                    return i;
                }
                if (!targetClean.isEmpty() && !nClean.isEmpty()
                        && (nClean.equals(targetClean) || targetClean.contains(nClean) || nClean.contains(targetClean))) {
                    return i;
                }
            }
        }

        if (!targetLang.isEmpty()) {
            for (int i = 0; i < hlsAudioTracks.size(); i++) {
                HlsAudioTrack tr = hlsAudioTracks.get(i);
                String trLang = extractLangKeyword(tr.rawName + " " + tr.langAttr);
                if (targetLang.equals(trLang)) {
                    return i;
                }
            }
        }

        if (fallbackIdx >= 0 && fallbackIdx < hlsAudioTracks.size()) {
            return fallbackIdx;
        }
        return -1;
    }

    private void syncActiveHlsAudioFromPlayer() {
        if (mediaPlayer == null || hlsAudioTracks.isEmpty() || lastAudioDisabled) return;
        if (playingLocalSingleAudioM3u8 && selectedHlsAudioIndex >= 0 && selectedHlsAudioIndex < hlsAudioTracks.size()) {
            return;
        }
        int activeId = mediaPlayer.getAudioTrack();
        if (activeId <= 0) return;
        MediaPlayer.TrackDescription[] tracks = mediaPlayer.getAudioTracks();
        if (tracks == null) return;
        int validIdx = 0;
        for (MediaPlayer.TrackDescription tr : tracks) {
            if (tr.id == -1) continue;
            if (tr.id == activeId) {
                String raw = tr.name != null ? tr.name.trim() : "";
                int matched = matchHlsAudioIndex(raw, validIdx);
                if (matched >= 0) {
                    selectedHlsAudioIndex = matched;
                    lastAudioTrackName = hlsAudioTracks.get(matched).rawName;
                    lastAudioTrackIndex = matched;
                } else {
                    lastAudioTrackName = raw;
                    lastAudioTrackIndex = validIdx;
                }
                lastAudioTrackId = tr.id;
                return;
            }
            validIdx++;
        }
    }

    private void captureTrackSelection(MediaPlayer.TrackDescription[] tracks, int activeId, boolean isAudio) {
        if (activeId == Integer.MIN_VALUE) return;
        if (activeId == -1) {
            if (isAudio) {
                lastAudioDisabled = true;
                lastAudioTrackId = -1;
            } else {
                lastSpuDisabled = true;
                lastSpuTrackId = -1;
            }
            return;
        }
        if (tracks == null) return;
        int validIdx = 0;
        for (MediaPlayer.TrackDescription tr : tracks) {
            if (tr.id == -1) continue;
            if (tr.id == activeId) {
                String rawName = tr.name != null ? tr.name.trim() : "";
                if (isAudio) {
                    lastAudioDisabled = false;
                    lastAudioTrackId = tr.id;
                    lastAudioTrackIndex = validIdx;
                    lastAudioTrackName = rawName;
                    if (!hlsAudioTracks.isEmpty() && !playingLocalSingleAudioM3u8) {
                        int matched = matchHlsAudioIndex(rawName, validIdx);
                        if (matched >= 0) selectedHlsAudioIndex = matched;
                    }
                } else {
                    lastSpuDisabled = false;
                    lastSpuTrackId = tr.id;
                    lastSpuTrackIndex = validIdx;
                    lastSpuTrackName = rawName;
                }
                return;
            }
            validIdx++;
        }
    }

    private void snapshotCurrentPlaybackState() {
        if (mediaPlayer != null) {
            long cur = mediaPlayer.getTime();
            long len = mediaPlayer.getLength();
            if (cur > 3000L) {
                saveWatchPosition(cur, len);
            }
            if (!pendingAudioRestore && !userLockedAudio) {
                int aTrack = mediaPlayer.getAudioTrack();
                if (aTrack != Integer.MIN_VALUE) {
                    captureTrackSelection(mediaPlayer.getAudioTracks(), aTrack, true);
                }
            }
            if (!pendingSpuRestore) {
                int sTrack = mediaPlayer.getSpuTrack();
                if (sTrack != Integer.MIN_VALUE) {
                    captureTrackSelection(mediaPlayer.getSpuTracks(), sTrack, false);
                }
            }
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

    private void cyclePlaybackSpeed() {
        if (mediaPlayer == null) return;
        speedIndex = (speedIndex + 1) % SPEED_VALUES.length;
        try {
            mediaPlayer.setRate(SPEED_VALUES[speedIndex]);
        } catch (Exception ignored) {}
        showGestureHud("⚡ Speed: " + SPEED_LABELS[speedIndex]);
        scheduleHideControls();
    }

    private String forceAudioLineAsDefault(String line, String targetGroupId) {
        String out = line;
        if (out.toUpperCase(Locale.US).contains("DEFAULT=")) {
            out = out.replaceAll("(?i)DEFAULT=(YES|NO)", "DEFAULT=YES");
        } else {
            out = out + ",DEFAULT=YES";
        }
        if (out.toUpperCase(Locale.US).contains("AUTOSELECT=")) {
            out = out.replaceAll("(?i)AUTOSELECT=(YES|NO)", "AUTOSELECT=YES");
        } else {
            out = out + ",AUTOSELECT=YES";
        }
        if (targetGroupId != null && !targetGroupId.isEmpty()) {
            if (out.toUpperCase(Locale.US).contains("GROUP-ID=\"")) {
                out = out.replaceAll("(?i)GROUP-ID=\"[^\"]+\"", "GROUP-ID=\"" + targetGroupId + "\"");
            }
        }
        return out;
    }

    private String extractAudioGroupFromStreamInf(String streamInfLine) {
        if (streamInfLine == null || streamInfLine.isEmpty()) return "";
        Matcher m = Pattern.compile("AUDIO=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE).matcher(streamInfLine);
        return m.find() ? m.group(1) : "";
    }

    private String buildLocalQualityPlaylist(QualityOption opt) {
        playingLocalSingleAudioM3u8 = false;
        if (opt == null) return masterVideoUrl;
        if (hlsAudioTracks.isEmpty()) return opt.url;

        if (opt.isAuto && !userLockedAudio && selectedHlsAudioIndex < 0) {
            return opt.url;
        }
        if (!opt.isAuto && (opt.streamInfLine == null || opt.streamInfLine.isEmpty())) {
            return opt.url;
        }

        try {
            int chosenIdx = selectedHlsAudioIndex;
            if (chosenIdx < 0 || chosenIdx >= hlsAudioTracks.size()) {
                chosenIdx = matchHlsAudioIndex(lastAudioTrackName, lastAudioTrackIndex);
            }
            if (chosenIdx < 0) {
                for (int i = 0; i < hlsAudioTracks.size(); i++) {
                    if (hlsAudioTracks.get(i).isDefault) {
                        chosenIdx = i;
                        break;
                    }
                }
            }
            if (chosenIdx < 0) chosenIdx = 0;

            String neededGroup = extractAudioGroupFromStreamInf(opt.streamInfLine);
            if (neededGroup.isEmpty() && opt.isAuto) {
                for (QualityOption q : qualityOptions) {
                    if (!q.isAuto) {
                        neededGroup = extractAudioGroupFromStreamInf(q.streamInfLine);
                        if (!neededGroup.isEmpty()) break;
                    }
                }
            }

            // Write ONLY the 1 active audio track so LibVLC loads much faster and CANNOT flip language
            HlsAudioTrack chosenAudio = hlsAudioTracks.get(chosenIdx);
            String singleAudioLine = forceAudioLineAsDefault(chosenAudio.mediaLine, neededGroup);

            StringBuilder sb = new StringBuilder();
            sb.append("#EXTM3U\n");
            sb.append("#EXT-X-VERSION:4\n");
            sb.append("#EXT-X-INDEPENDENT-SEGMENTS\n");
            sb.append(singleAudioLine).append("\n");
            for (String subLine : resolvedSubtitleMediaLines) {
                sb.append(subLine).append("\n");
            }
            if (opt.isAuto) {
                for (QualityOption q : qualityOptions) {
                    if (!q.isAuto && q.streamInfLine != null && !q.streamInfLine.isEmpty()) {
                        sb.append(q.streamInfLine).append("\n");
                        sb.append(q.url).append("\n");
                    }
                }
            } else {
                sb.append(opt.streamInfLine).append("\n");
                sb.append(opt.url).append("\n");
            }

            playlistToggle = (playlistToggle + 1) % 2;
            File outFile = new File(getCacheDir(), "jj_selected_q_" + playlistToggle + ".m3u8");
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            playingLocalSingleAudioM3u8 = true;
            selectedHlsAudioIndex = chosenIdx;
            return outFile.getAbsolutePath();
        } catch (Exception e) {
            playingLocalSingleAudioM3u8 = false;
            return opt.url;
        }
    }

    private void loadHlsQualitiesAsync(final String m3u8Url) {
        if (m3u8Url == null || !m3u8Url.toLowerCase(Locale.US).contains(".m3u8")) return;

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(m3u8Url);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Referer", SITE_REFERRER);
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("User-Agent", MOBILE_UA);

                if (conn.getResponseCode() != 200) return;

                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                List<String> lines = new ArrayList<>();
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line.trim());
                }
                reader.close();

                Pattern resPattern = Pattern.compile("RESOLUTION=(\\d+)x(\\d+)", Pattern.CASE_INSENSITIVE);
                Pattern namePattern = Pattern.compile("NAME=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
                Pattern langPattern = Pattern.compile("LANGUAGE=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
                Pattern groupPattern = Pattern.compile("GROUP-ID=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
                Pattern uriPattern = Pattern.compile("URI=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
                URI baseUri = URI.create(m3u8Url);

                List<HlsAudioTrack> parsedAudios = new ArrayList<>();
                List<String> parsedSubs = new ArrayList<>();
                List<QualityOption> parsed = new ArrayList<>();
                Set<String> seenLabels = new HashSet<>();
                Set<String> seenAudioKeys = new HashSet<>();

                for (int i = 0; i < lines.size(); i++) {
                    String cur = lines.get(i);

                    if (cur.startsWith("#EXT-X-MEDIA:") && cur.toUpperCase(Locale.US).contains("TYPE=AUDIO")) {
                        String fixedLine = cur;
                        Matcher um = uriPattern.matcher(cur);
                        if (um.find()) {
                            String absAudioUri = baseUri.resolve(um.group(1)).toString();
                            fixedLine = cur.substring(0, um.start(1)) + absAudioUri + cur.substring(um.end(1));
                        }
                        Matcher nm = namePattern.matcher(fixedLine);
                        String aName = nm.find() ? nm.group(1).trim() : "";
                        Matcher lm = langPattern.matcher(fixedLine);
                        String aLang = lm.find() ? lm.group(1).trim() : "";
                        Matcher gm = groupPattern.matcher(fixedLine);
                        String aGroup = gm.find() ? gm.group(1).trim() : "";
                        boolean isDef = fixedLine.toUpperCase(Locale.US).contains("DEFAULT=YES");

                        String dedupeKey = (aName + "|" + aLang).toLowerCase(Locale.US);
                        if (!seenAudioKeys.contains(dedupeKey)) {
                            seenAudioKeys.add(dedupeKey);
                            parsedAudios.add(new HlsAudioTrack(fixedLine, aName, aLang, aGroup, isDef));
                        }
                        continue;
                    }

                    if (cur.startsWith("#EXT-X-MEDIA:") && cur.toUpperCase(Locale.US).contains("TYPE=SUBTITLES")) {
                        Matcher um = uriPattern.matcher(cur);
                        if (um.find()) {
                            String absSubUri = baseUri.resolve(um.group(1)).toString();
                            String fixedSub = cur.substring(0, um.start(1)) + absSubUri + cur.substring(um.end(1));
                            parsedSubs.add(fixedSub);
                        } else {
                            parsedSubs.add(cur);
                        }
                        continue;
                    }

                    if (cur.startsWith("#EXT-X-STREAM-INF:")) {
                        String nextUrl = "";
                        for (int j = i + 1; j < lines.size(); j++) {
                            String cand = lines.get(j);
                            if (!cand.isEmpty() && !cand.startsWith("#")) {
                                nextUrl = cand;
                                break;
                            }
                        }
                        if (nextUrl.isEmpty()) continue;

                        int width = 0;
                        int height = 0;
                        Matcher rm = resPattern.matcher(cur);
                        if (rm.find()) {
                            try {
                                width = Integer.parseInt(rm.group(1));
                                height = Integer.parseInt(rm.group(2));
                            } catch (Exception ignored) {}
                        }
                        int longSide = Math.max(width, height);
                        int shortSide = Math.min(width, height);

                        String rawName = "";
                        Matcher nm = namePattern.matcher(cur);
                        if (nm.find()) rawName = nm.group(1).trim();
                        String rawNameLow = rawName.toLowerCase(Locale.US);

                        String shortLabel;
                        String subLabel;
                        int sortRank;
                        if (longSide >= 3200 || shortSide >= 1800 || rawNameLow.contains("4k") || rawNameLow.contains("2160")) {
                            shortLabel = "4K UHD";
                            subLabel = "Up to 2160p";
                            sortRank = 2160;
                        } else if (longSide >= 1600 || shortSide >= 960 || rawNameLow.contains("1080")) {
                            shortLabel = "Full HD";
                            subLabel = "Up to 1080p";
                            sortRank = 1080;
                        } else if (longSide >= 1100 || shortSide >= 650 || rawNameLow.contains("720")) {
                            shortLabel = "HD";
                            subLabel = "Up to 720p";
                            sortRank = 720;
                        } else if (longSide >= 780 || shortSide >= 420 || rawNameLow.contains("480")) {
                            shortLabel = "SD";
                            subLabel = "Up to 480p";
                            sortRank = 480;
                        } else if (longSide >= 580 || shortSide >= 300 || rawNameLow.contains("360") || rawNameLow.contains("saver")) {
                            shortLabel = "Data Saver";
                            subLabel = "Up to 360p";
                            sortRank = 360;
                        } else if (longSide > 0) {
                            shortLabel = "Low";
                            subLabel = "Up to 240p";
                            sortRank = 240;
                        } else if (!rawName.isEmpty()) {
                            shortLabel = rawName.replace("_", " ");
                            subLabel = "Stream";
                            sortRank = 100;
                        } else {
                            shortLabel = "SD";
                            subLabel = "Stream";
                            sortRank = 100;
                        }

                        if (seenLabels.contains(shortLabel)) continue;
                        seenLabels.add(shortLabel);

                        String resolvedUrl = baseUri.resolve(nextUrl).toString();
                        parsed.add(new QualityOption(shortLabel, subLabel, resolvedUrl, cur, sortRank, false));
                    }
                }

                if (parsed.isEmpty()) return;

                Collections.sort(parsed, (a, b) -> Integer.compare(b.height, a.height));

                final List<QualityOption> finalList = new ArrayList<>();
                finalList.add(new QualityOption("Auto", "Recommended", m3u8Url, "", 99999, true));
                finalList.addAll(parsed);

                runOnUiThread(() -> {
                    if (isActivityFinished) return;
                    hlsAudioTracks.clear();
                    hlsAudioTracks.addAll(parsedAudios);
                    resolvedSubtitleMediaLines.clear();
                    resolvedSubtitleMediaLines.addAll(parsedSubs);
                    qualityOptions.clear();
                    qualityOptions.addAll(finalList);
                    selectedQualityIndex = 0;
                    syncActiveHlsAudioFromPlayer();
                    if (btnQuality != null) {
                        btnQuality.setText("⚙ Auto");
                        btnQuality.setVisibility(View.VISIBLE);
                    }
                });
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private void showQualitySelectorDialog() {
        if (qualityOptions.isEmpty()) return;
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

        for (int i = 0; i < qualityOptions.size(); i++) {
            final int idx = i;
            final QualityOption opt = qualityOptions.get(i);
            final boolean isSelected = (idx == selectedQualityIndex);
            final boolean isAutoRow = opt.isAuto;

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
            if (isAutoRow) {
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
                if (idx == selectedQualityIndex) return;
                long curPos = (mediaPlayer != null && mediaPlayer.getTime() > 0L)
                        ? mediaPlayer.getTime()
                        : getSavedWatchPosition();
                // Lock currently playing audio track so language NEVER flips on quality switch
                syncActiveHlsAudioFromPlayer();
                snapshotCurrentPlaybackState();
                if (!lastAudioDisabled && (selectedHlsAudioIndex >= 0 || !lastAudioTrackName.isEmpty())) {
                    userLockedAudio = true;
                }
                selectedQualityIndex = idx;
                activePlayUrl = buildLocalQualityPlaylist(opt);
                if (btnQuality != null) btnQuality.setText("⚙ " + opt.shortLabel);
                showGestureHud("🎬 Quality: " + opt.shortLabel);
                // Reuse existing LibVLC engine (false) to avoid stale frame flash & keep connections fast
                playMediaFast(curPos, lastAudioTrackId, lastSpuTrackId, false);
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
        // Strip full URLs & domains FIRST so "www.1tamilmv.cool" does not become "www. .cool"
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

    private String formatAudioDisplayLabel(String rawName, int fallbackNum) {
        String cleaned = cleanRipperTags(rawName);
        cleaned = cleaned.replaceAll("(?i)^jj\\s*[-:|]?\\s*", "").trim();
        if (cleaned.isEmpty()) {
            return "JJ - Dolby Audio " + fallbackNum;
        }
        String langKey = extractLangKeyword(cleaned);
        if (!langKey.isEmpty()) {
            String capLang = langKey.substring(0, 1).toUpperCase(Locale.US) + langKey.substring(1);
            String extra = cleaned
                    .replaceAll("(?i)\\[?" + langKey + "\\]?", " ")
                    .replaceAll("[\\[\\]]", " ")
                    .replaceAll("\\s*-\\s*-\\s*", " - ")
                    .replaceAll("^[\\s\\-:|•]+|[\\s\\-:|•]+$", "")
                    .replaceAll("\\s+", " ")
                    .trim();
            if (!extra.isEmpty()) {
                return "JJ - " + capLang + " • " + extra;
            }
            return "JJ - " + capLang;
        }
        cleaned = cleaned.replaceAll("[\\[\\]]", "").replaceAll("\\s+", " ").trim();
        return "JJ - " + cleaned;
    }

    private String formatTrackLabel(MediaPlayer.TrackDescription tr, boolean isAudio, int fallbackNum) {
        if (tr.id == -1) return "Disable track";
        if (isAudio) {
            return formatAudioDisplayLabel(tr.name, fallbackNum);
        }
        String cleaned = cleanRipperTags(tr.name);
        cleaned = cleaned.replaceAll("(?i)^jj\\s*[-:|]?\\s*", "").trim();
        cleaned = cleaned.replaceAll("[\\[\\]]", "").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return "JJ - Subtitle " + fallbackNum;
        }
        return "JJ - " + cleaned;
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

    private void showBrandOverlay(String subText, boolean autoHide) {
        handler.removeCallbacks(showBufferingDelayedRunnable);
        if (loadingBrandContainer == null) return;
        if (tvLoadingSub != null && subText != null) tvLoadingSub.setText(subText);
        loadingBrandContainer.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideBrandAfterSeekRunnable);
        if (autoHide) handler.postDelayed(hideBrandAfterSeekRunnable, 1000);
    }

    private void hideBrandOverlay() {
        handler.removeCallbacks(showBufferingDelayedRunnable);
        handler.removeCallbacks(hideBrandAfterSeekRunnable);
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

    private void cycleAspectRatio() {
        if (mediaPlayer == null) return;
        aspectMode = (aspectMode + 1) % scaleTypes.length;
        mediaPlayer.setVideoScale(scaleTypes[aspectMode]);
        showGestureHud(scaleNames[aspectMode]);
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

    private int getCurrentSubSizeIndex() {
        for (int i = 0; i < SUB_SIZE_VALUES.length; i++) {
            if (SUB_SIZE_VALUES[i] == currentSubFontSize) return i;
        }
        return 1;
    }

    private MediaPlayer.TrackDescription findBestDolbyAudioTrack(MediaPlayer.TrackDescription[] tracks) {
        if (tracks == null) return null;
        MediaPlayer.TrackDescription firstValid = null;
        for (MediaPlayer.TrackDescription tr : tracks) {
            if (tr == null || tr.id == -1) continue;
            if (firstValid == null) firstValid = tr;
            String n = tr.name != null ? tr.name.toLowerCase(Locale.US) : "";
            if (n.contains("atmos") || n.contains("truehd") || n.contains("dts-hd") || n.contains("dts")
                    || n.contains("eac3") || n.contains("ddp") || n.contains("ac3")
                    || n.contains("dolby") || n.contains("7.1") || n.contains("5.1")) {
                return tr;
            }
        }
        return firstValid;
    }

    private MediaPlayer.TrackDescription findMatchingTrack(
            MediaPlayer.TrackDescription[] tracks,
            String targetName,
            int targetIndex,
            int fallbackId
    ) {
        if (tracks == null) return null;
        List<MediaPlayer.TrackDescription> valid = new ArrayList<>();
        for (MediaPlayer.TrackDescription tr : tracks) {
            if (tr.id != -1) valid.add(tr);
        }
        if (valid.isEmpty()) return null;

        String rawTarget = targetName != null ? targetName.trim().toLowerCase(Locale.US) : "";
        String cleanTarget = cleanRipperTags(rawTarget).toLowerCase(Locale.US);
        String targetLang = extractLangKeyword(rawTarget);

        if (!rawTarget.isEmpty()) {
            for (MediaPlayer.TrackDescription tr : valid) {
                String trRaw = tr.name != null ? tr.name.trim().toLowerCase(Locale.US) : "";
                String trClean = cleanRipperTags(trRaw).toLowerCase(Locale.US);
                if (trRaw.equals(rawTarget)
                        || (!cleanTarget.isEmpty() && trClean.equals(cleanTarget))) {
                    return tr;
                }
            }
        }

        if (!targetLang.isEmpty()) {
            for (MediaPlayer.TrackDescription tr : valid) {
                if (targetLang.equals(extractLangKeyword(tr.name))) {
                    return tr;
                }
            }
        }

        if (targetIndex >= 0 && targetIndex < valid.size()) {
            return valid.get(targetIndex);
        }

        if (fallbackId != Integer.MIN_VALUE && fallbackId != -1) {
            for (MediaPlayer.TrackDescription tr : valid) {
                if (tr.id == fallbackId) return tr;
            }
        }
        return null;
    }

    private void tryRestoreAudioAndSubTracks() {
        if (mediaPlayer == null) return;
        try {
            MediaPlayer.TrackDescription[] aTracks = mediaPlayer.getAudioTracks();
            if (pendingAudioRestore) {
                if (lastAudioDisabled) {
                    mediaPlayer.setAudioTrack(-1);
                    pendingAudioRestore = false;
                } else if (playingLocalSingleAudioM3u8) {
                    // Single-audio local playlist already has ONLY the user's chosen track
                    if (aTracks != null && aTracks.length > 0 && mediaPlayer.getAudioTrack() <= 0) {
                        for (MediaPlayer.TrackDescription tr : aTracks) {
                            if (tr != null && tr.id != -1) {
                                mediaPlayer.setAudioTrack(tr.id);
                                break;
                            }
                        }
                    }
                    mediaPlayer.setAudioDelay(0L);
                    pendingAudioRestore = false;
                } else if (userLockedAudio) {
                    MediaPlayer.TrackDescription matched = findMatchingTrack(
                            aTracks, lastAudioTrackName, lastAudioTrackIndex, pendingAudioId);
                    if (matched != null) {
                        if (mediaPlayer.getAudioTrack() != matched.id) {
                            mediaPlayer.setAudioTrack(matched.id);
                        }
                        mediaPlayer.setAudioDelay(0L);
                        lastAudioTrackId = matched.id;
                        pendingAudioRestore = false;
                    }
                } else if (aTracks != null && aTracks.length > 0) {
                    if (mediaPlayer.getAudioTrack() <= 0) {
                        MediaPlayer.TrackDescription bestDolby = findBestDolbyAudioTrack(aTracks);
                        if (bestDolby != null) {
                            mediaPlayer.setAudioTrack(bestDolby.id);
                        }
                    }
                    syncActiveHlsAudioFromPlayer();
                    mediaPlayer.setAudioDelay(0L);
                    pendingAudioRestore = false;
                }
            } else if (!lastAudioDisabled && mediaPlayer.getAudioTrack() <= 0 && aTracks != null) {
                MediaPlayer.TrackDescription matched = (!playingLocalSingleAudioM3u8 && userLockedAudio)
                        ? findMatchingTrack(aTracks, lastAudioTrackName, lastAudioTrackIndex, lastAudioTrackId)
                        : null;
                if (matched == null) matched = findBestDolbyAudioTrack(aTracks);
                if (matched != null) {
                    mediaPlayer.setAudioTrack(matched.id);
                    mediaPlayer.setAudioDelay(0L);
                }
            }

            if (pendingSpuRestore) {
                if (lastSpuDisabled) {
                    mediaPlayer.setSpuTrack(-1);
                    pendingSpuRestore = false;
                } else if (lastSpuTrackIndex >= 0 || !lastSpuTrackName.isEmpty()
                        || (pendingSpuId != Integer.MIN_VALUE && pendingSpuId != -1)) {
                    MediaPlayer.TrackDescription[] sTracks = mediaPlayer.getSpuTracks();
                    MediaPlayer.TrackDescription matchedSub = findMatchingTrack(
                            sTracks, lastSpuTrackName, lastSpuTrackIndex, pendingSpuId);
                    if (matchedSub != null) {
                        if (mediaPlayer.getSpuTrack() != matchedSub.id) {
                            mediaPlayer.setSpuTrack(matchedSub.id);
                        }
                        lastSpuTrackId = matchedSub.id;
                        pendingSpuRestore = false;
                    }
                } else {
                    pendingSpuRestore = false;
                }
            }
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
        options.add("--network-caching=800");
        options.add("--file-caching=300");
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
                tryRestoreAudioAndSubTracks();
                handler.postDelayed(this::tryRestoreAudioAndSubTracks, 250);
                handler.removeCallbacks(clearPendingTrackRestoreRunnable);
                handler.postDelayed(clearPendingTrackRestoreRunnable, 2500);
                scheduleHideControls();
            } else if (event.type == MediaPlayer.Event.TimeChanged) {
                if (loadingBrandContainer != null && loadingBrandContainer.getVisibility() == View.VISIBLE && mediaPlayer.isPlaying()) {
                    hideBrandOverlay();
                }
            } else if (event.type == MediaPlayer.Event.ESAdded) {
                tryRestoreAudioAndSubTracks();
            } else if (event.type == MediaPlayer.Event.Paused) {
                snapshotCurrentPlaybackState();
                if (btnPlayPause != null) btnPlayPause.setImageResource(R.drawable.ic_vlc_play);
                showControls();
            } else if (event.type == MediaPlayer.Event.Buffering) {
                float pct = event.getBuffering();
                if (pct >= 100f) {
                    hideBrandOverlay();
                    ensureMusicAudioHealthy();
                    tryRestoreAudioAndSubTracks();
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
                snapshotCurrentPlaybackState();
                hideBrandOverlay();
                Toast.makeText(this, "Playback error. Try another server.", Toast.LENGTH_LONG).show();
            }
        }));
    }

    private void playMediaFast(long resumePositionMs, int restoreAudioId, int restoreSpuId, boolean forceRecreateEngine) {
        ensureVlcEngine(forceRecreateEngine);

        if (!forceRecreateEngine && mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Exception ignored) {}
        }

        pendingResumeMs = resumePositionMs;
        pendingAudioId = restoreAudioId;
        pendingSpuId = restoreSpuId;
        pendingResumeCheck = true;
        pendingAudioRestore = true;
        pendingSpuRestore = true;

        handler.removeCallbacks(clearPendingTrackRestoreRunnable);

        String targetUrl = (activePlayUrl != null && !activePlayUrl.isEmpty()) ? activePlayUrl : masterVideoUrl;
        Media media = targetUrl.startsWith("/")
                ? new Media(libVLC, targetUrl)
                : new Media(libVLC, Uri.parse(targetUrl));
        media.setHWDecoderEnabled(true, false);
        media.addOption(":network-caching=800");
        media.addOption(":file-caching=300");
        media.addOption(":http-reconnect");
        media.addOption(":http-referrer=" + SITE_REFERRER);
        media.addOption(":http-user-agent=" + MOBILE_UA);
        media.addOption(":freetype-rel-fontsize=" + currentSubFontSize);
        if (playingLocalSingleAudioM3u8 && selectedQualityIndex > 0) {
            media.addOption(":adaptive-logic=highest");
        }

        if (resumePositionMs > 2000L) {
            float startSec = resumePositionMs / 1000.0f;
            media.addOption(String.format(Locale.US, ":start-time=%.2f", startSec));
        }

        mediaPlayer.setMedia(media);
        media.release();

        showBrandOverlay(resumePositionMs > 2000L ? ("Resuming " + formatTime(resumePositionMs) + "...") : "Loading...", false);
        mediaPlayer.play();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        hideSystemUi();
        setContentView(R.layout.activity_vlc_player);

        String videoUrl = getIntent().getStringExtra(EXTRA_VIDEO_URL);
        String videoTitle = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
        if (videoUrl == null || videoUrl.trim().isEmpty()) {
            Toast.makeText(this, "Invalid video URL", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (videoTitle != null && !videoTitle.trim().isEmpty()) {
            movieDisplayTitle = videoTitle.trim();
        }
        resumePrefsKey = buildResumeKey(movieDisplayTitle);

        masterVideoUrl = videoUrl.trim()
                .replace(" ", "%20")
                .replace("(", "%28")
                .replace(")", "%29");
        activePlayUrl = masterVideoUrl;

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
        btnQuality = findViewById(R.id.btn_quality);
        btnPlayPause = findViewById(R.id.btn_play_pause);
        btnUnlock = findViewById(R.id.btn_unlock);
        btnRotate = findViewById(R.id.btn_rotate);

        ImageButton btnBack = findViewById(R.id.btn_back);
        ImageButton btnTracks = findViewById(R.id.btn_tracks);
        ImageButton btnAspect = findViewById(R.id.btn_aspect);
        ImageButton btnLock = findViewById(R.id.btn_lock);

        if (tvTitle != null) {
            tvTitle.setText(movieDisplayTitle);
        }

        if (btnQuality != null) {
            btnQuality.setOnClickListener(v -> {
                showControls();
                showQualitySelectorDialog();
            });
        }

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

        loadHlsQualitiesAsync(masterVideoUrl);

        long savedPos = getSavedWatchPosition();
        playMediaFast(savedPos, Integer.MIN_VALUE, Integer.MIN_VALUE, true);

        handler.post(progressUpdater);
        scheduleHideControls();

        if (btnBack != null) btnBack.setOnClickListener(v -> {
            snapshotCurrentPlaybackState();
            finish();
        });
        if (btnTracks != null) btnTracks.setOnClickListener(v -> { showControls(); showSideBySideTracksDialog(); });
        if (btnRotate != null) {
            btnRotate.setImageResource(R.drawable.ic_vlc_rotate);
            btnRotate.setOnClickListener(v -> toggleOrientationLock());
            btnRotate.setOnLongClickListener(v -> { manualFlipOrientation(); return true; });
        }
        if (btnPlayPause != null) btnPlayPause.setOnClickListener(v -> { togglePlayPause(); scheduleHideControls(); });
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
    }

    private void togglePlayPause() {
        if (mediaPlayer == null) return;
        if (mediaPlayer.isPlaying()) {
            snapshotCurrentPlaybackState();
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

    private void showSideBySideTracksDialog() {
        if (mediaPlayer == null) return;
        handler.removeCallbacks(hideControlsRunnable);
        syncActiveHlsAudioFromPlayer();

        MediaPlayer.TrackDescription[] audioTracks = mediaPlayer.getAudioTracks();
        MediaPlayer.TrackDescription[] spuTracks = mediaPlayer.getSpuTracks();
        boolean useHlsAudioList = hlsAudioTracks.size() > 1;

        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(14 * density);
        int itemPadV = Math.round(9 * density);
        int itemPadH = Math.round(10 * density);

        GradientDrawable dialogBg = new GradientDrawable();
        dialogBg.setColor(Color.parseColor("#E60D0F14"));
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

        int currentAudioId = mediaPlayer.getAudioTrack();
        if (useHlsAudioList) {
            audioList.addView(buildTrackRow("Disable track", lastAudioDisabled || currentAudioId == -1, itemPadH, itemPadV));
            for (int i = 0; i < hlsAudioTracks.size(); i++) {
                HlsAudioTrack hTr = hlsAudioTracks.get(i);
                String label = formatAudioDisplayLabel(hTr.rawName, i + 1);
                boolean isSel = !lastAudioDisabled && currentAudioId != -1 && (i == selectedHlsAudioIndex);
                audioList.addView(buildTrackRow(label, isSel, itemPadH, itemPadV));
            }
        } else if (audioTracks != null && audioTracks.length > 0) {
            int aNum = 1;
            for (int i = 0; i < audioTracks.length; i++) {
                MediaPlayer.TrackDescription tr = audioTracks[i];
                String label = formatTrackLabel(tr, true, tr.id == -1 ? 0 : aNum++);
                audioList.addView(buildTrackRow(label, tr.id == currentAudioId, itemPadH, itemPadV));
            }
        } else {
            TextView emptyAudio = new TextView(this);
            emptyAudio.setText("No audio tracks");
            emptyAudio.setTextColor(Color.parseColor("#8E95A5"));
            emptyAudio.setTextSize(13f);
            emptyAudio.setPadding(itemPadH, itemPadV, itemPadH, itemPadV);
            audioList.addView(emptyAudio);
        }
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

        int currentSpuId = mediaPlayer.getSpuTrack();
        if (spuTracks != null && spuTracks.length > 0) {
            int sNum = 1;
            for (int i = 0; i < spuTracks.length; i++) {
                MediaPlayer.TrackDescription tr = spuTracks[i];
                String label = formatTrackLabel(tr, false, tr.id == -1 ? 0 : sNum++);
                subList.addView(buildTrackRow(label, tr.id == currentSpuId, itemPadH, itemPadV));
            }
        } else {
            TextView emptySub = new TextView(this);
            emptySub.setText("Disable track");
            emptySub.setTextColor(Color.parseColor("#8E95A5"));
            emptySub.setTextSize(13f);
            emptySub.setPadding(itemPadH, itemPadV, itemPadH, itemPadV);
            subList.addView(emptySub);
        }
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

        if (useHlsAudioList) {
            bindHlsAudioClicks(audioList, audioTracks, dialog);
        } else {
            bindDismissOnSelect(audioList, audioTracks, true, dialog);
        }
        bindDismissOnSelect(subList, spuTracks, false, dialog);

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
                    syncActiveHlsAudioFromPlayer();
                    snapshotCurrentPlaybackState();
                    currentSubFontSize = newSize;
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putInt(KEY_SUB_SIZE, newSize).apply();
                    long pos = (mediaPlayer != null && mediaPlayer.getTime() > 0L) ? mediaPlayer.getTime() : getSavedWatchPosition();
                    if (!qualityOptions.isEmpty() && selectedQualityIndex >= 0 && selectedQualityIndex < qualityOptions.size()) {
                        activePlayUrl = buildLocalQualityPlaylist(qualityOptions.get(selectedQualityIndex));
                    }
                    Toast.makeText(VlcPlayerActivity.this, "Subtitle Size: " + SUB_SIZE_LABELS[idx], Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    playMediaFast(pos, lastAudioTrackId, lastSpuTrackId, true);
                }
            }
        });

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
    }

    private void bindHlsAudioClicks(
            LinearLayout listView,
            MediaPlayer.TrackDescription[] currentVlcTracks,
            AlertDialog dialog
    ) {
        if (listView.getChildCount() == 0) return;

        // Row 0 = Disable track
        listView.getChildAt(0).setOnClickListener(v -> {
            userLockedAudio = true;
            lastAudioDisabled = true;
            pendingAudioRestore = false;
            lastAudioTrackId = -1;
            mediaPlayer.setAudioTrack(-1);
            Toast.makeText(this, "Audio Disabled", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        });

        for (int i = 0; i < hlsAudioTracks.size(); i++) {
            int rowIdx = i + 1;
            if (rowIdx >= listView.getChildCount()) break;
            final int hlsIdx = i;
            final HlsAudioTrack hTr = hlsAudioTracks.get(hlsIdx);
            final String label = formatAudioDisplayLabel(hTr.rawName, hlsIdx + 1);

            listView.getChildAt(rowIdx).setOnClickListener(v -> {
                dialog.dismiss();
                userLockedAudio = true;
                lastAudioDisabled = false;
                pendingAudioRestore = false;
                selectedHlsAudioIndex = hlsIdx;
                lastAudioTrackName = hTr.rawName;
                lastAudioTrackIndex = hlsIdx;

                // Fast instant switch if all tracks are currently loaded in LibVLC (Auto master)
                if (!playingLocalSingleAudioM3u8 && currentVlcTracks != null) {
                    MediaPlayer.TrackDescription matched = findMatchingTrack(currentVlcTracks, hTr.rawName, hlsIdx, Integer.MIN_VALUE);
                    if (matched != null) {
                        lastAudioTrackId = matched.id;
                        mediaPlayer.setAudioTrack(matched.id);
                        mediaPlayer.setAudioDelay(0L);
                        ensureMusicAudioHealthy();
                        Toast.makeText(this, "Audio Locked: " + label, Toast.LENGTH_SHORT).show();
                        return;
                    }
                }

                // Single-audio local playlist: rebuild with chosen audio track and resume
                long curPos = (mediaPlayer != null && mediaPlayer.getTime() > 0L)
                        ? mediaPlayer.getTime()
                        : getSavedWatchPosition();
                if (!qualityOptions.isEmpty() && selectedQualityIndex >= 0 && selectedQualityIndex < qualityOptions.size()) {
                    activePlayUrl = buildLocalQualityPlaylist(qualityOptions.get(selectedQualityIndex));
                }
                Toast.makeText(this, "Audio Locked: " + label, Toast.LENGTH_SHORT).show();
                playMediaFast(curPos, lastAudioTrackId, lastSpuTrackId, false);
            });
        }
    }

    private void bindDismissOnSelect(
            LinearLayout listView,
            MediaPlayer.TrackDescription[] tracks,
            boolean isAudio,
            AlertDialog dialog
    ) {
        if (tracks == null) return;
        int count = Math.min(listView.getChildCount(), tracks.length);
        int num = 1;
        for (int i = 0; i < count; i++) {
            final int idx = i;
            MediaPlayer.TrackDescription tr = tracks[idx];
            final String label = formatTrackLabel(tr, isAudio, tr.id == -1 ? 0 : num++);
            listView.getChildAt(i).setOnClickListener(v -> {
                if (isAudio) {
                    userLockedAudio = true;
                    pendingAudioRestore = false;
                    captureTrackSelection(tracks, tr.id, true);
                    mediaPlayer.setAudioTrack(tr.id);
                    mediaPlayer.setAudioDelay(0L);
                    ensureMusicAudioHealthy();
                    Toast.makeText(this, "Audio Locked: " + label, Toast.LENGTH_SHORT).show();
                } else {
                    pendingSpuRestore = false;
                    captureTrackSelection(tracks, tr.id, false);
                    mediaPlayer.setSpuTrack(tr.id);
                    Toast.makeText(this, "Subtitle: " + label, Toast.LENGTH_SHORT).show();
                }
                dialog.dismiss();
            });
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

    @Override
    public void onBackPressed() {
        if (isLocked) {
            toggleControls();
            return;
        }
        snapshotCurrentPlaybackState();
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
        snapshotCurrentPlaybackState();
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
            if (!qualityOptions.isEmpty() && selectedQualityIndex >= 0 && selectedQualityIndex < qualityOptions.size()) {
                activePlayUrl = buildLocalQualityPlaylist(qualityOptions.get(selectedQualityIndex));
            }
            playMediaFast(resumePos, lastAudioTrackId, lastSpuTrackId, false);
            return;
        }

        try {
            mediaPlayer.detachViews();
            mediaPlayer.attachViews(videoLayout, null, false, false);
            mediaPlayer.setVideoScale(scaleTypes[aspectMode]);
            if (speedIndex != 1) {
                mediaPlayer.setRate(SPEED_VALUES[speedIndex]);
            }
            if (resumePos > 3000L && Math.abs(mediaPlayer.getTime() - resumePos) > 4000L) {
                mediaPlayer.setTime(resumePos, false);
            }
            pendingAudioRestore = true;
            pendingSpuRestore = true;
            tryRestoreAudioAndSubTracks();
            if (pausedByLifecycle || !mediaPlayer.isPlaying()) {
                mediaPlayer.play();
            }
        } catch (Exception e) {
            playMediaFast(resumePos, lastAudioTrackId, lastSpuTrackId, true);
        }
        pausedByLifecycle = false;
    }

    @Override
    protected void onStop() {
        super.onStop();
        snapshotCurrentPlaybackState();
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Exception ignored) {}
            pausedByLifecycle = true;
        }
    }

    @Override
    protected void onDestroy() {
        isActivityFinished = true;
        snapshotCurrentPlaybackState();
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
