const ALLOWED_ORIGINS = [
  "https://jj-movies.pages.dev",
  "http://localhost",
  "https://localhost",
  "capacitor://localhost"
];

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

async function resolveStreamPathById(env, id, episodeId, server, part) {
  const cacheKey = `${episodeId ? "ep:" + episodeId : "mv:" + id}:${server}`;
  const now = Date.now();
  const cached = streamPathCache.get(cacheKey);
  if (cached && cached.exp > now) {
    return server === "1" ? pickPartFromDualLink(cached.val, part) : cached.val;
  }

  const sbUrl = String(env.SUPABASE_URL || "").trim().replace(/\/+$/, "");
  const sbKey = String(
    env.SUPABASE_KEY || env.SUPABASE_SERVICE_KEY || env.SUPABASE_ANON_KEY || ""
  ).trim();

  if (!sbUrl || !sbKey) return "";

  const headers = {
    apikey: sbKey,
    "Content-Type": "application/json"
  };
  if (sbKey.startsWith("eyJ")) {
    headers.Authorization = "Bearer " + sbKey;
  }

  const slot = server === "2" ? "stream_url_2" : "stream_url_1";
  let found = "";

  if (episodeId) {
    try {
      const res = await fetch(
        `${sbUrl}/rest/v1/episodes?select=stream_url_1,stream_url_2&id=eq.${encodeURIComponent(episodeId)}&limit=1`,
        { headers }
      );
      if (res.ok) {
        const rows = await res.json();
        const row = rows && rows[0];
        if (row) {
          found = String(row[slot] || "").trim();
        }
      }
    } catch (_) {}
  }

  if (!found && id) {
    try {
      const res = await fetch(
        `${sbUrl}/rest/v1/movies?select=stream_url_1,stream_url_2&id=eq.${encodeURIComponent(id)}&limit=1`,
        { headers }
      );
      if (res.ok) {
        const rows = await res.json();
        const row = rows && rows[0];
        if (row) {
          found = String(row[slot] || "").trim();
        }
      }
    } catch (_) {}
  }

  if (found) {
    streamPathCache.set(cacheKey, { val: found, exp: now + STREAM_PATH_TTL_MS });
    trimMap(streamPathCache);
  }
  return server === "1" ? pickPartFromDualLink(found, part) : found;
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
  const server = String(url.searchParams.get("server") || "1").trim();
  const part = String(url.searchParams.get("part") || "1").trim();

  if (!id && !episodeId) {
    return new Response(JSON.stringify({ error: "Forbidden" }), {
      status: 403,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  // Parallel fetch: DB path + Active Worker URL simultaneously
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

  const privateB2Path = extractPrivateB2Path(file);
  if (!privateB2Path) {
    return new Response(JSON.stringify({ url: file, type: "external" }), {
      status: 200,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  const secret = String(env.STREAM_APP_SECRET || env.APP_SECRET || "").trim();
  if (!secret || !workerUrl) {
    return new Response(
      JSON.stringify({ error: "Stream config missing" }),
      { status: 500, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
    );
  }

  // Short IP-bound cache so repeat taps / prefetches return in <10ms
  const clientIp = String(request.headers.get("CF-Connecting-IP") || "anon");
  const tokenKey = `${clientIp}|${workerUrl}|${privateB2Path}`;
  const now = Date.now();
  const hit = signedTokenCache.get(tokenKey);
  if (hit && hit.exp > now) {
    return new Response(
      JSON.stringify({ url: hit.url, expiresAt: hit.expiresAt }),
      { status: 200, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
    );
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
      return new Response(
        JSON.stringify({ error: (data && data.error) || "Token generation failed" }),
        { status: workerRes.status || 500, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
      );
    }

    const expiresMs = data.expiresAt ? Number(data.expiresAt) * 1000 : 0;
    const safeExp = expiresMs
      ? Math.min(now + TOKEN_CACHE_TTL_MS, expiresMs - 30000)
      : now + TOKEN_CACHE_TTL_MS;

    if (safeExp > now + 5000) {
      signedTokenCache.set(tokenKey, { url: data.url, expiresAt: data.expiresAt, exp: safeExp });
      trimMap(signedTokenCache);
    }

    return new Response(
      JSON.stringify({ url: data.url, expiresAt: data.expiresAt }),
      { status: 200, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
    );
  } catch (_) {
    return new Response(
      JSON.stringify({ error: "Failed to reach stream worker" }),
      { status: 502, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
    );
  }
}
