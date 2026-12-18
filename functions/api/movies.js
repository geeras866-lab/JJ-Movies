function isPrivateStreamRef(rawUrl) {
  const val = String(rawUrl || "").trim();
  if (!val) return false;
  if (/^https?:\/\/b2_[a-zA-Z0-9_-]+\//i.test(val)) return true;
  if (/^https?:\/\/[^\/]+\.workers\.dev\//i.test(val)) return true;
  if (!/^https?:\/\//i.test(val)) return true;
  return false;
}

function extractFileNameFromRef(raw) {
  const s = String(raw || "").trim();
  if (!s || s.startsWith("ENC:") || s.toLowerCase() === "stream/hd") return "";
  return s
    .split("|")
    .map((part) => {
      let seg = part.trim();
      if (!seg) return "";
      try {
        if (/^https?:\/\//i.test(seg)) {
          const u = new URL(seg);
          const qFile = u.searchParams.get("file") || u.searchParams.get("filename") || u.searchParams.get("name") || "";
          if (qFile) return decodeURIComponent(qFile);
          seg = decodeURIComponent(u.pathname || "");
        } else {
          seg = decodeURIComponent(seg);
        }
      } catch (_) {}
      const clean = seg.split("?")[0];
      const last = clean.split("/").filter(Boolean).pop() || "";
      return last.toLowerCase() === "hd" ? "" : last;
    })
    .filter(Boolean)
    .join(" ");
}

function extractExtraAudioLabels(rawExtraAudio) {
  const s = String(rawExtraAudio || "").trim();
  if (!s) return "";
  return s
    .split(/[|\n]+/)
    .map((entry) => {
      const e = entry.trim();
      if (!e) return "";
      const eq = e.indexOf("=");
      if (eq > 0 && eq < 32) {
        const label = e.slice(0, eq).trim();
        const target = extractFileNameFromRef(e.slice(eq + 1).trim());
        return (label + " " + target).trim();
      }
      return extractFileNameFromRef(e);
    })
    .filter(Boolean)
    .join(" ");
}

function detectPrintQualityFromRow(row) {
  const text = [
    row.file_name,
    extractFileNameFromRef(row.stream_url_1),
    extractFileNameFromRef(row.stream_url_2)
  ]
    .filter(Boolean)
    .join(" ")
    .toLowerCase()
    .replace(/[._\-+/]+/g, " ");

  if (!text.trim()) return "";

  if (/\b(hd ?cam|hq ?cam|t ?cam|cam ?rip|cam ?print|cam)\b/.test(text)) return "CAM RIP";
  if (/\b(hd ?ts|hq ?ts|hdts|telesync|ts ?rip)\b/.test(text)) return "HDTS";
  if (/\b(hd ?tc|hq ?tc|hdtc|telecine|tc ?rip)\b/.test(text)) return "HDTC";
  if (/\b(pre ?dvd|predvd|dvd ?scr|dvd ?rip|screener|s ?print|theater ?print|theatre ?print)\b/.test(text)) return "PRE-DVD";
  if (/\b(blu ?ray|bluray|bdrip|brrip|remux)\b/.test(text)) return "BLURAY";
  if (/\b(web ?dl|webdl|web ?rip|webrip)\b/.test(text)) return "WEB-DL";
  if (/\b(hd ?rip|hdrip)\b/.test(text)) return "HD RIP";
  if (/\b(2160p|4k|uhd)\b/.test(text)) return "4K";
  if (/\b(1080p|720p|full ?hd|hd)\b/.test(text)) return "HD";
  return "";
}

function detectAudioFromRow(row) {
  const text = [
    row.file_name,
    extractFileNameFromRef(row.stream_url_1),
    extractFileNameFromRef(row.stream_url_2),
    extractExtraAudioLabels(row.extra_audio)
  ]
    .filter(Boolean)
    .join(" ")
    .toLowerCase()
    .replace(/[._\-+/]+/g, " ");

  if (!text.trim()) return "";

  const langPatterns = [
    [/\b(telugu|tel)\b/, "Telugu"],
    [/\b(tamil|tam)\b/, "Tamil"],
    [/\b(hindi|hin)\b/, "Hindi"],
    [/\b(malayalam|mal)\b/, "Malayalam"],
    [/\b(kannada|kan)\b/, "Kannada"],
    [/\b(english|eng)\b/, "English"],
    [/\b(japanese|jpn|jap)\b/, "Japanese"],
    [/\b(korean|kor)\b/, "Korean"]
  ];

  const langs = [];
  for (const [re, name] of langPatterns) {
    if (re.test(text) && !langs.includes(name)) {
      langs.push(name);
    }
  }

  let codec = "";
  if (/\b(atmos|joc)\b/.test(text)) codec = "Dolby Atmos";
  else if (/\b(truehd)\b/.test(text)) codec = "TrueHD";
  else if (/\b(dts ?hd)\b/.test(text)) codec = "DTS-HD";
  else if (/\b(dts)\b/.test(text)) codec = "DTS";
  else if (/\b(7 ?1)\b/.test(text)) codec = "7.1";
  else if (/\b(dd\+ ?5 ?1|ddp ?5 ?1|eac3)\b/.test(text)) codec = "DD+ 5.1";
  else if (/\b(dd ?5 ?1|ac3|5 ?1|dolby)\b/.test(text)) codec = "Dolby 5.1";
  else if (/\b(aac)\b/.test(text)) codec = "AAC";
  else if (/\b(2 ?0|stereo)\b/.test(text)) codec = "2.0";

  if (langs.length) {
    const langStr = langs.join(" + ");
    return codec ? `${langStr} (${codec})` : langStr;
  }
  return codec;
}

function sanitizeStreamList(rows) {
  if (!Array.isArray(rows)) return rows;
  return rows.map((row) => {
    if (!row || typeof row !== "object") return row;
    const copy = { ...row };

    // Detect exact Print Quality & Audio Languages on server BEFORE hiding real B2 filename
    const detectedPrint = detectPrintQualityFromRow(copy);
    if (detectedPrint) {
      copy.print_quality = detectedPrint;
    }

    const detectedAudio = detectAudioFromRow(copy);
    if (detectedAudio) {
      copy.audio_badge = detectedAudio;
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
