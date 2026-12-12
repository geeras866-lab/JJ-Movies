function isPrivateStreamRef(rawUrl) {
  const val = String(rawUrl || "").trim();
  if (!val) return false;
  if (/^https?:\/\/b2_[a-zA-Z0-9_-]+\//i.test(val)) return true;
  if (/^https?:\/\/[^\/]+\.workers\.dev\//i.test(val)) return true;
  if (!/^https?:\/\//i.test(val)) return true;
  return false;
}

function detectPrintQualityFromRow(row) {
  const text = [
    row.audio_badge,
    row.pin_label,
    row.stream_url_1,
    row.stream_url_2,
    row.title,
    row.description
  ]
    .filter(Boolean)
    .join(" ");

  if (/\b(hd[\s._-]*cam|cam[\s._-]*rip|cam)\b/i.test(text)) {
    return "CAM";
  }
  if (/\b(hdtc|hdts|v2[\s._-]*hdtc|telesync|telecine|ts[\s._-]*rip)\b/i.test(text)) {
    return "HDTC";
  }
  if (/\b(pre[\s._-]*dvd|predvd|dvd[\s._-]*scr|dvd[\s._-]*rip|theater[\s._-]*print|theatre[\s._-]*print|hq[\s._-]*s[\s._-]*print|s[\s._-]*print)\b/i.test(text)) {
    return "PRE-DVD";
  }
  return "";
}

function sanitizeStreamList(rows) {
  if (!Array.isArray(rows)) return rows;
  return rows.map((row) => {
    if (!row || typeof row !== "object") return row;
    const copy = { ...row };

    // Detect Pre-DVD / HDTC / CAM on server BEFORE hiding real B2 filename
    const detectedPrint = detectPrintQualityFromRow(copy);
    if (detectedPrint) {
      copy.print_quality = detectedPrint;
    }

    if (copy.stream_url_1 && isPrivateStreamRef(copy.stream_url_1)) {
      copy.stream_url_1 = "stream/hd";
    }
    if (copy.stream_url_2 && isPrivateStreamRef(copy.stream_url_2)) {
      copy.stream_url_2 = "stream/hd";
    }
    return copy;
  });
}

export async function onRequestGet(context) {
  const { env, request } = context;
  const url = new URL(request.url);
  const type = url.searchParams.get("type") || "movies";
  const movieId = url.searchParams.get("movie_id");

  const supabaseUrl = (env.SUPABASE_URL || "").trim().replace(/\/+$/, "");
  const supabaseKey = (env.SUPABASE_KEY || "").trim();

  if (!supabaseUrl || !supabaseKey) {
    return new Response(JSON.stringify({ error: "Server config missing" }), {
      status: 500,
      headers: { "Content-Type": "application/json" }
    });
  }

  let endpoint = "";

  if (type === "movies") {
    endpoint = `${supabaseUrl}/rest/v1/movies?is_published=eq.true&order=created_at.desc`;
  } else if (type === "episodes" && movieId) {
    endpoint = `${supabaseUrl}/rest/v1/episodes?movie_id=eq.${encodeURIComponent(movieId)}&order=episode_number.asc`;
  } else if (type === "versions" && movieId) {
    endpoint = `${supabaseUrl}/rest/v1/movie_versions?select=*&movie_id=eq.${encodeURIComponent(movieId)}&order=sort_order.asc`;
  } else if (type === "settings") {
    endpoint = `${supabaseUrl}/rest/v1/site_settings?select=*`;
  } else if (type === "messages") {
    endpoint = `${supabaseUrl}/rest/v1/jj_messages?order=created_at.desc`;
  } else {
    return new Response(JSON.stringify({ error: "Invalid request type" }), {
      status: 400,
      headers: { "Content-Type": "application/json" }
    });
  }

  try {
    const headers = {
      apikey: supabaseKey,
      "Content-Type": "application/json"
    };

    if (supabaseKey.startsWith("eyJ")) {
      headers.Authorization = `Bearer ${supabaseKey}`;
    }

    const res = await fetch(endpoint, { headers });

    if (res.ok && (type === "movies" || type === "episodes")) {
      const json = await res.json();
      const safeData = sanitizeStreamList(json);
      return new Response(JSON.stringify(safeData), {
        status: res.status,
        headers: {
          "Content-Type": "application/json",
          "Cache-Control": "public, max-age=60"
        }
      });
    }

    const data = await res.text();
    return new Response(data, {
      status: res.status,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": "public, max-age=60"
      }
    });
  } catch (err) {
    return new Response(JSON.stringify({ error: "Failed to fetch data", details: err.message }), {
      status: 500,
      headers: { "Content-Type": "application/json" }
    });
  }
}
