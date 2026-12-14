package com.jjmovies.app;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.ByteArrayInputStream;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class EmbedSnifferActivity extends AppCompatActivity {

    public static final String EXTRA_EMBED_URL = "embed_url";
    public static final String EXTRA_VIDEO_TITLE = "video_title";

    private static final String DESKTOP_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";

    private WebView snifferWebView;
    private LinearLayout loadingOverlay;
    private TextView hintBanner;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean streamCaptured = new AtomicBoolean(false);

    private String embedUrl = "";
    private String videoTitle = "JJ Movies";
    private String lastPageUrl = "";

    private final Runnable revealWebViewRunnable = () -> {
        if (!streamCaptured.get() && !isFinishing()) {
            if (loadingOverlay != null) loadingOverlay.setVisibility(View.GONE);
            if (hintBanner != null) hintBanner.setVisibility(View.VISIBLE);
        }
    };

    private boolean isAdUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(Locale.US);
        return u.contains("doubleclick.net")
            || u.contains("googlesyndication")
            || u.contains("popads")
            || u.contains("popcash")
            || u.contains("propellerads")
            || u.contains("adsterra")
            || u.contains("exoclick")
            || u.contains("clickadu")
            || u.contains("hilltopads")
            || u.contains("monetag")
            || u.contains("acscdn")
            || u.contains("trafficjunky")
            || u.contains("juicyads")
            || u.contains("histats.com")
            || u.contains("mc.yandex.ru")
            || u.contains("/vast")
            || u.contains("prebid");
    }

    private boolean isRealMediaStream(String url) {
        if (url == null || url.isEmpty()) return false;
        String u = url.toLowerCase(Locale.US);
        if (u.startsWith("blob:") || u.startsWith("data:")) return false;
        if (isAdUrl(u)) return false;

        // Ignore image, script, subtitle & individual segment chunks
        if (u.contains(".jpg") || u.contains(".png") || u.contains(".webp")
            || u.contains(".js") || u.contains(".css") || u.contains(".vtt")
            || u.contains(".srt") || u.contains(".ts?") || u.endsWith(".ts")) {
            return false;
        }

        return u.contains(".m3u8")
            || u.contains(".mp4")
            || u.contains(".mpd")
            || u.contains("master.txt")
            || u.contains("/hls/")
            || (u.contains("mime=video") && !u.contains("preview"));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        embedUrl = getIntent().getStringExtra(EXTRA_EMBED_URL);
        String t = getIntent().getStringExtra(EXTRA_VIDEO_TITLE);
        if (t != null && !t.trim().isEmpty()) videoTitle = t.trim();

        if (embedUrl == null || embedUrl.trim().isEmpty()) {
            Toast.makeText(this, "Invalid embed link", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        lastPageUrl = embedUrl.trim();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        snifferWebView = new WebView(this);
        snifferWebView.setBackgroundColor(Color.BLACK);
        root.addView(snifferWebView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ));

        // Top hint banner (shown only if user needs to tap Play once)
        hintBanner = new TextView(this);
        hintBanner.setText("▶ Tap Play once — opening in JJ Player automatically");
        hintBanner.setTextColor(Color.WHITE);
        hintBanner.setTextSize(12.5f);
        hintBanner.setBackgroundColor(Color.parseColor("#CCFF2450"));
        hintBanner.setPadding(24, 14, 24, 14);
        hintBanner.setGravity(Gravity.CENTER);
        hintBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        );
        root.addView(hintBanner, hLp);

        // Initial loading screen while sniffing in background
        loadingOverlay = new LinearLayout(this);
        loadingOverlay.setOrientation(LinearLayout.VERTICAL);
        loadingOverlay.setGravity(Gravity.CENTER);
        loadingOverlay.setBackgroundColor(Color.parseColor("#FF0B0D14"));

        ProgressBar pb = new ProgressBar(this);
        pb.getIndeterminateDrawable().setTint(Color.parseColor("#FF2450"));
        loadingOverlay.addView(pb);

        TextView tvLoad = new TextView(this);
        tvLoad.setText("⚡ Extracting stream for JJ Player...");
        tvLoad.setTextColor(Color.WHITE);
        tvLoad.setTextSize(14f);
        tvLoad.setPadding(0, 24, 0, 0);
        loadingOverlay.addView(tvLoad);

        root.addView(loadingOverlay, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ));

        setContentView(root);

        WebSettings ws = snifferWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        ws.setSupportMultipleWindows(false);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);
        ws.setUserAgentString(DESKTOP_UA);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(snifferWebView, true);

        snifferWebView.setWebChromeClient(new WebChromeClient());
        snifferWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return super.shouldInterceptRequest(view, request);
                }
                String reqUrl = request.getUrl().toString();

                if (isAdUrl(reqUrl)) {
                    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }

                if (!streamCaptured.get() && isRealMediaStream(reqUrl)) {
                    if (streamCaptured.compareAndSet(false, true)) {
                        Map<String, String> headers = request.getRequestHeaders();
                        String ref = headers != null ? headers.get("Referer") : null;
                        if (ref == null || ref.isEmpty()) ref = lastPageUrl;
                        String ua = (headers != null && headers.get("User-Agent") != null)
                            ? headers.get("User-Agent") : DESKTOP_UA;
                        launchNativeVlc(reqUrl, ref, ua);
                    }
                    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }

                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request != null && request.getUrl() != null && isAdUrl(request.getUrl().toString())) {
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url != null && !url.isEmpty()) lastPageUrl = url;
                // Auto-trigger play button inside common embed players (JWPlayer / Plyr / VideoJS)
                String autoPlayJs = "(function(){"
                    + "try{"
                    + "  if(window.jwplayer && typeof jwplayer().play==='function'){ jwplayer().play(true); }"
                    + "  var btns=document.querySelectorAll('.jw-icon-display,.plyr__control--overlaid,.vjs-big-play-button,button[aria-label*=Play]');"
                    + "  if(btns.length){ btns[0].click(); }"
                    + "  var v=document.querySelector('video'); if(v){ v.muted=false; v.play().catch(function(){}); }"
                    + "}catch(e){}"
                    + "})();";
                view.evaluateJavascript(autoPlayJs, null);
            }
        });

        // If stream isn't captured automatically in 5s, show page so user can tap Play once
        handler.postDelayed(revealWebViewRunnable, 5000L);
        snifferWebView.loadUrl(lastPageUrl);
    }

    private void launchNativeVlc(String mediaUrl, String referer, String userAgent) {
        handler.removeCallbacks(revealWebViewRunnable);
        runOnUiThread(() -> {
            if (isFinishing()) return;
            try {
                if (snifferWebView != null) {
                    snifferWebView.stopLoading();
                    snifferWebView.loadUrl("about:blank");
                }
            } catch (Exception ignored) {}

            Intent intent = new Intent(EmbedSnifferActivity.this, VlcPlayerActivity.class);
            intent.putExtra(VlcPlayerActivity.EXTRA_VIDEO_URL, mediaUrl);
            intent.putExtra(VlcPlayerActivity.EXTRA_VIDEO_TITLE, videoTitle);
            intent.putExtra(VlcPlayerActivity.EXTRA_REFERER, referer);
            intent.putExtra(VlcPlayerActivity.EXTRA_USER_AGENT, userAgent);
            startActivity(intent);
            finish();
        });
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (snifferWebView != null) {
            try {
                snifferWebView.stopLoading();
                snifferWebView.destroy();
            } catch (Exception ignored) {}
            snifferWebView = null;
        }
        super.onDestroy();
    }
}
