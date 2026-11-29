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

      const res = await fetch(endpoint, {
        cache: "no-store",
        headers: {
          apikey: vaultKey,
          Authorization: "Bearer " + vaultKey,
          "Cache-Control": "no-store"
        }
      });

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
    } catch (_) {
      // Fallback to env.STREAM_WORKER_URL below
    }
  }

  return String(env.STREAM_WORKER_URL || "").trim().replace(/\/+$/, "");
}

async function resolveStreamPathById(env, id, type = "", server = "1") {
  const sbUrl = String(
    env.SUPABASE_URL || env.APP_SUPABASE_URL || env.VAULT_SUPABASE_URL || env.MAIN_SB_URL || ""
  ).trim().replace(/\/+$/, "");
  const sbKey = String(
    env.SUPABASE_SERVICE_KEY || env.SUPABASE_ANON_KEY || env.VAULT_SERVICE_KEY || env.MAIN_SB_KEY || ""
  ).trim();

  if (!sbUrl || !sbKey || !id) return "";

  const headers = {
    apikey: sbKey,
    Authorization: "Bearer " + sbKey,
    "Cache-Control": "no-store"
  };

  const slot = server === "2" ? "stream_url_2" : "stream_url_1";
  const cleanType = String(type || "").toLowerCase();

  // Check order based on type (supports movies, movie_versions, episodes)
  const checks = [];
  if (cleanType === "episode") {
    checks.push({ table: "episodes", select: "stream_url_1,stream_url_2" });
  } else if (cleanType === "version") {
    checks.push({ table: "movie_versions", select: "viewing_url" });
  } else {
    checks.push({ table: "movies", select: "stream_url_1,stream_url_2" });
    checks.push({ table: "movie_versions", select: "viewing_url" });
    checks.push({ table: "episodes", select: "stream_url_1,stream_url_2" });
  }

  for (const c of checks) {
    try {
      const res = await fetch(
        `${sbUrl}/rest/v1/${c.table}?select=${c.select}&id=eq.${encodeURIComponent(id)}&limit=1`,
        { cache: "no-store", headers }
      );
      if (!res.ok) continue;
      const rows = await res.json();
      const row = rows && rows[0];
      if (!row) continue;

      const found = String(
        row.viewing_url || row[slot] || row.stream_url_1 || row.stream_url_2 || ""
      ).trim();
      if (found) return found;
    } catch (_) {}
  }

  return "";
}

export async function onRequestGet(context) {
  const { env, request } = context;
  const url = new URL(request.url);
  const id = String(url.searchParams.get("id") || "").trim();
  const type = String(url.searchParams.get("type") || "").trim();
  const server = String(url.searchParams.get("server") || "1").trim();

  let file = "";

  // 1. Prefer secure server-side lookup by ID (hides b2_x & filename from browser Payload)
  if (id) {
    file = await resolveStreamPathById(env, id, type, server);
  }

  // Fallback only if ID lookup didn't find anything
  if (!file) {
    const rawFile = url.searchParams.get("file") || url.searchParams.get("ref") || "";
    file = rawFile.trim();
  }

  if (!file) {
    return new Response(JSON.stringify({ error: "Stream not found" }), {
      status: 404,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": "no-store"
      }
    });
  }

  // 2. External links (Filemoon, etc.) -> Return directly without blocking
  if (/^https?:\/\//i.test(file)) {
    return new Response(JSON.stringify({ url: file, type: "external" }), {
      status: 200,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": "no-store"
      }
    });
  }

  const cleanFile = file.replace(/^\/+/, "");
  const secret = String(env.STREAM_APP_SECRET || env.APP_SECRET || "").trim();
  const workerUrl = await getActiveWorkerUrl(env);

  if (!secret || !workerUrl) {
    return new Response(
      JSON.stringify({
        error: "Stream config missing",
        hasSecret: Boolean(secret),
        hasWorkerUrl: Boolean(workerUrl)
      }),
      {
        status: 500,
        headers: {
          "Content-Type": "application/json",
          "Cache-Control": "no-store"
        }
      }
    );
  }

  try {
    const workerRes = await fetch(
      workerUrl + "/get-token?file=" + encodeURIComponent(cleanFile),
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
        {
          status: workerRes.status || 500,
          headers: {
            "Content-Type": "application/json",
            "Cache-Control": "no-store"
          }
        }
      );
    }

    return new Response(
      JSON.stringify({ url: data.url, expiresAt: data.expiresAt }),
      {
        status: 200,
        headers: {
          "Content-Type": "application/json",
          "Cache-Control": "no-store"
        }
      }
    );
  } catch (err) {
    return new Response(
      JSON.stringify({
        error: "Failed to reach stream worker",
        details: err && err.message ? err.message : String(err)
      }),
      {
        status: 502,
        headers: {
          "Content-Type": "application/json",
          "Cache-Control": "no-store"
        }
      }
    );
  }
}
