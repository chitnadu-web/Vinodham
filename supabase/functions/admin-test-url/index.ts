// Supabase Edge Function: admin-test-url
// Server-side URL validator for Vinodham Admin Portal (CloudStream repos & M3U/M3U8 playlists).
// Enforces:
//   - Authenticated Supabase admin JWT (`app_metadata.role === "admin"`)
//   - SSRF protection (blocks localhost, private IPv4/IPv6, link-local, cloud metadata, DNS rebinding)
//   - Manual redirect validation (every hop re-checked against SSRF rules)
//   - Request timeout (10s) and strict response byte cap
//   - Content & format validation (does NOT assume HTTP 200 means playable/valid)

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "X-Content-Type-Options": "nosniff",
  "Cache-Control": "no-store",
};

const MAX_REDIRECTS = 4;
const TIMEOUT_MS = 10_000;
const MAX_JSON_BYTES = 1_048_576; // 1 MB
const MAX_M3U_BYTES = 2_097_152;  // 2 MB

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...CORS_HEADERS, "Content-Type": "application/json; charset=utf-8" },
  });
}

function isBlockedIpv4(ip: string): boolean {
  const parts = ip.split(".").map((n) => Number(n));
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return true;
  const [a, b] = parts;
  if (a === 0) return true;                          // 0.0.0.0/8
  if (a === 10) return true;                         // 10.0.0.0/8 (RFC1918)
  if (a === 100 && b >= 64 && b <= 127) return true; // 100.64.0.0/10 (CGNAT)
  if (a === 127) return true;                        // 127.0.0.0/8 (loopback)
  if (a === 169 && b === 254) return true;           // 169.254.0.0/16 (link-local + AWS/GCP/Azure metadata)
  if (a === 172 && b >= 16 && b <= 31) return true;  // 172.16.0.0/12 (RFC1918)
  if (a === 192 && b === 168) return true;           // 192.168.0.0/16 (RFC1918)
  if (a === 192 && b === 0 && (parts[2] === 0 || parts[2] === 2)) return true;
  if (a === 198 && (b === 18 || b === 19)) return true;
  if (a >= 224) return true;                         // multicast & reserved
  return false;
}

function isBlockedIpv6(rawIp: string): boolean {
  const ip = rawIp.toLowerCase().replace(/^\[|\]$/g, "");
  if (ip === "::" || ip === "::1") return true;
  if (ip.startsWith("fc") || ip.startsWith("fd")) return true; // fc00::/7 ULA
  if (ip.startsWith("fe8") || ip.startsWith("fe9") || ip.startsWith("fea") || ip.startsWith("feb")) return true; // fe80::/10
  if (ip.startsWith("ff")) return true; // multicast
  const v4Match = ip.match(/::ffff:(\d+\.\d+\.\d+\.\d+)$/);
  if (v4Match) return isBlockedIpv4(v4Match[1]);
  return false;
}

function isIpLiteral(host: string): "v4" | "v6" | null {
  if (/^\d{1,3}(\.\d{1,3}){3}$/.test(host)) return "v4";
  if (host.includes(":")) return "v6";
  return null;
}

async function assertSafeUrl(rawUrl: string): Promise<URL> {
  let parsed: URL;
  try {
    parsed = new URL(rawUrl);
  } catch {
    throw new Error("Invalid URL format");
  }
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
    throw new Error("Only http and https URLs are allowed");
  }
  if (parsed.username || parsed.password) {
    throw new Error("URLs with embedded credentials are not allowed");
  }
  const host = parsed.hostname.toLowerCase().replace(/\.$/, "");
  if (
    !host ||
    host === "localhost" ||
    host.endsWith(".localhost") ||
    host.endsWith(".local") ||
    host.endsWith(".internal") ||
    host === "metadata.google.internal"
  ) {
    throw new Error("Target host is blocked by SSRF policy");
  }

  const literal = isIpLiteral(host);
  if (literal === "v4") {
    if (isBlockedIpv4(host)) throw new Error("Private or reserved IPv4 target is blocked");
    return parsed;
  }
  if (literal === "v6") {
    if (isBlockedIpv6(host)) throw new Error("Private or reserved IPv6 target is blocked");
    return parsed;
  }

  // Resolve DNS records and ensure every returned IP is public.
  let resolvedAny = false;
  try {
    const aRecords = await Deno.resolveDns(host, "A");
    for (const ip of aRecords) {
      resolvedAny = true;
      if (isBlockedIpv4(ip)) throw new Error("Hostname resolves to a blocked private IPv4 address");
    }
  } catch (err) {
    if (err instanceof Error && err.message.includes("blocked")) throw err;
  }
  try {
    const aaaaRecords = await Deno.resolveDns(host, "AAAA");
    for (const ip of aaaaRecords) {
      resolvedAny = true;
      if (isBlockedIpv6(ip)) throw new Error("Hostname resolves to a blocked private IPv6 address");
    }
  } catch (err) {
    if (err instanceof Error && err.message.includes("blocked")) throw err;
  }
  if (!resolvedAny) {
    throw new Error("Could not resolve hostname via DNS");
  }
  return parsed;
}

async function safeFetchText(rawUrl: string, maxBytes: number): Promise<{ status: number; contentType: string; text: string; finalUrl: string }> {
  let currentUrl = rawUrl;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    const safeUrl = await assertSafeUrl(currentUrl);
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
    let resp: Response;
    try {
      resp = await fetch(safeUrl.toString(), {
        method: "GET",
        redirect: "manual",
        signal: controller.signal,
        headers: {
          "User-Agent": "VinodhamAdminValidator/1.0",
          "Accept": "*/*",
        },
      });
    } catch (err) {
      clearTimeout(timer);
      if (err instanceof DOMException && err.name === "AbortError") {
        throw new Error(`Request timed out after ${TIMEOUT_MS / 1000}s`);
      }
      throw new Error("Network request failed");
    }

    if (resp.status >= 300 && resp.status < 400) {
      clearTimeout(timer);
      const location = resp.headers.get("location");
      if (!location) throw new Error(`Redirect (${resp.status}) missing Location header`);
      if (hop === MAX_REDIRECTS) throw new Error("Too many redirects");
      currentUrl = new URL(location, safeUrl).toString();
      continue;
    }

    const contentLength = Number(resp.headers.get("content-length") || "0");
    if (contentLength > maxBytes) {
      clearTimeout(timer);
      throw new Error(`Response exceeds ${Math.round(maxBytes / 1024)} KB size limit`);
    }

    const reader = resp.body?.getReader();
    if (!reader) {
      clearTimeout(timer);
      return {
        status: resp.status,
        contentType: resp.headers.get("content-type") || "",
        text: "",
        finalUrl: safeUrl.toString(),
      };
    }

    const chunks: Uint8Array[] = [];
    let total = 0;
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value) {
          total += value.byteLength;
          if (total > maxBytes) {
            await reader.cancel();
            throw new Error(`Response stream exceeded ${Math.round(maxBytes / 1024)} KB size limit`);
          }
          chunks.push(value);
        }
      }
    } finally {
      clearTimeout(timer);
    }

    const merged = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      merged.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return {
      status: resp.status,
      contentType: resp.headers.get("content-type") || "",
      text: new TextDecoder("utf-8", { fatal: false }).decode(merged),
      finalUrl: safeUrl.toString(),
    };
  }
  throw new Error("Too many redirects");
}

function validateM3u(text: string, contentType: string): { ok: boolean; channels: number; reason?: string } {
  const trimmed = text.trim();
  if (!trimmed) return { ok: false, channels: 0, reason: "Playlist response is empty" };
  if (/^<!doctype html|^<html/i.test(trimmed) || contentType.toLowerCase().includes("text/html")) {
    return { ok: false, channels: 0, reason: "URL returned an HTML page instead of an M3U playlist" };
  }
  const lines = trimmed.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  const hasHeader = lines.some((l) => l.toUpperCase().startsWith("#EXTM3U"));
  let extinfCount = 0;
  let streamUrlCount = 0;
  for (const line of lines) {
    if (line.toUpperCase().startsWith("#EXTINF")) extinfCount++;
    else if (!line.startsWith("#") && /^https?:\/\//i.test(line)) streamUrlCount++;
  }
  if (!hasHeader && extinfCount === 0) {
    return { ok: false, channels: 0, reason: "Missing #EXTM3U / #EXTINF playlist headers" };
  }
  if (streamUrlCount === 0) {
    return { ok: false, channels: 0, reason: "Playlist has no playable http/https stream URLs" };
  }
  return { ok: true, channels: Math.max(extinfCount, streamUrlCount) };
}

async function safeHeadCheck(rawUrl: string): Promise<{ ok: boolean; status: number; bytes: number; error?: string }> {
  let currentUrl = rawUrl;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    const safeUrl = await assertSafeUrl(currentUrl);
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
    let resp: Response;
    try {
      resp = await fetch(safeUrl.toString(), {
        method: "HEAD",
        redirect: "manual",
        signal: controller.signal,
        headers: { "User-Agent": "VinodhamAdminValidator/1.0" },
      });
      if (resp.status === 405 || resp.status === 501) {
        resp = await fetch(safeUrl.toString(), {
          method: "GET",
          redirect: "manual",
          signal: controller.signal,
          headers: { "User-Agent": "VinodhamAdminValidator/1.0", "Range": "bytes=0-0" },
        });
      }
    } catch (err) {
      clearTimeout(timer);
      if (err instanceof DOMException && err.name === "AbortError") {
        return { ok: false, status: 0, bytes: 0, error: "Timeout" };
      }
      return { ok: false, status: 0, bytes: 0, error: "Network error" };
    }
    clearTimeout(timer);

    if (resp.status >= 300 && resp.status < 400) {
      const location = resp.headers.get("location");
      if (!location) return { ok: false, status: resp.status, bytes: 0, error: "Bad redirect" };
      if (hop === MAX_REDIRECTS) return { ok: false, status: resp.status, bytes: 0, error: "Too many redirects" };
      currentUrl = new URL(location, safeUrl).toString();
      continue;
    }

    const len = Number(resp.headers.get("content-length") || "0");
    const ok = resp.status >= 200 && resp.status < 300;
    return { ok, status: resp.status, bytes: len, error: ok ? undefined : `HTTP ${resp.status}` };
  }
  return { ok: false, status: 0, bytes: 0, error: "Too many redirects" };
}

async function validateCloudstream(url: string): Promise<{
  ok: boolean;
  repoName?: string;
  pluginCount: number;
  plugins: Array<{ internalName: string; name: string; status: number; tvTypes: string[]; language: string; pluginUrl: string }>;
  reason?: string;
}> {
  const res = await safeFetchText(url, MAX_JSON_BYTES);
  if (res.status < 200 || res.status >= 300) {
    return { ok: false, pluginCount: 0, plugins: [], reason: `HTTP ${res.status}` };
  }
  let parsed: Record<string, unknown>;
  try {
    parsed = JSON.parse(res.text);
  } catch {
    return { ok: false, pluginCount: 0, plugins: [], reason: "Response is not valid JSON" };
  }

  const pluginMap = new Map<string, { internalName: string; name: string; status: number; tvTypes: string[]; language: string; pluginUrl: string }>();
  const addPluginList = (arr: unknown) => {
    if (!Array.isArray(arr)) return;
    for (const item of arr) {
      if (item && typeof item === "object") {
        const obj = item as Record<string, unknown>;
        const internalName = String(obj.internalName || obj.name || "").trim();
        const name = String(obj.name || internalName).trim();
        const status = Number(obj.status ?? 1);
        const tvTypes = Array.isArray(obj.tvTypes) ? obj.tvTypes.map((t) => String(t).trim()).filter(Boolean) : [];
        const language = String(obj.language || "").trim();
        const pluginUrl = String(obj.url || "").trim();
        if (internalName) pluginMap.set(internalName.toLowerCase(), { internalName, name, status, tvTypes, language, pluginUrl });
      }
    }
  };

  if (Array.isArray(parsed)) {
    addPluginList(parsed);
  } else if (Array.isArray(parsed.pluginLists)) {
    const lists = parsed.pluginLists.slice(0, 6);
    for (const listUrl of lists) {
      if (typeof listUrl !== "string") continue;
      try {
        const listRes = await safeFetchText(listUrl, MAX_JSON_BYTES);
        if (listRes.status >= 200 && listRes.status < 300) {
          addPluginList(JSON.parse(listRes.text));
        }
      } catch {
        // Ignore individual broken sub-list; report whatever succeeded
      }
    }
  } else {
    return { ok: false, pluginCount: 0, plugins: [], reason: "JSON does not contain CloudStream pluginLists" };
  }

  const plugins = Array.from(pluginMap.values()).sort((a, b) => a.name.localeCompare(b.name));
  return {
    ok: plugins.length > 0,
    repoName: typeof parsed.name === "string" ? parsed.name : undefined,
    pluginCount: plugins.length,
    plugins,
    reason: plugins.length === 0 ? "Repository parsed but contained 0 plugins" : undefined,
  };
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: CORS_HEADERS });
  }
  if (req.method !== "POST") {
    return jsonResponse({ ok: false, error: "Method not allowed" }, 405);
  }

  // 1. Verify authenticated admin JWT server-side
  const authHeader = req.headers.get("Authorization") || "";
  const token = authHeader.replace(/^Bearer\s+/i, "").trim();
  if (!token) {
    return jsonResponse({ ok: false, error: "Missing authorization token" }, 401);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") || "";
  const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY") || "";
  if (!supabaseUrl || !supabaseAnonKey) {
    return jsonResponse({ ok: false, error: "Server configuration error" }, 500);
  }

  const supabase = createClient(supabaseUrl, supabaseAnonKey, {
    global: { headers: { Authorization: `Bearer ${token}` } },
  });
  const { data: userData, error: userErr } = await supabase.auth.getUser(token);
  if (userErr || !userData?.user) {
    return jsonResponse({ ok: false, error: "Invalid or expired session" }, 401);
  }
  const role = userData.user.app_metadata?.role;
  if (role !== "admin") {
    return jsonResponse({ ok: false, error: "Admin privileges required" }, 403);
  }

  // 2. Parse and validate request body
  let body: { url?: string; mode?: string; plugins?: string[] };
  try {
    body = await req.json();
  } catch {
    return jsonResponse({ ok: false, error: "Invalid JSON body" }, 400);
  }
  const url = String(body.url || "").trim();
  const mode = String(body.mode || "m3u").toLowerCase();
  if (!url || url.length > 2048) {
    return jsonResponse({ ok: false, error: "A valid URL (max 2048 chars) is required" }, 400);
  }
  if (mode !== "m3u" && mode !== "cloudstream" && mode !== "verify-plugins") {
    return jsonResponse({ ok: false, error: "mode must be 'm3u', 'cloudstream', or 'verify-plugins'" }, 400);
  }

  // 3. Execute SSRF-protected fetch & validation
  try {
    if (mode === "m3u") {
      const res = await safeFetchText(url, MAX_M3U_BYTES);
      if (res.status < 200 || res.status >= 300) {
        return jsonResponse({ ok: false, httpStatus: res.status, error: `HTTP ${res.status}` });
      }
      const check = validateM3u(res.text, res.contentType);
      return jsonResponse({
        ok: check.ok,
        httpStatus: res.status,
        contentType: res.contentType,
        channelCount: check.channels,
        error: check.reason || null,
      });
    } else if (mode === "verify-plugins") {
      const check = await validateCloudstream(url);
      if (!check.ok) {
        return jsonResponse({ ok: false, error: check.reason || "Could not load repository", results: [] });
      }
      const requested = Array.isArray(body.plugins)
        ? body.plugins.map((s) => String(s || "").trim()).filter(Boolean).slice(0, 30)
        : [];
      const byLower = new Map(check.plugins.map((p) => [p.internalName.toLowerCase(), p]));
      const results = await Promise.all(requested.map(async (internalName) => {
        const meta = byLower.get(internalName.toLowerCase());
        if (!meta) {
          return { internalName, ok: false, reason: "Not found in repository (removed or renamed)" };
        }
        if (meta.status === 0) {
          return { internalName: meta.internalName, name: meta.name, ok: false, status: meta.status, tvTypes: meta.tvTypes, reason: "Marked Down (status 0) by repo author" };
        }
        if (!meta.pluginUrl) {
          return { internalName: meta.internalName, name: meta.name, ok: false, status: meta.status, tvTypes: meta.tvTypes, reason: "Missing .cs3 download URL" };
        }
        const head = await safeHeadCheck(meta.pluginUrl);
        return {
          internalName: meta.internalName,
          name: meta.name,
          ok: head.ok,
          status: meta.status,
          httpStatus: head.status,
          tvTypes: meta.tvTypes,
          reason: head.ok ? "Reachable (.cs3 OK)" : (head.error || `HTTP ${head.status}`),
        };
      }));
      const passed = results.filter((r) => r.ok).length;
      return jsonResponse({ ok: passed === results.length && results.length > 0, passed, total: results.length, results });
    } else {
      const check = await validateCloudstream(url);
      return jsonResponse({
        ok: check.ok,
        repoName: check.repoName || null,
        pluginCount: check.pluginCount,
        plugins: check.plugins,
        error: check.reason || null,
      });
    }
  } catch (err) {
    const message = err instanceof Error ? err.message : "URL test failed";
    return jsonResponse({ ok: false, error: message });
  }
});
