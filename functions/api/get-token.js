const ALLOWED_ORIGINS = [
  "https://jj-movies.pages.dev",
  "https://jjmovies.dpdns.org",
  "http://localhost",
  "https://localhost",
  "capacitor://localhost"
];

const TV_STREAM_SECRET = "JJ_TV_SECRET_2026_X9";

// Fast in-isolate edge caches (cleared automatically on expiry)
let workerUrlCache = { url: "", exp: 0 };
const streamPathCache = new Map();
const signedTokenCache = new Map();

const WORKER_URL_TTL_MS = 120000;   // 2 min
const STREAM_PATH_TTL_MS = 60000;   // 1 min
const TOKEN_CACHE_TTL_MS = 90000;   // 90 sec (per IP + file)
const MAX_CACHE_ENTRIES = 400;

function trimMap(map) {
  if (map.size <= MAX_CACHE_ENTRIES) return;
  const firstKey = map.keys().next().value;
  if (firstKey !== undefined) map.delete(firstKey);
}

function encodeForJjTv(plainUrl) {
  const raw = String(plainUrl || "").trim();
  if (!raw) return "";
  const bytes = new TextEncoder().encode(raw);
  const keyBytes = new TextEncoder().encode(TV_STREAM_SECRET);
  const out = new Uint8Array(bytes.length);
  for (let i = 0; i < bytes.length; i++) {
    out[i] = bytes[i] ^ keyBytes[i % keyBytes.length];
  }
  let bin = "";
  for (let i = 0; i < out.length; i++) bin += String.fromCharCode(out[i]);
  return "ENC:" + btoa(bin);
}

function isAllowedOriginOrReferer(request) {
  const origin = String(request.headers.get("Origin") || "").trim();
  const referer = String(request.headers.get("Referer") || "").trim();
  const xReq = String(request.headers.get("X-Requested-With") || "").trim();
  const secFetchDest = String(request.headers.get("Sec-Fetch-Dest") || "").toLowerCase();
  const secFetchMode = String(request.headers.get("Sec-Fetch-Mode") || "").toLowerCase();

  if (secFetchDest === "document" || secFetchMode === "navigate") {
    return false;
  }
  if (xReq !== "JJMovies") {
    return false;
  }
  if (origin && origin !== "null" && !ALLOWED_ORIGINS.some((o) => origin.startsWith(o))) {
    return false;
  }
  if (referer && !ALLOWED_ORIGINS.some((o) => referer.startsWith(o))) {
    return false;
  }
  if (!origin && !referer) {
    return false;
  }
  return true;
}

async function getActiveWorkerUrl(env) {
  const now = Date.now();
  if (workerUrlCache.url && workerUrlCache.exp > now) {
    return workerUrlCache.url;
  }

  const vaultUrl = String(env.VAULT_SUPABASE_URL || env.MAIN_SB_URL || "").trim();
  const vaultKey = String(
    env.VAULT_SERVICE_KEY || env.MAIN_SB_KEY || env.VAULT_ANON_KEY || ""
  ).trim();

  if (vaultUrl && vaultKey) {
    try {
      const endpoint =
        vaultUrl.replace(/\/+$/, "") +
        "/rest/v1/cf_accounts?select=stream_url&is_active=eq.true&limit=1";

      const headers = { apikey: vaultKey };
      if (vaultKey.startsWith("eyJ")) {
        headers.Authorization = "Bearer " + vaultKey;
      }

      const res = await fetch(endpoint, { headers });
      if (res.ok) {
        const rows = await res.json();
        const activeUrl =
          rows && rows[0] && rows[0].stream_url
            ? String(rows[0].stream_url).trim()
            : "";
        if (activeUrl && /^https?:\/\//i.test(activeUrl)) {
          const clean = activeUrl.replace(/\/+$/, "");
          workerUrlCache = { url: clean, exp: now + WORKER_URL_TTL_MS };
          return clean;
        }
      }
    } catch (_) {}
  }

  const fallback = String(env.STREAM_WORKER_URL || "").trim().replace(/\/+$/, "");
  if (fallback) {
    workerUrlCache = { url: fallback, exp: now + WORKER_URL_TTL_MS };
  }
  return fallback;
}

function extractPrivateB2Path(rawUrl) {
  const val = String(rawUrl || "").trim();
  if (!val) return "";

  const b2Fake = val.match(/^https?:\/\/(b2_[a-zA-Z0-9_-]+)\/(.+)$/i);
  if (b2Fake) {
    let pathPart = b2Fake[2].split("?")[0];
    try { pathPart = decodeURIComponent(pathPart); } catch (_) {}
    return b2Fake[1] + "/" + pathPart;
  }

  if (/^https?:\/\/[^\/]+\.workers\.dev\//i.test(val)) {
    try {
      const u = new URL(val);
      return decodeURIComponent(u.pathname.replace(/^\/+/, ""));
    } catch (_) {
      return val.replace(/^https?:\/\/[^\/]+/i, "").replace(/^\/+/, "").split("?")[0];
    }
  }

  if (!/^https?:\/\//i.test(val)) {
    return val.replace(/^\/+/, "");
  }

  return "";
}

function pickPartFromDualLink(rawVal, part) {
  const parts = String(rawVal || "")
    .split("|")
    .map((s) => s.trim())
    .filter(Boolean);
  if (!parts.length) return "";
  if (part === "2") return parts[1] || "";
  return parts[0] || "";
}

function detectAudioLabelFromPath(rawPath, fallbackIdx) {
  let decoded = String(rawPath || "").split("?")[0];
  try { decoded = decodeURIComponent(decoded); } catch (_) {}

  const cleaned = decoded
    .replace(/\[[^\[\]]*[+&/,][^[\]]*\]/g, " ")
    .replace(/\([^()]*[+&/,][^()]*\)/g, " ")
    .replace(/[._-]+/g, " ")
    .toLowerCase();

  const langRules = [
    [/\b(telugu|tel)\b/, "Telugu"],
    [/\b(tamil|tam)\b/, "Tamil"],
    [/\b(hindi|hin)\b/, "Hindi"],
    [/\b(malayalam|mal)\b/, "Malayalam"],
    [/\b(kannada|kan)\b/, "Kannada"],
    [/\b(english|eng)\b/, "English"],
    [/\b(japanese|jpn|jap)\b/, "Japanese"],
    [/\b(korean|kor)\b/, "Korean"]
  ];

  let foundLang = "";
  let earliest = Infinity;
  for (const [re, name] of langRules) {
    const m = cleaned.match(re);
    if (m && m.index < earliest) {
      earliest = m.index;
      foundLang = name;
    }
  }

  const lowFull = decoded.toLowerCase();
  let ch = "";
  if (lowFull.includes("atmos") || lowFull.includes("joc")) ch = "Atmos";
  else if (lowFull.includes("7.1") || lowFull.includes("truehd")) ch = "7.1";
  else if (/5\.1|dd5|dd\+5|eac3|ec-3|ac3/.test(lowFull)) ch = "5.1";
  else if (lowFull.includes("2.0") || lowFull.includes("stereo")) ch = "2.0";

  if (foundLang) {
    return ch ? `${foundLang} (${ch})` : foundLang;
  }
  return `Audio ${fallbackIdx + 1}`;
}

function parseExtraAudioData(rawVal) {
  const lines = String(rawVal || "")
    .split(/\r?\n+/)
    .map((l) => l.trim())
    .filter(Boolean);

  const items = [];
  let overrideLabels = [];

  for (const line of lines) {
    const hasLinkAfterPipe = line.includes("|") && /\|[^|]*(?:\/|https?:\/\/|=)/i.test(line);
    if (!hasLinkAfterPipe) {
      const labelMatch = line.match(/^(?:labels|audio_labels|tracks|names)\s*[:=]\s*(.+)$/i);
      if (labelMatch) {
        const parsed = labelMatch[1]
          .split(/[,|]+/)
          .map((s) => s.trim())
          .filter(Boolean);
        if (parsed.length) overrideLabels = parsed;
        continue;
      }
    }

    const segments = line.split("|").map((s) => s.trim()).filter(Boolean);
    for (let i = 0; i < segments.length; i++) {
      const seg = segments[i];

      const inlineLabelMatch = seg.match(/^(?:labels|audio_labels|tracks|names)\s*[:=]\s*(.+)$/i);
      if (inlineLabelMatch) {
        const parsed = inlineLabelMatch[1]
          .split(/,+/)
          .map((s) => s.trim())
          .filter(Boolean);
        if (parsed.length) overrideLabels = parsed;
        continue;
      }

      if (
        i + 1 < segments.length &&
        seg.length <= 28 &&
        !seg.includes("/") &&
        !seg.includes("=") &&
        !seg.includes("://") &&
        (segments[i + 1].includes("/") || /^https?:\/\//i.test(segments[i + 1]))
      ) {
        items.push({ label: seg, raw: segments[i + 1] });
        i++;
        continue;
      }

      const eq = seg.indexOf("=");
      if (eq > 0 && eq < 32 && !seg.slice(0, eq).includes("/") && !seg.slice(0, eq).includes(":")) {
        const lbl = seg.slice(0, eq).trim();
        const raw = seg.slice(eq + 1).trim();
        if (raw) {
          items.push({
            label: lbl || detectAudioLabelFromPath(raw, items.length),
            raw
          });
        }
        continue;
      }

      const colonMatch = seg.match(/^([a-zA-Z0-9 .()+_-]{2,28})\s*:\s*((?:https?:\/\/|b2_|[a-zA-Z0-9_-]+\/).+)$/i);
      if (colonMatch && !/^https?$/i.test(colonMatch[1].trim())) {
        items.push({
          label: colonMatch[1].trim(),
          raw: colonMatch[2].trim()
        });
        continue;
      }

      if (seg) {
        items.push({
          label: detectAudioLabelFromPath(seg, items.length),
          raw: seg
        });
      }
    }
  }

  return {
    entries: items.filter((item) => item.raw),
    labels: overrideLabels
  };
}

function getSbConfig(env) {
  const sbUrl = String(env.SUPABASE_URL || "").trim().replace(/\/+$/, "");
  const sbKey = String(
    env.SUPABASE_KEY || env.SUPABASE_SERVICE_KEY || env.SUPABASE_ANON_KEY || ""
  ).trim();
  if (!sbUrl || !sbKey) return null;
  const headers = {
    apikey: sbKey,
    "Content-Type": "application/json"
  };
  if (sbKey.startsWith("eyJ")) {
    headers.Authorization = "Bearer " + sbKey;
  }
  return { sbUrl, headers };
}

async function resolveStreamPathById(env, id, episodeId, server, part) {
  const cacheKey = `${episodeId ? "ep:" + episodeId : "mv:" + id}:${server}`;
  const now = Date.now();
  const cached = streamPathCache.get(cacheKey);
  if (cached && cached.exp > now) {
    return server === "1" ? pickPartFromDualLink(cached.val, part) : cached.val;
  }

  const sb = getSbConfig(env);
  if (!sb) return "";

  const slot = server === "2" ? "stream_url_2" : "stream_url_1";
  let found = "";

  if (episodeId) {
    try {
      const res = await fetch(
        `${sb.sbUrl}/rest/v1/episodes?select=stream_url_1,stream_url_2&id=eq.${encodeURIComponent(episodeId)}&limit=1`,
        { headers: sb.headers }
      );
      if (res.ok) {
        const rows = await res.json();
        const row = rows && rows[0];
        if (row) found = String(row[slot] || "").trim();
      }
    } catch (_) {}
  }

  if (!found && id) {
    try {
      const res = await fetch(
        `${sb.sbUrl}/rest/v1/movies?select=stream_url_1,stream_url_2&id=eq.${encodeURIComponent(id)}&limit=1`,
        { headers: sb.headers }
      );
      if (res.ok) {
        const rows = await res.json();
        const row = rows && rows[0];
        if (row) found = String(row[slot] || "").trim();
      }
    } catch (_) {}
  }

  if (found) {
    streamPathCache.set(cacheKey, { val: found, exp: now + STREAM_PATH_TTL_MS });
    trimMap(streamPathCache);
  }
  return server === "1" ? pickPartFromDualLink(found, part) : found;
}

async function resolveExtraAudioById(env, id, episodeId) {
  const cacheKey = `${episodeId ? "ep:" + episodeId : "mv:" + id}:audio`;
  const now = Date.now();
  const cached = streamPathCache.get(cacheKey);
  if (cached && cached.exp > now) {
    return parseExtraAudioData(cached.val);
  }

  const sb = getSbConfig(env);
  if (!sb) return { entries: [], labels: [] };

  let found = "";
  if (episodeId) {
    try {
      const res = await fetch(
        `${sb.sbUrl}/rest/v1/episodes?select=extra_audio&id=eq.${encodeURIComponent(episodeId)}&limit=1`,
        { headers: sb.headers }
      );
      if (res.ok) {
        const rows = await res.json();
        if (rows && rows[0] && rows[0].extra_audio) {
          found = String(rows[0].extra_audio).trim();
        }
      }
    } catch (_) {}
  }

  if (!found && id) {
    try {
      const res = await fetch(
        `${sb.sbUrl}/rest/v1/movies?select=extra_audio&id=eq.${encodeURIComponent(id)}&limit=1`,
        { headers: sb.headers }
      );
      if (res.ok) {
        const rows = await res.json();
        if (rows && rows[0] && rows[0].extra_audio) {
          found = String(rows[0].extra_audio).trim();
        }
      }
    } catch (_) {}
  }

  streamPathCache.set(cacheKey, { val: found, exp: now + STREAM_PATH_TTL_MS });
  trimMap(streamPathCache);
  return parseExtraAudioData(found);
}

async function signSingleMediaFile(rawFile, workerUrl, secret, clientIp) {
  const privateB2Path = extractPrivateB2Path(rawFile);
  if (!privateB2Path) {
    return { ok: true, url: rawFile, type: "external" };
  }

  if (!secret || !workerUrl) {
    return { ok: false, status: 500, error: "Stream config missing" };
  }

  const tokenKey = `${clientIp}|${workerUrl}|${privateB2Path}`;
  const now = Date.now();
  const hit = signedTokenCache.get(tokenKey);
  if (hit && hit.exp > now) {
    return { ok: true, url: hit.url, expiresAt: hit.expiresAt };
  }

  try {
    const workerRes = await fetch(
      workerUrl + "/get-token?file=" + encodeURIComponent(privateB2Path),
      {
        method: "GET",
        headers: {
          "X-App-Key": secret,
          "Origin": "https://jj-movies.pages.dev"
        }
      }
    );

    const data = await workerRes.json().catch(() => null);
    if (!workerRes.ok || !data || !data.url) {
      return {
        ok: false,
        status: workerRes.status || 500,
        error: (data && data.error) || "Token generation failed"
      };
    }

    const expiresMs = data.expiresAt ? Number(data.expiresAt) * 1000 : 0;
    const safeExp = expiresMs
      ? Math.min(now + TOKEN_CACHE_TTL_MS, expiresMs - 30000)
      : now + TOKEN_CACHE_TTL_MS;

    if (safeExp > now + 5000) {
      signedTokenCache.set(tokenKey, { url: data.url, expiresAt: data.expiresAt, exp: safeExp });
      trimMap(signedTokenCache);
    }

    return { ok: true, url: data.url, expiresAt: data.expiresAt };
  } catch (_) {
    return { ok: false, status: 502, error: "Failed to reach stream worker" };
  }
}

export async function onRequestGet(context) {
  const { env, request } = context;

  if (!isAllowedOriginOrReferer(request)) {
    return new Response(JSON.stringify({ error: "Forbidden" }), {
      status: 403,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  const url = new URL(request.url);
  const id = String(url.searchParams.get("id") || "").trim();
  const episodeId = String(url.searchParams.get("episode_id") || "").trim();
  const server = String(url.searchParams.get("server") || "1").trim().toLowerCase();
  const part = String(url.searchParams.get("part") || "1").trim();
  const isEnc = url.searchParams.get("enc") === "1";

  if (!id && !episodeId) {
    return new Response(JSON.stringify({ error: "Forbidden" }), {
      status: 403,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  const secret = String(env.STREAM_APP_SECRET || env.APP_SECRET || "").trim();
  const clientIp = String(request.headers.get("CF-Connecting-IP") || "anon");

  // Extra Audio Tracks & Track Label Override Resolver
  if (server === "audio") {
    const [audioData, workerUrl] = await Promise.all([
      resolveExtraAudioById(env, id, episodeId),
      getActiveWorkerUrl(env)
    ]);

    const entries = (audioData && audioData.entries) || [];
    const labels = (audioData && audioData.labels) || [];

    if (!entries.length && !labels.length) {
      return new Response(JSON.stringify({ tracks: [] }), {
        status: 200,
        headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
      });
    }

    const signedList = await Promise.all(
      entries.map(async (item) => {
        const res = await signSingleMediaFile(item.raw, workerUrl, secret, clientIp);
        if (!res.ok || !res.url) return null;
        return {
          label: item.label,
          url: isEnc ? encodeForJjTv(res.url) : res.url
        };
      })
    );

    const finalTracks = signedList.filter(Boolean);
    if (labels.length) {
      finalTracks.unshift({ type: "labels", labels, url: "" });
    }

    return new Response(JSON.stringify({ tracks: finalTracks }), {
      status: 200,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  // Standard Server 1 (part=1 HD, part=2 480p) & Server 2 (Filemoon)
  const [file, workerUrl] = await Promise.all([
    resolveStreamPathById(env, id, episodeId, server, part),
    getActiveWorkerUrl(env)
  ]);

  if (!file) {
    return new Response(JSON.stringify({ error: "Stream not found" }), {
      status: 404,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  const signed = await signSingleMediaFile(file, workerUrl, secret, clientIp);
  if (!signed.ok) {
    return new Response(JSON.stringify({ error: signed.error }), {
      status: signed.status || 500,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  const finalUrl = (isEnc && signed.type !== "external")
    ? encodeForJjTv(signed.url)
    : signed.url;

  const payload = signed.type === "external"
    ? { url: finalUrl, type: "external" }
    : { url: finalUrl, expiresAt: signed.expiresAt };

  return new Response(JSON.stringify(payload), {
    status: 200,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
  });
}
