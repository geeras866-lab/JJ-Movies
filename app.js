// Zero external URLs, zero API keys, zero secrets
var API_BASE = "./api";
var TELEGRAM_BOT_USERNAME = "jj_files_bot";

var movies = [];
var movieGrid = document.getElementById("movieGrid");
var searchInput = document.getElementById("searchInput");
var genreFilter = document.getElementById("genreFilter");
var yearFilter = document.getElementById("yearFilter");
var movieCount = document.getElementById("movieCount");
var emptyMessage = document.getElementById("emptyMessage");
var movieModal = document.getElementById("movieModal");
var modalDetails = document.getElementById("modalDetails");

var carouselInterval = null;
var inlineSearch = "";
var currentActiveStreamUrl = "";
var currentActiveMovieTitle = "JJ Movies";
var currentActiveResumeKey = "";
var jjActiveHls = null;
var MOVIES_CACHE_KEY = "jj_movies_cache_v4";

// ---------- Environment Detection ----------
function isTvAppMode() {
  var ua = navigator.userAgent || "";
  return /JJTV/i.test(ua) || /[?&]tv=1/.test(location.search);
}

function hasNativeVlcBridge() {
  return Boolean(window.AndroidVlc && typeof window.AndroidVlc.playVideo === "function");
}

function isRunningInsideApk() {
  var ua = navigator.userAgent || "";
  var isCap = Boolean(window.Capacitor && window.Capacitor.isNativePlatform && window.Capacitor.isNativePlatform());
  var isWv = /wv|Android.*Version\/[0-9.]+/i.test(ua);
  return isCap || isWv || isTvAppMode() || hasNativeVlcBridge() || window.location.protocol === "capacitor:" || window.location.hostname === "localhost";
}

// ---------- Basic Helpers ----------
function escapeHTML(value) {
  return String(value == null ? "" : value).replace(/[&<>"']/g, function (c) {
    return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
  });
}

function safeURL(value) {
  if (!value) return "";
  var val = String(value).trim();
  if (!val) return "";
  if (!val.startsWith("http://") && !val.startsWith("https://")) {
    val = "https://" + val;
  }
  return val;
}

function safeAppDownloadURL(value) {
  var val = String(value || "").trim();
  if (!val) return "";
  if (val === "./jj-movies.apk" || val === "/jj-movies.apk" || val === "jj-movies.apk") return "./jj-movies.apk";
  if (val === "./jj-movies-tv.apk" || val === "/jj-movies-tv.apk" || val === "jj-movies-tv.apk") return "./jj-movies-tv.apk";
  return safeURL(val);
}

function parseScreenshotsList(raw) {
  if (!raw) return [];
  if (Array.isArray(raw)) return raw.map(safeURL).filter(Boolean);
  return String(raw)
    .split(/[\n,]+/)
    .map(function (u) { return safeURL(u.trim()); })
    .filter(function (u) { return /^https?:\/\//i.test(u); });
}

function applyAppDownloadUrlFromSettings(data) {
  if (isTvAppMode() || !Array.isArray(data)) return;

  function bindDownloadButtons(ids, rawUrl) {
    var targetUrl = safeAppDownloadURL(rawUrl);
    if (!targetUrl) return;
    var isExternal = /^https?:\/\//i.test(targetUrl);
    ids.forEach(function (id) {
      var el = document.getElementById(id);
      if (!el) return;
      el.setAttribute("href", targetUrl);
      if (isExternal) {
        el.removeAttribute("download");
        el.setAttribute("target", "_blank");
        el.setAttribute("rel", "noopener noreferrer");
      } else {
        el.setAttribute("download", "");
        el.removeAttribute("target");
        el.removeAttribute("rel");
      }
    });
  }

  var appCfgRow = data.find(function (r) { return r && r.key === "app_download_config"; });
  if (appCfgRow && appCfgRow.value && appCfgRow.value.url) {
    bindDownloadButtons(["navAppDownloadLink", "bannerAppDownloadLink", "footerAppDownloadLink"], appCfgRow.value.url);
  }

  var tvDlRow = data.find(function (r) { return r && r.key === "tv_app_download_config"; });
  var tvCtrlRow = data.find(function (r) { return r && r.key === "tv_app_control_config"; });
  var tvUrl = (tvDlRow && tvDlRow.value && tvDlRow.value.url) ||
    (tvCtrlRow && tvCtrlRow.value && (tvCtrlRow.value.tv_update_url || tvCtrlRow.value.update_url)) || "";
  if (tvUrl) {
    bindDownloadButtons(["navTvDownloadLink", "bannerTvDownloadLink", "footerTvDownloadLink"], tvUrl);
  }
}

// ---------- Strict App Maintenance & Version Control (Mobile APK Only) ----------
window.__JJ_APP_BLOCKED = false;

function getInstalledApkVersionCode() {
  try {
    if (window.AndroidVlc && typeof window.AndroidVlc.getAppVersionCode === "function") {
      var code = parseInt(window.AndroidVlc.getAppVersionCode(), 10);
      if (!isNaN(code) && code > 0) return code;
    }
  } catch (e) {}
  return 1;
}

function showStrictAppBlockOverlay(cfg) {
  window.__JJ_APP_BLOCKED = true;
  var existing = document.getElementById("jjStrictBlockOverlay");
  if (existing) existing.remove();
  var noticeModal = document.getElementById("jjStartupNoticeModal");
  if (noticeModal) noticeModal.remove();

  var wrap = document.createElement("div");
  wrap.id = "jjStrictBlockOverlay";
  wrap.style.cssText =
    "position:fixed;inset:0;z-index:2147483647;background:#080d18;display:flex;align-items:center;justify-content:center;padding:24px;";

  var btnHtml = cfg.actionUrl
    ? '<a class="jj-strict-update-btn" href="' + escapeHTML(cfg.actionUrl) + '" target="_blank" rel="noopener noreferrer" style="display:inline-block;width:100%;padding:14px 18px;margin-top:18px;background:linear-gradient(135deg,#ff2450,#ff6b00);color:#fff;text-decoration:none;border-radius:12px;font-weight:800;font-size:15px;">⬇ ' + escapeHTML(cfg.actionLabel || "Update New App") + '</a>'
    : "";

  wrap.innerHTML =
    '<div style="width:100%;max-width:380px;background:#111827;border:1.5px solid rgba(255,36,80,.45);border-radius:20px;padding:26px 22px;text-align:center;color:#f8fafc;box-shadow:0 24px 60px rgba(0,0,0,.95);">' +
      '<div style="font-size:44px;margin-bottom:10px;">' + escapeHTML(cfg.icon || "🛠️") + '</div>' +
      '<div style="display:inline-block;background:#ff2450;color:#fff;font-size:10px;font-weight:800;letter-spacing:1.2px;padding:3px 10px;border-radius:999px;margin-bottom:12px;">JJ MOVIES</div>' +
      '<h2 style="margin:0 0 10px;font-size:21px;font-weight:900;color:#fff;">' + escapeHTML(cfg.title) + '</h2>' +
      '<p style="margin:0;font-size:14px;line-height:1.6;color:#cbd5e1;white-space:pre-line;">' + escapeHTML(cfg.message) + '</p>' +
      btnHtml +
    '</div>';

  document.body.style.overflow = "hidden";
  document.body.appendChild(wrap);
}

function applyAppControlFromSettings(data) {
  if (!isRunningInsideApk() || isTvAppMode() || !Array.isArray(data)) return;
  var ctrlRow = data.find(function (r) { return r && r.key === "app_control_config"; });
  if (!ctrlRow || !ctrlRow.value) return;
  var cfg = ctrlRow.value;

  if (cfg.maintenance === true) {
    showStrictAppBlockOverlay({
      icon: "🛠️",
      title: "App Under Maintenance",
      message: cfg.maintenance_message || "This app is currently under maintenance. Please check back soon.",
      actionUrl: "",
      actionLabel: ""
    });
    return;
  }

  var minVer = parseInt(cfg.min_version_code, 10) || 1;
  var currentVer = getInstalledApkVersionCode();
  if (currentVer < minVer) {
    var fallbackAppRow = data.find(function (r) { return r && r.key === "app_download_config"; });
    var downloadLink = safeAppDownloadURL(cfg.update_url || (fallbackAppRow && fallbackAppRow.value && fallbackAppRow.value.url) || "./jj-movies.apk");
    showStrictAppBlockOverlay({
      icon: "🚀",
      title: cfg.update_title || "Update New App",
      message: cfg.update_message || "You are using an older version of JJ Movies. Please update to continue.",
      actionUrl: downloadLink,
      actionLabel: "Update New App"
    });
  }
}

function buildTelegramBotStartUrl(versionOrId) {
  var payload = String(versionOrId == null ? "" : versionOrId).trim();
  if (!payload) return "https://t.me/" + TELEGRAM_BOT_USERNAME;
  return "https://t.me/" + TELEGRAM_BOT_USERNAME + "?start=" + encodeURIComponent(payload);
}

function isSeries(movie) {
  return Boolean(movie && movie.type === "series");
}

function getMoviePinLabel(movie) {
  if (!movie || movie.pinned !== true) return "";
  return String(movie.pinLabel || "").trim();
}

function getAdaptivePosterUrl(originalUrl) {
  if (!originalUrl) return "";
  var val = String(originalUrl).trim();
  if ((!val.startsWith("http://") && !val.startsWith("https://")) || val.includes(" ") || val.includes("api.telegram.org") || val.includes("t.me")) {
    return "";
  }
  var conn = navigator.connection || navigator.mozConnection || navigator.webkitConnection;
  var isWifi = Boolean(conn && conn.type === "wifi" && !conn.saveData);
  if (val.includes("image.tmdb.org/t/p/")) {
    return isWifi ? val.replace(/\/t\/p\/[^\/]+/, "/t/p/w500") : val.replace(/\/t\/p\/[^\/]+/, "/t/p/w185");
  }
  return val;
}

function handleMissingPoster(imgElement, movieTitle) {
  if (!imgElement || !imgElement.parentNode) return;
  if (imgElement.classList.contains("modal-mini-poster") || imgElement.classList.contains("banner-bg-img")) {
    imgElement.style.display = "none";
    return;
  }
  var placeholder = document.createElement("div");
  placeholder.className = "poster-placeholder";
  placeholder.textContent = movieTitle || "Movie";
  imgElement.replaceWith(placeholder);
}
window.handleMissingPoster = handleMissingPoster;

// ---------- Continue Watching Helpers ----------
function computeResumeStorageKey(meta, fallbackTitle) {
  if (meta && meta.episodeId) return "jj_watch_pos_ep_" + String(meta.episodeId);
  if (meta && meta.id) return "jj_watch_pos_movie_" + String(meta.id);
  var cleanTitle = String(fallbackTitle || currentActiveMovieTitle || "").trim().toLowerCase().replace(/[^a-z0-9]+/g, "_");
  return cleanTitle ? ("jj_watch_pos_title_" + cleanTitle) : "";
}

function saveVideoResumeTime(video, key) {
  var storageKey = key || currentActiveResumeKey;
  if (!video || !storageKey) return;
  var sec = Number(video.currentTime);
  if (!Number.isFinite(sec) || sec < 3) return;
  if (Number.isFinite(video.duration) && video.duration > 15 && sec > video.duration - 8) return;
  try { localStorage.setItem(storageKey, JSON.stringify({ time: Math.floor(sec), updatedAt: Date.now() })); } catch (e) {}
}

function getSavedVideoResumeTime(key) {
  var storageKey = key || currentActiveResumeKey;
  if (!storageKey) return 0;
  try {
    var parsed = JSON.parse(localStorage.getItem(storageKey) || "null");
    if (parsed && typeof parsed.time === "number" && parsed.time > 3) return Math.floor(parsed.time);
  } catch (e) {}
  return 0;
}

function destroyActiveHlsPlayer() {
  if (jjActiveHls) {
    try { jjActiveHls.stopLoad(); jjActiveHls.detachMedia(); jjActiveHls.destroy(); } catch (e) {}
    jjActiveHls = null;
  }
}

// ---------- Opaque Server Proxy & Filemoon / Embed Stream Helpers ----------
async function fetchFromApi(type, params) {
  var query = new URLSearchParams(Object.assign({ type: type }, params || {})).toString();
  var res = await fetch(API_BASE + "/movies?" + query, { cache: "no-store" });
  if (!res.ok) throw new Error("API request failed: " + res.status);
  return res.json();
}

async function fetchSignedStreamUrl(meta) {
  var qp = new URLSearchParams();
  if (meta && meta.episodeId) {
    qp.set("episode_id", String(meta.episodeId));
    if (meta.server) qp.set("server", String(meta.server));
  } else if (meta && meta.id) {
    qp.set("id", String(meta.id));
    if (meta.server) qp.set("server", String(meta.server));
  } else {
    throw new Error("Missing stream reference");
  }

  var res = await fetch(API_BASE + "/get-token?" + qp.toString(), {
    method: "GET",
    credentials: "same-origin",
    cache: "no-store",
    headers: { "X-Requested-With": "JJMovies" }
  });
  if (!res.ok) throw new Error("Stream unavailable (" + res.status + ")");
  var data = await res.json();
  if (!data || !data.url) throw new Error("Invalid stream response");
  var resolved = String(data.url).trim();
  if (data.type === "external") {
    return normalizeStreamUrl(resolved);
  }
  return resolved;
}

function isDirectVideoFile(url) {
  if (!url) return false;
  var val = String(url).trim();
  if (/[?&]sig=/i.test(val)) return true;
  if (/\/h\/\d+\/[a-f0-9]+\//i.test(val)) return true;
  if (/pixeldrain\.com\/api\/file\//i.test(val)) return true;
  return /\.(mp4|mkv|webm|m3u8|avi|mov|ts|flv|m4v)(\?.*)?$/i.test(val);
}

function isOpaqueStreamRef(val) {
  var s = String(val || "").trim();
  if (!s) return false;
  if (s === "stream/hd") return true;
  if (/^https?:\/\//i.test(s)) return false;
  if (/^[a-z0-9.-]+\.[a-z]{2,}\//i.test(s)) return false;
  return true;
}

function extractPixeldrainId(rawUrl) {
  var val = String(rawUrl || "").trim();
  if (!val) return "";
  var m = val.match(/pixeldrain\.com\/(?:u|api\/file)\/([A-Za-z0-9_-]+)/i);
  return m ? m[1] : "";
}

function normalizeStreamUrl(url) {
  var raw = String(url || "").trim();
  if (!raw) return "";
  var pid = extractPixeldrainId(raw);
  if (pid) return "https://pixeldrain.com/api/file/" + pid;

  var u = safeURL(raw);
  if (!u || isDirectVideoFile(u)) return u;
  if (u.indexOf("/e/") !== -1) return u;

  var m = u.match(/^(https?:\/\/[^\/]+)\/(?:d|v)\/([A-Za-z0-9_-]+)(\?.*)?$/i);
  if (m) return m[1] + "/e/" + m[2] + (m[3] || "");

  return u.replace(/streamlare\.com\/(v|d)\//i, "streamlare.com/e/");
}

function isVlcCompatibleStream(rawUrl) {
  var raw = String(rawUrl || "").trim();
  if (!raw) return false;
  if (isOpaqueStreamRef(raw)) return true;
  if (extractPixeldrainId(raw)) return true;
  return isDirectVideoFile(normalizeStreamUrl(raw));
}

async function resolvePlayableUrl(rawUrl, meta) {
  var raw = String(rawUrl || "").trim();
  if (!raw) throw new Error("Empty stream link");
  if (isOpaqueStreamRef(raw)) {
    return fetchSignedStreamUrl(meta);
  }
  return normalizeStreamUrl(raw);
}

function launchNativeVlc(playableUrl, title) {
  if (window.__JJ_APP_BLOCKED) return false;
  if (hasNativeVlcBridge() && playableUrl) {
    window.AndroidVlc.playVideo(String(playableUrl), String(title || currentActiveMovieTitle || "JJ Movies"));
    return true;
  }
  return false;
}

function loadHls(cb) {
  if (window.Hls) return cb();
  var s = document.createElement("script");
  s.src = "https://cdnjs.cloudflare.com/ajax/libs/hls.js/1.5.13/hls.min.js";
  s.onload = cb;
  document.head.appendChild(s);
}

// ---------- Fullscreen & Orientation (for Filemoon / Embeds) ----------
function lockLandscape() {
  try {
    var P = window.Capacitor && window.Capacitor.Plugins && window.Capacitor.Plugins.ScreenOrientation;
    if (P) { P.lock({ orientation: "landscape" }); return; }
  } catch (e) {}
  if (screen.orientation && screen.orientation.lock) {
    screen.orientation.lock("landscape").catch(function () {});
  }
}

function unlockOrientation() {
  try {
    var P = window.Capacitor && window.Capacitor.Plugins && window.Capacitor.Plugins.ScreenOrientation;
    if (P) { P.unlock(); return; }
  } catch (e) {}
  if (screen.orientation && screen.orientation.unlock) {
    try { screen.orientation.unlock(); } catch (e) {}
  }
}

function jjFsTarget() {
  return document.getElementById("vlcInAppIframe") || document.getElementById("vlcInAppPlayer") || document.getElementById("jjPlayerStage");
}

function isInFullscreen() {
  return Boolean(document.fullscreenElement || document.webkitFullscreenElement);
}

async function enterTrueFullscreen() {
  var el = jjFsTarget();
  if (!el) return;
  try {
    if (el.requestFullscreen) await el.requestFullscreen();
    else if (el.webkitRequestFullscreen) el.webkitRequestFullscreen();
  } catch (e) {}
}

async function exitTrueFullscreen() {
  try {
    if (document.fullscreenElement && document.exitFullscreen) await document.exitFullscreen();
    else if (document.webkitFullscreenElement && document.webkitExitFullscreen) document.webkitExitFullscreen();
  } catch (e) {}
  var btn = document.getElementById("jjFullscreenBtn");
  if (btn) btn.textContent = "⛶ Fullscreen";
}

function togglePlayerFullscreen() {
  if (isInFullscreen()) exitTrueFullscreen();
  else enterTrueFullscreen();
}

function handleFsChange() {
  var btn = document.getElementById("jjFullscreenBtn");
  if (isInFullscreen()) {
    lockLandscape();
    if (btn) btn.textContent = "✕ Exit";
  } else {
    unlockOrientation();
    if (btn) btn.textContent = "⛶ Fullscreen";
  }
}
document.addEventListener("fullscreenchange", handleFsChange);
document.addEventListener("webkitfullscreenchange", handleFsChange);

// ---------- In-App Web / Embed Player Modal ----------
function ensureInAppPlayerModal() {
  if (document.getElementById("inAppVideoModal")) return;
  var modal = document.createElement("div");
  modal.id = "inAppVideoModal";
  modal.className = "jj-player-modal-overlay";
  modal.style.display = "none";
  modal.innerHTML =
    '<div class="jj-player-modal-box">' +
      '<div class="jj-player-header">' +
        '<div class="jj-player-title-wrap">' +
          '<span class="jj-vlc-badge">▶ JJ PLAYER</span>' +
          '<h3 id="modalMovieTitle" class="jj-player-title">Playing</h3>' +
        '</div>' +
        '<div style="display:flex;align-items:center;gap:6px;flex-shrink:0;">' +
          '<button type="button" id="jjFullscreenBtn" onclick="togglePlayerFullscreen()" style="background:linear-gradient(135deg,#ff2450,#ff6b00);border:none;color:#fff;font-size:11px;font-weight:800;padding:6px 10px;border-radius:6px;cursor:pointer;">⛶ Fullscreen</button>' +
          '<button type="button" class="jj-player-close" onclick="closeInAppPlayer()" aria-label="Close">&times;</button>' +
        '</div>' +
      '</div>' +
      '<div id="serverSwitchContainer" class="jj-server-bar"></div>' +
      '<div id="jjPlayerStage" class="jj-player-stage"></div>' +
    '</div>';
  modal.addEventListener("click", function (e) { if (e.target === modal) closeInAppPlayer(); });
  document.body.appendChild(modal);
}

function openMoviePlayerById(movieId) {
  if (window.__JJ_APP_BLOCKED) return;
  var movie = movies.find(function (item) { return String(item.id) === String(movieId); });
  if (!movie) return;
  openServerSelection(movie.title, movie.stream1, movie.stream2, { id: movie.id });
}

async function openServerSelection(title, s1, s2, meta) {
  if (window.__JJ_APP_BLOCKED) return;
  var cleanTitle = title || "JJ Movies";
  currentActiveMovieTitle = cleanTitle;
  currentActiveResumeKey = computeResumeStorageKey(meta, cleanTitle);

  var servers = [];
  if (s1) servers.push({ name: "⚡ Server 1", url: s1, serverNum: "1" });
  if (s2) servers.push({ name: "🚀 Server 2", url: s2, serverNum: "2" });
  if (!servers.length) return;

  if (hasNativeVlcBridge()) {
    var vlcServer = servers.find(function (srv) { return isVlcCompatibleStream(srv.url); });
    if (vlcServer) {
      try {
        var vlcMeta = Object.assign({}, meta || {}, { server: vlcServer.serverNum });
        var playable = await resolvePlayableUrl(vlcServer.url, vlcMeta);
        currentActiveStreamUrl = playable;
        if (isDirectVideoFile(playable)) {
          launchNativeVlc(playable, cleanTitle);
          return;
        }
      } catch (err) {
        alert("Stream Error: " + err.message);
        return;
      }
    }
  }

  ensureInAppPlayerModal();
  var modal = document.getElementById("inAppVideoModal");
  var titleElem = document.getElementById("modalMovieTitle");
  var serverContainer = document.getElementById("serverSwitchContainer");
  if (!modal) return;

  if (titleElem) titleElem.textContent = cleanTitle;
  modal.style.display = "flex";
  try { history.pushState({ jjPlayerOpen: true }, "", window.location.href); } catch (e) {}

  serverContainer.innerHTML = "";
  servers.forEach(function (srv, idx) {
    var btn = document.createElement("button");
    btn.type = "button";
    btn.className = "jj-server-btn" + (idx === 0 ? " active" : "");
    btn.textContent = srv.name;
    btn.addEventListener("click", function () {
      serverContainer.querySelectorAll(".jj-server-btn").forEach(function (b) { b.classList.remove("active"); });
      btn.classList.add("active");
      playMovieStream(srv.url, cleanTitle, Object.assign({}, meta || {}, { server: srv.serverNum }));
    });
    serverContainer.appendChild(btn);
  });

  playMovieStream(servers[0].url, cleanTitle, Object.assign({}, meta || {}, { server: servers[0].serverNum }));
}

async function playMovieStream(rawUrl, title, meta) {
  var stage = document.getElementById("jjPlayerStage");
  if (!stage) return;
  destroyActiveHlsPlayer();
  stage.innerHTML = '<div style="color:#cbd5e1;padding:30px;text-align:center;font-size:13px;">⚡ Loading stream...</div>';

  var url = "";
  try {
    url = await resolvePlayableUrl(rawUrl, meta);
  } catch (err) {
    stage.innerHTML = '<div style="color:#f87171;padding:20px;text-align:center;font-size:13px;">Stream Error: ' + escapeHTML(err.message) + '</div>';
    return;
  }

  currentActiveStreamUrl = url;
  stage.innerHTML = "";

  if (hasNativeVlcBridge() && isDirectVideoFile(url)) {
    closeInAppPlayer();
    launchNativeVlc(url, title || currentActiveMovieTitle);
    return;
  }

  if (isDirectVideoFile(url)) {
    var video = document.createElement("video");
    video.id = "vlcInAppPlayer";
    video.controls = true;
    video.autoplay = true;
    video.playsInline = true;
    video.setAttribute("controlsList", "nodownload");
    video.style.cssText = "width:100%;height:100%;background:#000;object-fit:contain;";

    video.addEventListener("timeupdate", function () {
      if (Math.floor(video.currentTime) % 4 === 0) saveVideoResumeTime(video, currentActiveResumeKey);
    });

    if (/\.m3u8(\?.*)?$/i.test(url)) {
      loadHls(function () {
        if (window.Hls && Hls.isSupported()) {
          var h = new Hls({ maxBufferLength: 20, maxMaxBufferLength: 30 });
          jjActiveHls = h;
          h.loadSource(url);
          h.attachMedia(video);
          h.on(Hls.Events.MANIFEST_PARSED, function () {
            var saved = getSavedVideoResumeTime(currentActiveResumeKey);
            if (saved > 3) try { video.currentTime = saved; } catch (e) {}
            video.play().catch(function () {});
          });
        } else {
          video.src = url;
        }
      });
    } else {
      video.src = url;
    }

    stage.appendChild(video);
    video.play().catch(function () {});
  } else {
    var iframe = document.createElement("iframe");
    iframe.id = "vlcInAppIframe";
    iframe.src = url;
    iframe.allowFullscreen = true;
    iframe.setAttribute("webkitallowfullscreen", "true");
    iframe.setAttribute("mozallowfullscreen", "true");
    iframe.setAttribute("referrerpolicy", "no-referrer");
    iframe.setAttribute("allow", "autoplay; fullscreen; picture-in-picture; encrypted-media; screen-wake-lock");
    iframe.style.cssText = "width:100%;height:100%;border:0;";
    stage.appendChild(iframe);
  }
}

function closeInAppPlayer(fromPopState) {
  var vid = document.getElementById("vlcInAppPlayer");
  if (vid) {
    saveVideoResumeTime(vid, currentActiveResumeKey);
    try { vid.pause(); vid.src = ""; } catch (e) {}
  }
  destroyActiveHlsPlayer();
  exitTrueFullscreen();
  var modal = document.getElementById("inAppVideoModal");
  var stage = document.getElementById("jjPlayerStage");
  if (stage) stage.innerHTML = "";
  if (modal) modal.style.display = "none";
  if (!fromPopState && history.state && history.state.jjPlayerOpen) {
    try { history.back(); } catch (e) {}
  }
}

window.openMoviePlayerById = openMoviePlayerById;
window.openServerSelection = openServerSelection;
window.closeInAppPlayer = closeInAppPlayer;
window.togglePlayerFullscreen = togglePlayerFullscreen;

// ---------- Inject Minimal Player Modal Styles ----------
(function injectPlayerStyles() {
  if (document.getElementById("jjPlayerStyles")) return;
  var st = document.createElement("style");
  st.id = "jjPlayerStyles";
  st.textContent =
    ".jj-watch-online-hero-wrap{margin:14px 0 12px;padding:12px 14px;background:linear-gradient(135deg,rgba(255,36,80,.16),rgba(255,107,0,.14));border:1.5px solid rgba(255,65,102,.55);border-radius:14px;}" +
    ".btn-big-watch-online{width:100%;padding:14px 18px;background:linear-gradient(135deg,#ff2450,#ff6b00);color:#fff!important;border:none;border-radius:10px;font-size:15px;font-weight:900;text-transform:uppercase;display:flex;align-items:center;justify-content:center;gap:10px;cursor:pointer;}" +
    ".jj-watch-subtext{text-align:center;font-size:11px;color:#cbd5e1;margin-top:7px;font-weight:600;}" +
    ".jj-player-modal-overlay{position:fixed;inset:0;background:rgba(4,8,16,.98);z-index:10000;justify-content:center;align-items:center;padding:12px;}" +
    ".jj-player-modal-box{width:100%;max-width:920px;background:#0d1526;border:1px solid rgba(255,36,80,.3);border-radius:14px;padding:14px;display:flex;flex-direction:column;}" +
    ".jj-player-header{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-bottom:10px;}" +
    ".jj-player-title-wrap{display:flex;align-items:center;gap:8px;min-width:0;flex:1;}" +
    ".jj-vlc-badge{background:#ff6b00;color:#fff;font-size:9px;font-weight:800;padding:3px 6px;border-radius:4px;}" +
    ".jj-player-title{color:#f8fafc;font-size:15px;font-weight:700;margin:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}" +
    ".jj-player-close{background:rgba(255,255,255,.12);border:none;color:#fff;font-size:22px;width:32px;height:32px;border-radius:8px;cursor:pointer;}" +
    ".jj-server-bar{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:10px;}" +
    ".jj-server-btn{background:#162238;border:1px solid rgba(255,255,255,.14);color:#cbd5e1;font-size:11px;font-weight:700;padding:6px 14px;border-radius:6px;cursor:pointer;}" +
    ".jj-server-btn.active{background:#ff2450;border-color:#ff2450;color:#fff;}" +
    ".jj-player-stage{width:100%;aspect-ratio:16/9;background:#000;border-radius:8px;overflow:hidden;position:relative;}" +
    ".jj-episodes-wrap{margin:14px 0 12px;padding:12px;background:#0d1526;border:1.5px solid rgba(255,65,102,.45);border-radius:14px;}" +
    ".jj-episodes-head{color:#fff;font-weight:800;font-size:14px;margin-bottom:10px;}" +
    ".jj-season-tabs{display:flex;gap:6px;overflow-x:auto;margin-bottom:10px;}" +
    ".jj-season-btn{flex-shrink:0;background:#162238;border:1px solid rgba(255,255,255,.14);color:#cbd5e1;font-size:11px;font-weight:700;padding:6px 14px;border-radius:6px;cursor:pointer;}" +
    ".jj-season-btn.active{background:#ff2450;border-color:#ff2450;color:#fff;}" +
    ".jj-ep-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(130px,1fr));gap:8px;}" +
    ".jj-ep-btn{display:flex;flex-direction:column;align-items:flex-start;gap:2px;background:linear-gradient(135deg,#ff2450,#ff6b00);color:#fff;border:none;border-radius:9px;padding:10px 12px;cursor:pointer;}" +
    ".jj-ep-btn.disabled{background:#1a2536;color:#64748b;cursor:not-allowed;}" +
    ".jj-ep-num{font-size:12px;font-weight:800;}" +
    ".jj-ep-sub{font-size:10px;opacity:.9;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;}";
  document.head.appendChild(st);
})();

// ---------- Movies Data & Rendering ----------
function applyMoviesData(data) {
  movies = (Array.isArray(data) ? data : []).map(function (item) {
    return {
      id: item.id,
      title: item.title || "Untitled",
      year: item.release_year || "",
      runtime: item.runtime || "",
      category: item.category || "",
      type: String(item.content_type || "movie").toLowerCase() === "series" ? "series" : "movie",
      poster: item.poster_url || "",
      description: item.description || "",
      pinned: item.is_pinned === true,
      pinLabel: String(item.pin_label || "").trim(),
      trailer: safeURL(item.trailer_url || ""),
      stream1: String(item.stream_url_1 || "").trim(),
      stream2: String(item.stream_url_2 || "").trim(),
      audioBadge: String(item.audio_badge || "").trim(),
      screenshots: parseScreenshotsList(item.screenshots || item.screenshots_text || ""),
      createdAt: item.created_at || ""
    };
  });

  renderShowcaseCarousel();
  renderPinnedShelf();
  renderRecentUpdatesShelf();
  renderMovies();

  var qid = new URLSearchParams(window.location.search).get("movie");
  if (qid) showMovieDetails(qid);

  loadMessages();
}
window.applyMoviesData = applyMoviesData;

function loadMovies() {
  if (movieCount) movieCount.textContent = "Loading...";
  fetchFromApi("movies")
    .then(function (data) {
      try { localStorage.setItem(MOVIES_CACHE_KEY, JSON.stringify(data)); } catch (e) {}
      hideOfflineBar();
      applyMoviesData(data);
    })
    .catch(function () {
      try {
        var cached = JSON.parse(localStorage.getItem(MOVIES_CACHE_KEY) || "null");
        if (Array.isArray(cached) && cached.length) {
          applyMoviesData(cached);
          showOfflineBar();
          return;
        }
      } catch (e) {}
      if (movieCount) movieCount.textContent = "Unable to load";
      showOfflineBar();
    });
}

function renderShowcaseCarousel() {
  var bannerContainer = document.getElementById("bannerCarousel");
  if (!bannerContainer) return;
  var pinnedList = movies.filter(function (m) { return m.pinned === true; });
  var showpiece = pinnedList.length > 0 ? pinnedList : movies.slice(0, 3);
  if (!showpiece.length) return;

  bannerContainer.innerHTML = showpiece.map(function (movie, index) {
    var tagBadge = getMoviePinLabel(movie) || (isSeries(movie) ? "SERIES" : "FEATURED");
    var posterSrc = getAdaptivePosterUrl(movie.poster);
    var hasStream = !isSeries(movie) && Boolean(movie.stream1 || movie.stream2);
    return (
      '<div class="banner-slide ' + (index === 0 ? "active" : "") + '">' +
        '<div class="banner-backdrop">' +
          '<img src="' + escapeHTML(posterSrc) + '" alt="' + escapeHTML(movie.title) + '" class="banner-bg-img">' +
          '<div class="banner-vignette"></div>' +
        '</div>' +
        '<div class="banner-overlay-content">' +
          '<div class="banner-badge-group">' +
            '<span class="banner-badge-tag crimson">' + escapeHTML(tagBadge) + '</span>' +
            '<span class="banner-badge-tag">' + escapeHTML(movie.year || "2026") + '</span>' +
            (movie.runtime ? '<span class="banner-badge-tag">' + escapeHTML(movie.runtime) + '</span>' : '') +
          '</div>' +
          '<h1 class="banner-title">' + escapeHTML(movie.title) + '</h1>' +
          '<p class="banner-desc">' + escapeHTML(movie.description || "Stream in HD or grab quality prints on JJ Movies.") + '</p>' +
          '<div class="banner-action-row">' +
            (hasStream
              ? '<button type="button" onclick="openMoviePlayerById(\'' + escapeHTML(movie.id) + '\')" class="btn-banner-primary">▶ Watch Now</button>'
              : '<button type="button" onclick="showMovieDetails(\'' + escapeHTML(movie.id) + '\')" class="btn-banner-primary">⚡ View Details</button>') +
            '<button type="button" onclick="showMovieDetails(\'' + escapeHTML(movie.id) + '\')" class="btn-banner-secondary">ⓘ Details</button>' +
          '</div>' +
        '</div>' +
      '</div>'
    );
  }).join("");

  if (carouselInterval) clearInterval(carouselInterval);
  var currentSlide = 0;
  carouselInterval = setInterval(function () {
    var slides = bannerContainer.querySelectorAll(".banner-slide");
    if (slides.length <= 1) return;
    slides[currentSlide].classList.remove("active");
    currentSlide = (currentSlide + 1) % slides.length;
    slides[currentSlide].classList.add("active");
  }, 5500);
}

// ---------- Clean Button-Free Poster Card ----------
function createMovieCard(movie) {
  var card = document.createElement("article");
  card.className = "movie-card";
  card.addEventListener("click", function () { showMovieDetails(movie.id); });

  var wrapper = document.createElement("div");
  wrapper.className = "card-poster-wrapper";

  var badgeLeft = document.createElement("div");
  badgeLeft.className = "card-badge-top-left";
  badgeLeft.textContent = getMoviePinLabel(movie) || movie.category || (isSeries(movie) ? "SERIES" : "MOVIE");

  var badgeRight = document.createElement("div");
  badgeRight.className = "card-badge-top-right";
  badgeRight.textContent = movie.year || "2026";

  wrapper.appendChild(badgeLeft);
  wrapper.appendChild(badgeRight);

  var image = document.createElement("img");
  image.className = "poster";
  image.alt = movie.title;
  image.loading = "lazy";
  image.decoding = "async";
  image.onerror = function () { handleMissingPoster(image, movie.title); };
  var adaptiveSrc = getAdaptivePosterUrl(movie.poster);
  if (adaptiveSrc) image.src = adaptiveSrc;
  else handleMissingPoster(image, movie.title);

  wrapper.appendChild(image);
  card.appendChild(wrapper);

  var info = document.createElement("div");
  info.className = "movie-info";

  var title = document.createElement("h3");
  title.textContent = movie.title;

  var metaParts = [];
  if (movie.runtime) metaParts.push(movie.runtime);
  if (movie.category) metaParts.push(movie.category);

  var meta = document.createElement("div");
  meta.className = "movie-meta";
  meta.textContent = metaParts.length ? metaParts.join(" • ") : (movie.year || "HD");

  info.appendChild(title);
  info.appendChild(meta);
  card.appendChild(info);

  return card;
}

function renderPinnedShelf() {
  var sec = document.getElementById("jjPinnedSection");
  var row = document.getElementById("jjPinnedRow");
  var cnt = document.getElementById("jjPinnedCount");
  if (!sec || !row) return;
  var pinned = movies.filter(function (m) { return m.pinned === true; });
  if (!pinned.length) { sec.style.display = "none"; return; }
  sec.style.display = "block";
  if (cnt) cnt.textContent = pinned.length + (pinned.length === 1 ? " title" : " titles");
  row.innerHTML = "";
  pinned.forEach(function (m) { row.appendChild(createMovieCard(m)); });
}

function renderRecentUpdatesShelf() {
  var sec = document.getElementById("jjRecentUpdatesSection");
  var row = document.getElementById("jjRecentUpdatesRow");
  var cnt = document.getElementById("jjRecentCount");
  if (!sec || !row) return;
  var recent = movies.slice(0, 12);
  if (!recent.length) { sec.style.display = "none"; return; }
  sec.style.display = "block";
  if (cnt) cnt.textContent = "Latest " + recent.length;
  row.innerHTML = "";
  recent.forEach(function (m) { row.appendChild(createMovieCard(m)); });
}

function matchesFilters(movie) {
  var selectedCategory = genreFilter ? genreFilter.value.toLowerCase().trim() : "all";
  var movieCategory = (movie.category || "").toLowerCase().trim();
  var matchesCategory = selectedCategory === "all" || movieCategory === selectedCategory;
  var matchesText = true;
  if (inlineSearch) {
    matchesText = (movie.title || "").toLowerCase().includes(inlineSearch) ||
      (movie.description || "").toLowerCase().includes(inlineSearch) ||
      (movie.category || "").toLowerCase().includes(inlineSearch);
  }
  return matchesCategory && matchesText;
}

function renderMovies() {
  if (!movieGrid) return;
  var filtered = movies.filter(matchesFilters);
  movieGrid.innerHTML = "";
  filtered.forEach(function (movie) { movieGrid.appendChild(createMovieCard(movie)); });
  if (movieCount) movieCount.textContent = filtered.length + (filtered.length === 1 ? " title" : " titles");
  if (emptyMessage) emptyMessage.hidden = filtered.length !== 0;
}
window.renderMovies = renderMovies;

function handleLiveSearch() {
  var search = searchInput ? searchInput.value.trim().toLowerCase() : "";
  var resultsSection = document.getElementById("searchResultsSection");
  var searchGrid = document.getElementById("searchGrid");
  var mainWrapper = document.getElementById("mainContentWrapper");
  var clearBtn = document.getElementById("clearSearchBtn");
  var countEl = document.getElementById("searchResultCount");
  var titleEl = document.getElementById("searchResultsTitle");

  if (clearBtn) clearBtn.style.display = search ? "block" : "none";
  if (!search) {
    if (resultsSection) resultsSection.style.display = "none";
    if (mainWrapper) mainWrapper.style.display = "block";
    return;
  }

  if (mainWrapper) mainWrapper.style.display = "none";
  if (resultsSection) resultsSection.style.display = "block";

  var matches = movies.filter(function (m) {
    return (m.title || "").toLowerCase().includes(search) ||
      (m.description || "").toLowerCase().includes(search) ||
      (m.category || "").toLowerCase().includes(search);
  });

  if (searchGrid) {
    searchGrid.innerHTML = "";
    matches.forEach(function (m) { searchGrid.appendChild(createMovieCard(m)); });
    if (!matches.length) searchGrid.innerHTML = '<p class="empty-message" style="grid-column:1/-1;">No movies found.</p>';
  }
  if (countEl) countEl.textContent = matches.length + " found";
  if (titleEl) titleEl.textContent = 'Results for "' + search + '"';
}

function clearLiveSearch() {
  if (searchInput) {
    searchInput.value = "";
    handleLiveSearch();
    searchInput.focus();
  }
}
window.clearLiveSearch = clearLiveSearch;

// ---------- Series Episodes ----------
async function loadEpisodes(movie) {
  var box = document.getElementById("modalEpisodesContainer");
  if (!box) return;
  try {
    var eps = await fetchFromApi("episodes", { movie_id: movie.id });
    if (!Array.isArray(eps) || !eps.length) {
      box.innerHTML = '<div class="jj-coming-soon-box"><div class="jj-coming-soon-title">⏳ Coming Soon</div><div class="jj-coming-soon-sub">Episodes will be added shortly.</div></div>';
      return;
    }
    var seasons = [];
    eps.forEach(function (e) {
      var n = Number(e.season_number) || 1;
      if (seasons.indexOf(n) === -1) seasons.push(n);
    });
    seasons.sort(function (a, b) { return a - b; });
    var activeSeason = seasons[0];

    function draw() {
      var tabs = '<div class="jj-season-tabs">' + seasons.map(function (n) {
        return '<button type="button" class="jj-season-btn' + (n === activeSeason ? " active" : "") + '" data-season="' + n + '">Season ' + n + '</button>';
      }).join("") + '</div>';
      var list = eps.filter(function (e) { return (Number(e.season_number) || 1) === activeSeason; });
      var grid = list.map(function (e) {
        var playable = Boolean(e.stream_url_1 || e.stream_url_2);
        return '<button type="button" class="jj-ep-btn' + (playable ? "" : " disabled") + '" data-ep="' + escapeHTML(e.id) + '"' + (playable ? "" : " disabled") + '>' +
          '<span class="jj-ep-num">▶ Episode ' + escapeHTML(e.episode_number) + '</span>' +
          (e.title ? '<span class="jj-ep-sub">' + escapeHTML(e.title) + '</span>' : '') +
        '</button>';
      }).join("");
      box.innerHTML = tabs + '<div class="jj-ep-grid">' + grid + '</div>';

      box.querySelectorAll(".jj-season-btn").forEach(function (b) {
        b.addEventListener("click", function () { activeSeason = Number(b.getAttribute("data-season")); draw(); });
      });
      box.querySelectorAll(".jj-ep-btn:not(.disabled)").forEach(function (b) {
        b.addEventListener("click", function () {
          var ep = eps.find(function (x) { return String(x.id) === b.getAttribute("data-ep"); });
          if (!ep) return;
          var label = movie.title + " • S" + (Number(ep.season_number) || 1) + " • Episode " + ep.episode_number;
          openServerSelection(label, ep.stream_url_1, ep.stream_url_2, { id: movie.id, episodeId: ep.id });
        });
      });
    }
    draw();
  } catch (err) {
    box.innerHTML = '<p style="color:#ef4444;font-size:12px;text-align:center;">Unable to load episodes.</p>';
  }
}

// ---------- Details Modal (Watch Now + Telegram Links OR Coming Soon + Optional Screenshots) ----------
async function showMovieDetails(movieId) {
  if (window.__JJ_APP_BLOCKED) return;
  var movie = movies.find(function (item) { return String(item.id) === String(movieId); });
  if (!movie) return;

  var modalPosterSrc = getAdaptivePosterUrl(movie.poster);
  var trailerLink = movie.trailer || ("https://www.youtube.com/results?search_query=" + encodeURIComponent(movie.title + " trailer"));
  var seriesMode = isSeries(movie);
  var hasStream = Boolean(movie.stream1 || movie.stream2);
  var isB2 = isOpaqueStreamRef(movie.stream1) || isOpaqueStreamRef(movie.stream2);
  var watchSubText = (isB2 && movie.audioBadge)
    ? ("⚡ Instant HD • " + escapeHTML(movie.audioBadge))
    : "⚡ Instant HD Streaming";

  var screenshotsHTML = "";
  if (movie.screenshots && movie.screenshots.length) {
    screenshotsHTML =
      '<div class="jj-screenshots-wrap">' +
        '<h3 class="jj-screenshots-title">Screenshots</h3>' +
        '<div class="jj-screenshots-stack">' +
          movie.screenshots.map(function (src) {
            return '<img class="jj-screenshot-img" src="' + escapeHTML(src) + '" alt="Screenshot" loading="lazy">';
          }).join("") +
        '</div>' +
      '</div>';
  }

  var watchBlockHTML = (!seriesMode && hasStream)
    ? '<div class="jj-watch-online-hero-wrap">' +
        '<button type="button" onclick="openMoviePlayerById(\'' + escapeHTML(movie.id) + '\')" class="btn-big-watch-online"><span>▶</span> WATCH NOW</button>' +
        '<div class="jj-watch-subtext">' + watchSubText + '</div>' +
      '</div>'
    : "";

  var episodesHTML = seriesMode
    ? '<div class="jj-episodes-wrap"><div class="jj-episodes-head">▶ EPISODES</div><div id="modalEpisodesContainer"><p style="color:#94a3b8;font-size:12px;">Loading episodes...</p></div></div>'
    : "";

  modalDetails.innerHTML =
    '<div class="movie-header-flex">' +
      '<img id="modalPosterImg" class="modal-mini-poster" src="' + escapeHTML(modalPosterSrc) + '" alt="' + escapeHTML(movie.title) + '">' +
      '<div class="movie-header-info">' +
        '<h2>' + escapeHTML(movie.title) + '</h2>' +
        '<div class="movie-meta-chips">' +
          '<span>' + escapeHTML(movie.year || "2026") + '</span>' +
          (movie.runtime ? '<span>• ' + escapeHTML(movie.runtime) + '</span>' : '') +
          (movie.category ? '<span class="genre-badge">• ' + escapeHTML(movie.category) + '</span>' : '') +
        '</div>' +
        '<p class="movie-desc-text">' + escapeHTML(movie.description || "No description available.") + '</p>' +
        '<a href="' + escapeHTML(trailerLink) + '" target="_blank" rel="noopener noreferrer" class="btn-modal-trailer">▶ Trailer</a>' +
      '</div>' +
    '</div>' +
    watchBlockHTML +
    episodesHTML +
    '<div id="modalDownloadsSection">' +
      '<div class="prints-header-bar"><span>Telegram Downloads</span><span class="status-dot-active">● @' + escapeHTML(TELEGRAM_BOT_USERNAME) + '</span></div>' +
      '<div id="modalVersionContainer"><p style="color:#64748b;font-size:12px;text-align:center;padding:12px 0;">Checking availability...</p></div>' +
    '</div>' +
    screenshotsHTML +
    '<div class="modal-footer-sharing">' +
      '<span>Share:</span>' +
      '<a id="btnShareModalWhatsApp" href="#" class="btn-whatsapp-share" target="_blank" rel="noopener noreferrer">💚 WhatsApp</a>' +
    '</div>';

  var modalImg = document.getElementById("modalPosterImg");
  if (modalImg) {
    modalImg.onerror = function () { handleMissingPoster(modalImg, movie.title); };
    if (!modalPosterSrc) handleMissingPoster(modalImg, movie.title);
  }

  var wasHidden = movieModal.hidden;
  movieModal.hidden = false;
  if (wasHidden) {
    try { history.pushState({ jjModalOpen: true }, "", window.location.href); } catch (e) {}
  }

  var shareAnchor = document.getElementById("btnShareModalWhatsApp");
  if (shareAnchor) {
    var shareUrl = window.location.origin + window.location.pathname + "?movie=" + encodeURIComponent(movie.id);
    shareAnchor.href = "https://api.whatsapp.com/send?text=" + encodeURIComponent("🍿 Watch " + movie.title + " on JJ Movies: " + shareUrl);
  }

  if (seriesMode) loadEpisodes(movie);

  try {
    var versions = await fetchFromApi("versions", { movie_id: movieId });
    var container = document.getElementById("modalVersionContainer");
    var dlSection = document.getElementById("modalDownloadsSection");
    if (!container) return;

    var hasVersions = Array.isArray(versions) && versions.length > 0;

    if (!hasVersions && !hasStream && !seriesMode) {
      if (dlSection) {
        dlSection.innerHTML =
          '<div class="jj-coming-soon-box">' +
            '<div class="jj-coming-soon-title">⏳ Coming Soon</div>' +
            '<div class="jj-coming-soon-sub">Stream & download links will be updated soon.</div>' +
          '</div>';
      }
      return;
    }

    if (!hasVersions) {
      if (dlSection) dlSection.style.display = "none";
      return;
    }

    container.innerHTML = '<div class="version-list-grid">' + versions.map(function (v) {
      var botURL = v.bot_url ? safeURL(v.bot_url) : buildTelegramBotStartUrl(v.id);
      return (
        '<div class="version-tile">' +
          '<div class="version-tile-info">' +
            '<span class="version-quality-title">💾 ' + escapeHTML(v.quality || "HD") + '</span>' +
            '<span class="version-audio-sub">Audio: ' + escapeHTML(v.audio_language || "Telugu") + '</span>' +
          '</div>' +
          '<a class="btn-tele-bot" href="' + escapeHTML(botURL) + '" target="_blank" rel="noopener noreferrer">⚡ Get Files</a>' +
        '</div>'
      );
    }).join("") + '</div>';
  } catch (err) {
    var errContainer = document.getElementById("modalVersionContainer");
    if (errContainer) errContainer.innerHTML = '<p style="color:#ef4444;font-size:12px;text-align:center;">Failed to load links.</p>';
  }
}
window.showMovieDetails = showMovieDetails;

// ---------- Startup Important Message Popup ([WEB] / [APP] / [ALL]) ----------
function extractNoticeButton(rawMsg) {
  var text = String(rawMsg || "");
  var match = text.match(/\n?\|\|BTN:\s*([^|\n]+?)\s*\|\s*(https?:\/\/\S+)\s*$/i);
  if (!match) return { cleanMessage: text.trim(), btnLabel: "", btnUrl: "" };
  var cleanUrl = safeURL(match[2].trim());
  return {
    cleanMessage: text.replace(match[0], "").trim(),
    btnLabel: String(match[1] || "").trim(),
    btnUrl: /^https?:\/\//i.test(cleanUrl) ? cleanUrl : ""
  };
}

function pickTargetedImportantMessage(messagesList) {
  if (!Array.isArray(messagesList) || !messagesList.length) return null;
  var inApp = isRunningInsideApk();

  function stripTag(t) {
    return String(t || "").replace(/^\s*\[(WEB|APP|ALL|NOTICE)\]\s*/i, "").trim();
  }

  var targeted = messagesList.find(function (m) {
    var rawTitle = String(m.title || "").trim();
    return inApp ? /^\s*\[APP\]/i.test(rawTitle) : /^\s*\[WEB\]/i.test(rawTitle);
  });

  var chosen = targeted || messagesList.find(function (m) {
    return !/^\s*\[(WEB|APP|NOTICE|TV)\]/i.test(String(m.title || "").trim());
  });

  if (!chosen) return null;
  return Object.assign({}, chosen, {
    title: stripTag(chosen.title) || "JJ Movies Update",
    isAppNotice: inApp
  });
}

function renderStartupNoticeModal(msgItem) {
  if (window.__JJ_APP_BLOCKED || isTvAppMode()) return;
  if (!msgItem || !msgItem.title) return;

  var inApp = Boolean(msgItem.isAppNotice);
  var hideKey = "jj_imp_hide_" + (inApp ? "app_" : "web_") + String(msgItem.id || "");
  try {
    var hiddenUntil = Number(localStorage.getItem(hideKey) || 0);
    if (hiddenUntil && Date.now() < hiddenUntil) return;
  } catch (e) {}

  if (document.getElementById("jjStartupNoticeModal")) return;

  if (!document.getElementById("jjNoticeModalStyles")) {
    var st = document.createElement("style");
    st.id = "jjNoticeModalStyles";
    st.textContent =
      ".jj-notice-backdrop{position:fixed;inset:0;background:rgba(4,8,16,.65);backdrop-filter:blur(5px);-webkit-backdrop-filter:blur(5px);z-index:100001;display:flex;align-items:center;justify-content:center;padding:16px;}" +
      ".jj-notice-card{width:100%;max-width:400px;background:#111318;border:1px solid rgba(255,36,80,.35);border-radius:18px;padding:20px;color:#f8fafc;box-shadow:0 24px 60px rgba(0,0,0,.9);}" +
      ".jj-notice-top{display:flex;align-items:center;justify-content:space-between;margin-bottom:12px;}" +
      ".jj-notice-badge{background:#ff2450;color:#fff;font-size:10px;font-weight:900;letter-spacing:1px;padding:4px 10px;border-radius:999px;}" +
      ".jj-notice-x{background:rgba(255,255,255,.1);border:none;color:#cbd5e1;width:30px;height:30px;border-radius:8px;cursor:pointer;font-size:18px;}" +
      ".jj-notice-title{margin:0 0 8px;font-size:19px;font-weight:800;color:#fff;}" +
      ".jj-notice-body{margin:0 0 14px;font-size:13px;line-height:1.55;color:#cbd5e1;white-space:pre-line;}" +
      ".jj-notice-action{display:flex;align-items:center;justify-content:space-between;padding:12px 14px;background:linear-gradient(135deg,rgba(255,36,80,.2),rgba(255,107,0,.15));border:1px solid rgba(255,36,80,.5);border-radius:12px;text-decoration:none;color:#fff;font-weight:800;font-size:14px;margin-bottom:12px;}" +
      ".jj-notice-foot{display:flex;align-items:center;justify-content:space-between;background:rgba(255,255,255,.04);border-radius:10px;padding:10px 14px;}" +
      ".jj-notice-dismiss{background:none;border:none;color:#e2e8f0;font-weight:700;font-size:13px;cursor:pointer;padding:0;}";
    document.head.appendChild(st);
  }

  var parsedMsg = extractNoticeButton(msgItem.message);
  var fallbackUrl = msgItem.link_url ? safeURL(msgItem.link_url) : "";
  var finalBtnUrl = parsedMsg.btnUrl || (/^https?:\/\//i.test(fallbackUrl) ? fallbackUrl : "");
  var finalBtnLabel = parsedMsg.btnLabel || "Open Link";

  var actionHTML = finalBtnUrl
    ? '<a class="jj-notice-action" href="' + escapeHTML(finalBtnUrl) + '" target="_blank" rel="noopener noreferrer">' +
        '<span>' + escapeHTML(finalBtnLabel) + '</span><span>→</span>' +
      '</a>'
    : "";

  var wrap = document.createElement("div");
  wrap.id = "jjStartupNoticeModal";
  wrap.className = "jj-notice-backdrop";
  wrap.innerHTML =
    '<div class="jj-notice-card">' +
      '<div class="jj-notice-top">' +
        '<span class="jj-notice-badge">📢 IMPORTANT MESSAGE</span>' +
        '<button type="button" class="jj-notice-x" id="jjNoticeCloseX">&times;</button>' +
      '</div>' +
      '<h3 class="jj-notice-title">' + escapeHTML(msgItem.title) + '</h3>' +
      (parsedMsg.cleanMessage ? '<p class="jj-notice-body">' + escapeHTML(parsedMsg.cleanMessage) + '</p>' : '') +
      actionHTML +
      '<div class="jj-notice-foot">' +
        '<button type="button" class="jj-notice-dismiss" id="jjNoticeDismissBtn">Dismiss</button>' +
        '<span style="font-size:11px;color:#64748b;">hide for 7d</span>' +
      '</div>' +
    '</div>';

  function closeNotice(hide7d) {
    if (hide7d) {
      try { localStorage.setItem(hideKey, String(Date.now() + 7 * 24 * 3600 * 1000)); } catch (e) {}
    }
    if (wrap && wrap.parentNode) wrap.remove();
  }

  document.body.appendChild(wrap);
  document.getElementById("jjNoticeCloseX").addEventListener("click", function () { closeNotice(false); });
  document.getElementById("jjNoticeDismissBtn").addEventListener("click", function () { closeNotice(true); });
  wrap.addEventListener("click", function (e) { if (e.target === wrap) closeNotice(false); });
}
window.renderStartupNoticeModal = renderStartupNoticeModal;

// ---------- Separate Notices Bar ([NOTICE]) vs Important Messages Popup ----------
function loadMessages() {
  var bar = document.getElementById("jjTopMarqueeBar");
  var track = document.getElementById("jjTopMarqueeTrack");
  var closeBtn = document.getElementById("jjTopMarqueeClose");

  if (closeBtn && !closeBtn.dataset.bound) {
    closeBtn.dataset.bound = "1";
    closeBtn.addEventListener("click", function () {
      if (bar) bar.style.display = "none";
    });
  }

  fetchFromApi("messages")
    .then(function (data) {
      var published = (Array.isArray(data) ? data : []).filter(function (m) {
        return m && m.is_published !== false && !/^\s*\[TV\]/i.test(String(m.title || ""));
      });

      var importantList = published.filter(function (m) {
        return !/^\s*\[NOTICE\]/i.test(String(m.title || ""));
      });
      var popupItem = pickTargetedImportantMessage(importantList);
      if (popupItem && !window.__JJ_APP_BLOCKED) {
        renderStartupNoticeModal(popupItem);
      }

      var noticeList = published.filter(function (m) {
        return /^\s*\[NOTICE\]/i.test(String(m.title || ""));
      });

      if (!bar || !track || !noticeList.length) {
        if (bar) bar.style.display = "none";
        return;
      }

      track.innerHTML = noticeList.map(function (m) {
        var cleanTitle = String(m.title || "").replace(/^\s*\[NOTICE\]\s*/i, "").trim();
        var parsed = extractNoticeButton(m.message);
        var linkHref = parsed.btnUrl || (m.link_url ? safeURL(m.link_url) : "");
        var linkText = parsed.btnLabel || "Open ↗";

        return (
          '<span class="jj-marquee-item">' +
            '<span>📌 <strong>' + escapeHTML(cleanTitle) + '</strong>' +
            (parsed.cleanMessage ? ': ' + escapeHTML(parsed.cleanMessage) : '') + '</span>' +
            (linkHref
              ? '<a class="jj-marquee-item-link" href="' + escapeHTML(linkHref) + '" target="_blank" rel="noopener noreferrer">' + escapeHTML(linkText) + '</a>'
              : '') +
          '</span>'
        );
      }).join("");

      bar.style.display = "flex";
    })
    .catch(function () {});
}

// ---------- Settings Sync ----------
async function initSettings() {
  try {
    var settingsData = await fetchFromApi("settings");
    applyAppDownloadUrlFromSettings(settingsData);
    applyAppControlFromSettings(settingsData);
  } catch (err) {}
}

function closeMovieModal() {
  if (movieModal && !movieModal.hidden) {
    movieModal.hidden = true;
    if (history.state && history.state.jjModalOpen) {
      try { history.back(); } catch (e) {}
    }
  }
}

// ---------- Hide APK Download Buttons Inside Android App ----------
if (isRunningInsideApk()) {
  var st = document.createElement("style");
  st.textContent = '.jj-apk-btn, .nav-download-app, .footer-app-link, a[href*="jj-movies.apk"]:not(.jj-strict-update-btn), a[href*="jj-movies-tv.apk"]:not(.jj-strict-update-btn) { display: none !important; }';
  document.head.appendChild(st);
}

// ---------- Events & Offline ----------
if (searchInput) searchInput.addEventListener("input", handleLiveSearch);
if (genreFilter) genreFilter.addEventListener("change", renderMovies);
var closeModalBtn = document.getElementById("closeModal");
if (closeModalBtn) closeModalBtn.addEventListener("click", closeMovieModal);
if (movieModal) movieModal.addEventListener("click", function (e) { if (e.target === movieModal) closeMovieModal(); });

document.addEventListener("keydown", function (event) {
  if (event.key === "Escape") {
    if (window.__JJ_APP_BLOCKED) return;
    var noticeModal = document.getElementById("jjStartupNoticeModal");
    if (noticeModal) noticeModal.remove();
    closeInAppPlayer();
    closeMovieModal();
  }
});

window.addEventListener("popstate", function () {
  var noticeModal = document.getElementById("jjStartupNoticeModal");
  if (noticeModal) { noticeModal.remove(); return; }
  var vModal = document.getElementById("inAppVideoModal");
  if (vModal && vModal.style.display === "flex") {
    if (isInFullscreen()) {
      exitTrueFullscreen();
      try { history.pushState({ jjPlayerOpen: true }, "", window.location.href); } catch (e) {}
      return;
    }
    closeInAppPlayer(true);
    return;
  }
  if (movieModal && !movieModal.hidden) movieModal.hidden = true;
});

function showOfflineBar() {
  var bar = document.getElementById("jjOfflineBar");
  if (!bar) {
    bar = document.createElement("div");
    bar.id = "jjOfflineBar";
    bar.style.cssText = "position:fixed;left:12px;right:12px;bottom:70px;z-index:99999;background:#ff2450;color:#fff;font-size:12px;font-weight:700;text-align:center;padding:10px 14px;border-radius:10px;";
    bar.textContent = "📡 No internet connection.";
    document.body.appendChild(bar);
  }
  bar.style.display = "block";
}
function hideOfflineBar() {
  var bar = document.getElementById("jjOfflineBar");
  if (bar) bar.style.display = "none";
}

window.addEventListener("offline", showOfflineBar);
window.addEventListener("online", function () { hideOfflineBar(); loadMovies(); });

loadMovies();
initSettings();

if ("serviceWorker" in navigator && (location.protocol === "https:" || location.hostname === "localhost")) {
  window.addEventListener("load", function () {
    navigator.serviceWorker.register("./sw.js").catch(function () {});
  });
}
// ---------- Smart Pull-to-Refresh (Intentional Pull Only) ----------
(function initPullToRefresh() {
  if (isTvAppMode()) return;

  var THRESHOLD = 95; // Intentional pull distance in px
  var MAX_PULL = 140;
  var startY = 0;
  var startX = 0;
  var pullDist = 0;
  var isPulling = false;
  var isRefreshing = false;

  var indicator = document.createElement("div");
  indicator.id = "jjPtrIndicator";
  indicator.style.cssText =
    "position:fixed;top:0;left:50%;transform:translate(-50%,-110%);z-index:99998;" +
    "background:rgba(13,21,39,0.96);border:1px solid rgba(255,36,80,0.65);color:#fff;" +
    "font-size:12px;font-weight:800;padding:8px 16px;border-radius:999px;" +
    "box-shadow:0 8px 24px rgba(0,0,0,0.65);transition:transform 0.2s ease,opacity 0.2s ease;" +
    "pointer-events:none;white-space:nowrap;opacity:0;";
  indicator.textContent = "↓ Pull to refresh";
  document.body.appendChild(indicator);

  function isOverlayOpen() {
    var vModal = document.getElementById("inAppVideoModal");
    var nModal = document.getElementById("jjStartupNoticeModal");
    return Boolean(
      window.__JJ_APP_BLOCKED ||
      (movieModal && !movieModal.hidden) ||
      (vModal && vModal.style.display === "flex") ||
      nModal
    );
  }

  document.addEventListener("touchstart", function (e) {
    if (isRefreshing || isOverlayOpen()) return;
    if (window.scrollY > 2 || !e.touches || e.touches.length !== 1) return;
    startY = e.touches[0].clientY;
    startX = e.touches[0].clientX;
    pullDist = 0;
    isPulling = true;
    indicator.style.transition = "none";
  }, { passive: true });

  document.addEventListener("touchmove", function (e) {
    if (!isPulling || isRefreshing) return;
    if (window.scrollY > 2) {
      isPulling = false;
      indicator.style.opacity = "0";
      return;
    }

    var dy = e.touches[0].clientY - startY;
    var dx = Math.abs(e.touches[0].clientX - startX);

    // Ignore horizontal swipes (like Pinned / Recent shelves)
    if (dy <= 0 || dx > dy) {
      pullDist = 0;
      indicator.style.opacity = "0";
      return;
    }

    // Smooth resistance so small touches don't trigger it
    pullDist = Math.min(MAX_PULL, dy * 0.55);
    if (pullDist > 15) {
      indicator.style.opacity = "1";
      indicator.style.transform = "translate(-50%, " + Math.round(pullDist - 25) + "px)";
      indicator.textContent = pullDist >= THRESHOLD ? "↻ Release to refresh" : "↓ Pull to refresh";
    }
  }, { passive: true });

  document.addEventListener("touchend", function () {
    if (!isPulling) return;
    isPulling = false;
    indicator.style.transition = "transform 0.2s ease, opacity 0.2s ease";

    if (pullDist >= THRESHOLD && !isRefreshing) {
      isRefreshing = true;
      indicator.textContent = "⚡ Refreshing...";
      indicator.style.transform = "translate(-50%, 68px)";
      indicator.style.opacity = "1";

      Promise.resolve()
        .then(function () {
          loadMovies();
          initSettings();
        })
        .finally(function () {
          setTimeout(function () {
            isRefreshing = false;
            indicator.style.transform = "translate(-50%, -110%)";
            indicator.style.opacity = "0";
          }, 900);
        });
    } else {
      indicator.style.transform = "translate(-50%, -110%)";
      indicator.style.opacity = "0";
    }
    pullDist = 0;
  }, { passive: true });
})();
