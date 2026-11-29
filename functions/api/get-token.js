async function getActiveWorkerUrl(env) {
  const vaultUrl = String(env.VAULT_SUPABASE_URL || env.MAIN_SB_URL || "").trim();
  const vaultKey = String(
    env.VAULT_SERVICE_KEY || env.MAIN_SB_KEY || env.VAULT_ANON_KEY || ""
  ).trim();

  if (vaultUrl && vaultKey) {
    try {
      const endpoint =
        vaultUrl.replace(/\/+$/, "") +
        "/rest/v1/cf_accounts?select=stream_url&is_active=eq.true&limit=1";

      const headers = {
        apikey: vaultKey,
        "Cache-Control": "no-store"
      };
      if (vaultKey.startsWith("eyJ")) {
        headers.Authorization = "Bearer " + vaultKey;
      }

      const res = await fetch(endpoint, { cache: "no-store", headers });

      if (res.ok) {
        const rows = await res.json();
        const activeUrl =
          rows && rows[0] && rows[0].stream_url
            ? String(rows[0].stream_url).trim()
            : "";

        if (activeUrl && /^https?:\/\//i.test(activeUrl)) {
          return activeUrl.replace(/\/+$/, "");
        }
      }
    } catch (_) {}
  }

  return String(env.STREAM_WORKER_URL || "").trim().replace(/\/+$/, "");
}

function extractPrivateB2Path(rawUrl) {
  const val = String(rawUrl || "").trim();
  if (!val) return "";

  // 1. Handle fake https://b2_1/filename format
  const b2Fake = val.match(/^https?:\/\/(b2_[a-zA-Z0-9_-]+)\/(.+)$/i);
  if (b2Fake) {
    let pathPart = b2Fake[2].split("?")[0];
    try { pathPart = decodeURIComponent(pathPart); } catch (_) {}
    return b2Fake[1] + "/" + pathPart;
  }

  // 2. Handle old *.workers.dev/b2_1/filename format
  if (/^https?:\/\/[^\/]+\.workers\.dev\//i.test(val)) {
    try {
      const u = new URL(val);
      return decodeURIComponent(u.pathname.replace(/^\/+/, ""));
    } catch (_) {
      return val.replace(/^https?:\/\/[^\/]+/i, "").replace(/^\/+/, "").split("?")[0];
    }
  }

  // 3. Plain path (e.g. b2_1/filename.mkv or filename.mkv)
  if (!/^https?:\/\//i.test(val)) {
    return val.replace(/^\/+/, "");
  }

  // Real external URL (Filemoon, Pixeldrain, etc.)
  return "";
}

async function resolveStreamPathById(env, id, episodeId, server) {
  const sbUrl = String(env.SUPABASE_URL || "").trim().replace(/\/+$/, "");
  const sbKey = String(
    env.SUPABASE_KEY || env.SUPABASE_SERVICE_KEY || env.SUPABASE_ANON_KEY || ""
  ).trim();

  if (!sbUrl || !sbKey) return "";

  const headers = {
    apikey: sbKey,
    "Content-Type": "application/json",
    "Cache-Control": "no-store"
  };

  if (sbKey.startsWith("eyJ")) {
    headers.Authorization = "Bearer " + sbKey;
  }

  const slot = server === "2" ? "stream_url_2" : "stream_url_1";

  if (episodeId) {
    try {
      const res = await fetch(
        `${sbUrl}/rest/v1/episodes?select=stream_url_1,stream_url_2&id=eq.${encodeURIComponent(episodeId)}&limit=1`,
        { cache: "no-store", headers }
      );
      if (res.ok) {
        const rows = await res.json();
        const row = rows && rows[0];
        if (row) {
          const found = String(row[slot] || row.stream_url_1 || row.stream_url_2 || "").trim();
          if (found) return found;
        }
      }
    } catch (_) {}
  }

  if (id) {
    try {
      const res = await fetch(
        `${sbUrl}/rest/v1/movies?select=stream_url_1,stream_url_2&id=eq.${encodeURIComponent(id)}&limit=1`,
        { cache: "no-store", headers }
      );
      if (res.ok) {
        const rows = await res.json();
        const row = rows && rows[0];
        if (row) {
          const found = String(row[slot] || row.stream_url_1 || row.stream_url_2 || "").trim();
          if (found) return found;
        }
      }
    } catch (_) {}
  }

  return "";
}

export async function onRequestGet(context) {
  const { env, request } = context;
  const url = new URL(request.url);
  const id = String(url.searchParams.get("id") || "").trim();
  const episodeId = String(url.searchParams.get("episode_id") || "").trim();
  const server = String(url.searchParams.get("server") || "1").trim();

  let file = "";

  if (episodeId || id) {
    file = await resolveStreamPathById(env, id, episodeId, server);
  }

  if (!file) {
    const rawFile = url.searchParams.get("file") || url.searchParams.get("ref") || "";
    file = rawFile.trim();
  }

  if (!file) {
    return new Response(JSON.stringify({ error: "Stream not found" }), {
      status: 404,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  // Check if it's a private B2 / Worker file first
  const privateB2Path = extractPrivateB2Path(file);

  // If NOT a private B2 file, it's a real external link (Filemoon, etc.) -> Return directly
  if (!privateB2Path) {
    return new Response(JSON.stringify({ url: file, type: "external" }), {
      status: 200,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }

  const secret = String(env.STREAM_APP_SECRET || env.APP_SECRET || "").trim();
  const workerUrl = await getActiveWorkerUrl(env);

  if (!secret || !workerUrl) {
    return new Response(
      JSON.stringify({ error: "Stream config missing" }),
      { status: 500, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
    );
  }

  try {
    const workerRes = await fetch(
      workerUrl + "/get-token?file=" + encodeURIComponent(privateB2Path),
      {
        method: "GET",
        cache: "no-store",
        headers: {
          "X-App-Key": secret,
          "Origin": "https://jj-movies.pages.dev",
          "Cache-Control": "no-store"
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

    return new Response(
      JSON.stringify({ url: data.url, expiresAt: data.expiresAt }),
      { status: 200, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
    );
  } catch (err) {
    return new Response(
      JSON.stringify({ error: "Failed to reach stream worker" }),
      { status: 502, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } }
    );
  }
}
