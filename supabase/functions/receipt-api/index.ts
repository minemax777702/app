import { createClient } from "npm:@supabase/supabase-js@2.57.4";

const reply = (status: number, body: Record<string, unknown>) =>
  Response.json(body, { status, headers: { "Cache-Control": "no-store" } });
const options = { auth: { persistSession: false, autoRefreshToken: false } };
const pick = (obj: Record<string, unknown>, fields: string[]) =>
  Object.fromEntries(fields.filter(k => ["string", "number"].includes(typeof obj[k])).map(k => [k, obj[k]]));

Deno.serve(async (req) => {
  if (req.method !== "POST") return reply(405, { error: "method" });
  try {
    const jwt = req.headers.get("Authorization")?.match(/^Bearer ([^\s]+)$/i)?.[1];
    if (!jwt) return reply(401, { error: "auth" });
    const url = Deno.env.get("SUPABASE_URL")!;
    const server = createClient(url, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, options);
    const caller = createClient(url, Deno.env.get("SUPABASE_ANON_KEY")!, {
      ...options, global: { headers: { Authorization: "Bearer " + jwt } }
    });
    const { data: auth, error: authError } = await server.auth.getUser(jwt);
    if (authError || !auth.user?.id || !auth.user.email_confirmed_at) return reply(401, { error: "auth" });
    const { data: session, error: sessionError } = await caller.rpc("buylist_session_valid");
    if (sessionError || session !== true) return reply(401, { error: "auth" });
    const { data: profile, error: profileError } = await server.from("profiles").select("role,active").eq("id", auth.user.id).single();
    if (profileError || profile?.active !== true) return reply(403, { error: "forbidden" });
    const raw = await req.text();
    if (raw.length > 4096) return reply(400, { error: "validation" });
    const body = JSON.parse(raw);
    if (body.action === "save" || body.action === "remove") {
      if (profile.role !== "admin") return reply(403, { error: "forbidden" });
      if (body.action === "remove") {
        const { error } = await server.from("receipt_api_config").delete().eq("id", true);
        return error ? reply(500, { error: "database" }) : reply(200, { configured: false });
      }
      const token = typeof body.token === "string" ? body.token.trim() : "";
      if (!token || token.length > 1024 || /[\r\n\u0000]/.test(token)) return reply(400, { error: "validation" });
      const { error } = await server.from("receipt_api_config").upsert({ id: true, token, updated_by: auth.user.id, updated_at: new Date().toISOString() });
      return error ? reply(500, { error: "database" }) : reply(200, { configured: true });
    }
    if (body.action === "status") {
      const { data, error } = await server.from("receipt_api_config").select("id").eq("id", true).maybeSingle();
      return error ? reply(500, { error: "database" }) : reply(200, { configured: data !== null });
    }
    if (body.action !== "fetch") return reply(400, { error: "validation" });
    const qr = typeof body.qr === "string" ? body.qr.trim() : "";
    const fields = new URLSearchParams(qr);
    const keys = [...fields.keys()];
    if (qr.length < 30 || qr.length > 300 || keys.length !== 6 || new Set(keys).size !== 6 ||
        !["t","s","fn","i","fp","n"].every(k => fields.has(k)) || fields.get("n") !== "1" ||
        !/^\d{8}T\d{4}(?:\d{2})?$/.test(fields.get("t")!) ||
        !/^\d{1,10}(?:\.\d{1,2})?$/.test(fields.get("s")!) ||
        !["fn","i","fp"].every(k => /^\d{1,20}$/.test(fields.get(k)!))) return reply(400, { error: "validation" });
    const { data: config, error: configError } = await server.from("receipt_api_config").select("token").eq("id", true).maybeSingle();
    if (configError) return reply(500, { error: "database" });
    if (!config?.token) return reply(409, { error: "not_configured" });
    const { data: permitted, error: limitError } = await server.rpc("receipt_api_take_request", { p_user: auth.user.id });
    if (limitError) return reply(500, { error: "database" });
    if (permitted !== true) return reply(429, { error: "rate_limit" });
    const upstream = await fetch("https://proverkacheka.com/api/v1/check/get", {
      method: "POST", redirect: "error", signal: AbortSignal.timeout(35000),
      headers: { "Content-Type": "application/x-www-form-urlencoded", "Accept": "application/json" },
      body: new URLSearchParams({ qrraw: qr, token: config.token })
    });
    if (upstream.status === 429) return reply(429, { error: "rate_limit" });
    if (!upstream.ok || !upstream.body) return reply(502, { error: "upstream" });
    const reader = upstream.body.getReader();
    const decoder = new TextDecoder();
    let size = 0, result = "";
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        size += value.length;
        if (size > 2000000) { await reader.cancel(); return reply(502, { error: "response_size" }); }
        result += decoder.decode(value, { stream: true });
      }
      result += decoder.decode();
    } finally { reader.releaseLock(); }
    const parsed = JSON.parse(result);
    if (String(parsed.code) !== "1") return reply(200, { code: ["401","403","429"].includes(String(parsed.code)) ? String(parsed.code) : "2" });
    const bodyData = parsed.data?.json ?? parsed.json ?? parsed.data ?? parsed;
    const receipt = bodyData.document?.receipt ?? bodyData.receipt ?? bodyData;
    if (!receipt || !Array.isArray(receipt.items) || receipt.items.length > 1000) return reply(502, { error: "invalid_receipt" });
    const clean = { ...pick(receipt, ["fiscalDriveNumber","fiscalDocumentNumber","fiscalSign","operationType","dateTime","user","totalSum"]),
      items: receipt.items.map((item: Record<string, unknown>) => pick(item, ["name","itemsQuantityMeasure","measure","measurementUnit","quantity","price","sum","gtin","ean","barcode"])) };
    return reply(200, { code: 1, data: { json: clean } });
  } catch (_) { return reply(500, { error: "server" }); }
});
