// NOT APPLIED / NOT DEPLOYED. Copy to supabase/functions/send-group-call-push/index.ts after approval.
//
// POST { call_id } with the inviter's JWT -> rings every participant of that group call who is
// still `invited`, on the installs registered in `group_call_devices` (group-capable builds only).
//
// Why a separate function (docs/GROUP_CALLS_SPEC.md §0, §4): iPhone build 1.0 reports EVERY VoIP
// push to CallKit as a 1-on-1 call. Group rings therefore never use `push_tokens` or
// `send-voip-push`; they go only to the per-install tokens in `group_call_devices`, which old
// builds never write. The payload has NO `call_id` key, so even a mis-routed old build can't
// match it to a 1-on-1 `calls` row.
//
// Secrets: the same APNs secrets as send-voip-push (APNS_KEY_P8, APNS_KEY_ID, APNS_TEAM_ID,
// APNS_BUNDLE_ID, APNS_ENV). Reuses the shared provider-token cache (apns_token_cache).
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";
import { SignJWT, importPKCS8 } from "https://esm.sh/jose@5";
import { corsHeaders } from "../_shared_cors.ts";

const INVITE_MAX_AGE_MS = 45_000;

type Device = { device_id: string; user_id: string; platform: "ios" | "android" | "web"; voip_token: string | null; push_token: string | null };
type Result = { user_id: string; device_id: string; platform: string; sent: boolean; reason?: string; status?: number };
type Member = { user_id: string; state: string; invited_at: string };
type CalleeSettings = { privacy?: { allowCalls?: boolean }; notifications?: { calls?: boolean; push?: boolean } };
type ProfileRow = { id: string; name: string; settings: CalleeSettings | null };

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  try {
    const userClient = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_ANON_KEY")!,
      { global: { headers: { Authorization: req.headers.get("Authorization") ?? "" } } });
    const { data: { user } } = await userClient.auth.getUser();
    if (!user) return json({ error: "unauthorized" }, 401);
    const me = user.id.toLowerCase();

    const body = await req.json().catch(() => ({}));
    const call_id = (body as { call_id?: unknown }).call_id;
    if (!call_id || typeof call_id !== "string") return json({ error: "call_id required" }, 400);

    const admin = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);

    // The caller must be JOINED in a call that hasn't ended.
    const { data: call } = await admin.from("group_calls").select("id, host_id, kind, ended_at").eq("id", call_id).maybeSingle();
    if (!call || call.ended_at) return json({ sent: false, reason: "call not active" });
    const { data: members } = await admin.from("group_call_participants").select("user_id, state, invited_at").eq("call_id", call_id);
    const all = (members ?? []) as Member[];
    if (!all.some((m) => m.user_id === me && m.state === "joined")) return json({ error: "not in this call" }, 403);

    // Who to ring: invited (not yet ringing/answered) within the 45 s ring window.
    const now = Date.now();
    const targets = all.filter((m) => m.user_id !== me && m.state === "invited" && now - new Date(m.invited_at).getTime() < INVITE_MAX_AGE_MS)
      .map((m) => m.user_id);
    if (!targets.length) return json({ sent: false, reason: "nobody to ring", results: [] });

    // Names for the incoming-call screen.
    const ids = [...new Set(all.map((m) => m.user_id))];
    const { data: profiles } = await admin.from("profiles").select("id, name, settings").in("id", ids);
    const byId = new Map(((profiles ?? []) as ProfileRow[]).map((p) => [p.id, p]));
    const callerName = byId.get(me)?.name ?? "Let Talk";
    const participantNames = all.filter((m) => m.user_id !== me && ["joined", "invited", "ringing"].includes(m.state))
      .map((m) => byId.get(m.user_id)?.name ?? "Let Talk user");

    const results: Result[] = [];
    let jwt: string | null = null;

    for (const target of targets) {
      // Same checks as send-voip-push: not blocked (either way) and the callee's own settings.
      const { data: blocked } = await admin.from("blocks").select("blocker_id")
        .or(`and(blocker_id.eq.${target},blocked_id.eq.${me}),and(blocker_id.eq.${me},blocked_id.eq.${target})`).limit(1);
      if (blocked?.length) { results.push({ user_id: target, device_id: "-", platform: "-", sent: false, reason: "blocked" }); continue; }
      const s: CalleeSettings = byId.get(target)?.settings ?? {};
      if (s.privacy?.allowCalls === false || s.notifications?.calls === false || s.notifications?.push === false) {
        results.push({ user_id: target, device_id: "-", platform: "-", sent: false, reason: "calls muted by callee" });
        continue;
      }

      // ONLY group-capable installs (never push_tokens).
      const { data: devices } = await admin.from("group_call_devices")
        .select("device_id, user_id, platform, voip_token, push_token").eq("user_id", target);

      for (const d of (devices ?? []) as Device[]) {
        if (d.platform === "ios") {
          if (!d.voip_token) { results.push({ user_id: target, device_id: d.device_id, platform: "ios", sent: false, reason: "no voip token" }); continue; }
          const p8 = (Deno.env.get("APNS_KEY_P8") ?? "").replace(/\\n/g, "\n").trim();
          if (!p8) { results.push({ user_id: target, device_id: d.device_id, platform: "ios", sent: false, reason: "apns not configured" }); continue; }
          const keyId = Deno.env.get("APNS_KEY_ID")!.trim(), teamId = Deno.env.get("APNS_TEAM_ID")!.trim();
          jwt ??= await providerToken(admin, p8, keyId, teamId);
          // iOS VoIP payload (spec §4). New iPhone builds branch on type == "group_call" FIRST.
          // No `call_id` key on purpose.
          const payload = {
            type: "group_call",
            kind: "group",
            group_call_id: call.id,
            caller_id: me,
            caller_name: callerName,
            video: call.kind === "video",
            participants: participantNames,
          };
          let r = await apns(d.voip_token, jwt, payload, primaryHost());
          let reason = r.ok ? "" : await r.text();
          if (r.status === 403 && reason.includes("ExpiredProviderToken")) {
            jwt = await providerToken(admin, p8, keyId, teamId, true);
            r = await apns(d.voip_token, jwt, payload, primaryHost());
            reason = r.ok ? "" : await r.text();
          }
          if (r.status === 400 && reason.includes("BadDeviceToken")) {
            r = await apns(d.voip_token, jwt, payload, otherHost());
            reason = r.ok ? "" : await r.text();
          }
          if (r.status === 410) {
            // This install's token is dead: clear it (the app re-registers on next launch).
            await admin.from("group_call_devices").update({ voip_token: null }).eq("device_id", d.device_id);
          }
          console.log(`group push call=${call.id} to=${target} device=${d.device_id} status=${r.status} ${reason}`);
          results.push({ user_id: target, device_id: d.device_id, platform: "ios", sent: r.ok, status: r.status, reason: reason || undefined });
        } else if (d.platform === "android") {
          // ====================================================================================
          // ANDROID — no FCM in Let Talk yet. The Android app's always-ready (foreground) service
          // polls group_call_participants (spec §2) and rings on its own, so nothing is sent here.
          //
          // >>> OPTIONAL FCM WAKE-UP (later, only after approval) <<<
          // if (d.push_token) send a high-priority DATA message (not a notification), FCM HTTP v1:
          //   POST https://fcm.googleapis.com/v1/projects/<PROJECT_ID>/messages:send
          //   { "message": { "token": d.push_token, "android": { "priority": "HIGH", "ttl": "45s" },
          //     "data": { "type": "group_call", "group_call_id": call.id, "caller_name": callerName,
          //               "video": call.kind === "video" ? "1" : "0" } } }
          // using an OAuth token minted from a service-account secret (FCM_SERVICE_ACCOUNT_JSON).
          // ====================================================================================
          results.push({ user_id: target, device_id: d.device_id, platform: "android", sent: false, reason: "android rings via its always-ready service" });
        } else {
          // Web: rings only while Let Talk is open (web push is a separate proposal).
          results.push({ user_id: target, device_id: d.device_id, platform: "web", sent: false, reason: "web rings in-app" });
        }
      }
    }

    return json({ sent: results.some((r) => r.sent), results });
  } catch (e) {
    return json({ error: String(e) }, 500);
  }
});

function primaryHost() { return Deno.env.get("APNS_ENV") === "production" ? "api.push.apple.com" : "api.sandbox.push.apple.com"; }
function otherHost() { return primaryHost() === "api.push.apple.com" ? "api.sandbox.push.apple.com" : "api.push.apple.com"; }

function apns(token: string, jwt: string, payload: unknown, host: string) {
  return fetch(`https://${host}/3/device/${token}`, {
    method: "POST",
    headers: {
      authorization: `bearer ${jwt}`,
      "apns-topic": `${Deno.env.get("APNS_BUNDLE_ID")}.voip`,
      "apns-push-type": "voip", "apns-priority": "10", "apns-expiration": "0",
    },
    body: JSON.stringify(payload),
  });
}

// Same provider-token cache as send-voip-push / send-message-push (apns_token_cache, 50 min):
// Apple refuses a new token more often than every 20 minutes.
// deno-lint-ignore no-explicit-any
async function providerToken(admin: any, p8: string, keyId: string, teamId: string, forceNew = false): Promise<string> {
  if (!forceNew) {
    const { data } = await admin.from("apns_token_cache").select("jwt, issued_at").eq("key_id", keyId).maybeSingle();
    if (data && Date.now() - new Date(data.issued_at).getTime() < 50 * 60 * 1000) return data.jwt;
  }
  const key = await importPKCS8(p8, "ES256");
  const jwt = await new SignJWT({}).setProtectedHeader({ alg: "ES256", kid: keyId }).setIssuer(teamId).setIssuedAt().sign(key);
  await admin.from("apns_token_cache").upsert({ key_id: keyId, jwt, issued_at: new Date().toISOString() });
  return jwt;
}

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { ...corsHeaders, "Content-Type": "application/json" } });
}
