// NOT APPLIED / NOT DEPLOYED. Copy to supabase/functions/send-group-call-push/index.ts after approval.
//
// POST { call_id } with the inviter's JWT -> rings everyone the caller invited to that group call who is
// still `invited` and hasn't been rung yet, on the installs registered in `group_call_devices` (group-capable builds only).
//
// Why a separate function (docs/GROUP_CALLS_SPEC.md §0, §4): iPhone build 1.0 reports EVERY VoIP
// push to CallKit as a 1-on-1 call. Group rings therefore never use `push_tokens` or
// `send-voip-push`; they go only to the per-install tokens in `group_call_devices`, which old
// builds never write. The payload has NO `call_id` key, so even a mis-routed old build can't
// match it to a 1-on-1 `calls` row.
//
// Needs NOT_APPLIED_09_group_calls.sql and webapp/server-changes/NOT_APPLIED_09d_group_calls_ring_once.sql first.
// The apps list a phone with NOT_APPLIED_09e_group_calls_shared_phone.sql.
// Tested by webapp/scripts/group-push.mjs (real Deno, throwaway database, pretend Apple server).
//
// Secrets: the same APNs secrets as send-voip-push (APNS_KEY_P8, APNS_KEY_ID, APNS_TEAM_ID,
// APNS_BUNDLE_ID, APNS_ENV). Reuses the shared provider-token cache (apns_token_cache).
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";
import { SignJWT, importPKCS8 } from "https://esm.sh/jose@5";
import { corsHeaders } from "../_shared_cors.ts";

const INVITE_MAX_AGE_MS = 45_000;
const APPLE_TIMEOUT_MS = 8_000;

type Device = { device_id: string; user_id: string; platform: "ios" | "android" | "web"; voip_token: string | null; push_token: string | null };
// No device_id here: this goes back to the caller, and a phone's id is what lets it be registered (NOT_APPLIED_09e).
type Result = { user_id: string; platform: string; sent: boolean; reason?: string; status?: number };
type Member = { user_id: string; state: string; invited_at: string; invited_by: string | null; pushed_at: string | null };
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
    const call = must(await admin.from("group_calls").select("id, host_id, kind, ended_at").eq("id", call_id).maybeSingle());
    if (!call || call.ended_at) return json({ sent: false, reason: "call not active" });
    const all = must(await admin.from("group_call_participants").select("user_id, state, invited_at, invited_by, pushed_at").eq("call_id", call_id)) as Member[];
    if (!all.some((m) => m.user_id === me && m.state === "joined")) return json({ error: "not in this call" }, 403);

    // Who to ring: people THIS caller invited, not yet ringing/answered, within the 45 s ring window, and not already
    // rung for this invite (adding a third person must not ring the second one again).
    const now = Date.now();
    const targets = all.filter((m) => m.user_id !== me && m.invited_by === me && m.state === "invited" &&
      now - time(m.invited_at) < INVITE_MAX_AGE_MS && !(m.pushed_at && time(m.pushed_at) >= time(m.invited_at)));
    if (!targets.length) return json({ sent: false, reason: "nobody to ring", results: [] });

    // Names for the incoming-call screen.
    const ids = [...new Set(all.map((m) => m.user_id))];
    const profiles = must(await admin.from("profiles").select("id, name, settings").in("id", ids)) as ProfileRow[];
    const byId = new Map(profiles.map((p) => [p.id, p]));
    const callerName = short(byId.get(me)?.name ?? "Let Talk");

    // One provider token for the whole request; if Apple says it expired, one new one for everybody.
    const p8 = (Deno.env.get("APNS_KEY_P8") ?? "").replace(/\\n/g, "\n").trim();
    const keyId = (Deno.env.get("APNS_KEY_ID") ?? "").trim(), teamId = (Deno.env.get("APNS_TEAM_ID") ?? "").trim();
    const configured = !!(p8 && keyId && teamId);
    let first: Promise<string> | undefined, renewed: Promise<string> | undefined;
    const token = () => renewed ?? (first ??= providerToken(admin, p8, keyId, teamId));
    const renew = () => (renewed ??= providerToken(admin, p8, keyId, teamId, true));

    const ringPhone = async (d: Device, voipToken: string, payload: unknown): Promise<Result> => {
      const base = { user_id: d.user_id, platform: "ios" };
      try {
        let r = await apns(voipToken, await token(), payload, primaryHost());
        if (r.status === 403 && r.reason.includes("ExpiredProviderToken")) r = await apns(voipToken, await renew(), payload, primaryHost());
        // A TestFlight/App Store build has a production token, an Xcode build a sandbox one.
        if (r.status === 400 && r.reason.includes("BadDeviceToken")) r = await apns(voipToken, await token(), payload, otherHost());
        if (r.status === 410) {
          // This install's token is dead: clear it (the app re-registers on next launch), unless it was just replaced.
          await admin.from("group_call_devices").update({ voip_token: null }).eq("device_id", d.device_id).eq("voip_token", voipToken);
        }
        console.log(`group push call=${call!.id} to=${d.user_id} device=${d.device_id} status=${r.status} ${r.reason}`);
        return { ...base, sent: r.status === 200, status: r.status, reason: r.reason || undefined };
      } catch (e) {
        // Apple unreachable or silent for this phone: the others must still ring.
        console.log(`group push call=${call!.id} to=${d.user_id} device=${d.device_id} failed: ${(e as Error)?.name}`);
        return { ...base, sent: false, reason: "apple not reachable" };
      }
    };

    const ringPerson = async (m: Member): Promise<Result[]> => {
      const target = m.user_id, no = (reason: string): Result[] => [{ user_id: target, platform: "-", sent: false, reason }];
      // Same checks as send-voip-push: not blocked (either way) and the callee's own settings. If a check can't be read, don't ring.
      const blocks = must(await admin.from("blocks").select("blocker_id, blocked_id").in("blocker_id", [me, target]).in("blocked_id", [me, target])) as { blocker_id: string; blocked_id: string }[];
      if (blocks.some((b) => b.blocker_id !== b.blocked_id)) return no("blocked");
      const s: CalleeSettings = byId.get(target)?.settings ?? {};
      if (s.privacy?.allowCalls === false || s.notifications?.calls === false || s.notifications?.push === false) return no("calls muted by callee");

      // ONLY group-capable installs (never push_tokens).
      const devices = must(await admin.from("group_call_devices").select("device_id, user_id, platform, voip_token, push_token").eq("user_id", target)) as Device[];
      const results: Result[] = [], phones = new Map<string, Device>();
      for (const d of devices) {
        const skip = (reason: string) => results.push({ user_id: target, platform: d.platform, sent: false, reason });
        if (d.platform === "ios") {
          if (!d.voip_token) skip("no voip token");
          else if (!configured) skip("apns not configured");
          else if (phones.has(d.voip_token)) skip("same phone listed twice");
          else phones.set(d.voip_token, d);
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
          skip("android rings via its always-ready service");
        } else skip("web rings in-app"); // Web: rings only while Let Talk is open (web push is a separate proposal).
      }
      if (!phones.size) return results;

      // Take this ring: only one request can, and only while the invite is still unanswered.
      const mark = (at: string | null, was: string | null) => {
        const q = admin.from("group_call_participants").update({ pushed_at: at }).eq("call_id", call!.id).eq("user_id", target);
        return was === null ? q.is("pushed_at", null) : q.eq("pushed_at", was);
      };
      const taken = must(await mark(new Date(Math.max(Date.now(), time(m.invited_at) + 1)).toISOString(), m.pushed_at)
        .eq("state", "invited").eq("invited_at", m.invited_at).select("pushed_at")) as { pushed_at: string }[];
      if (!taken.length) return [...results, ...no("already rung or answered")];

      // iOS VoIP payload (spec §4). New iPhone builds branch on type == "group_call" FIRST. No `call_id` key on purpose.
      // `participants` = the others on the call besides the caller and the person being rung.
      const payload = {
        type: "group_call",
        kind: "group",
        group_call_id: call!.id,
        caller_id: me,
        caller_name: callerName,
        video: call!.kind === "video",
        participants: all.filter((o) => o.user_id !== me && o.user_id !== target && ["joined", "invited", "ringing"].includes(o.state))
          .map((o) => short(byId.get(o.user_id)?.name ?? "Let Talk user")),
      };
      const rung = await Promise.all([...phones].map(([t, d]) => ringPhone(d, t, payload)));
      // Nothing got through: let the next try ring.
      if (!rung.some((r) => r.sent)) await mark(null, taken[0].pushed_at);
      return [...results, ...rung];
    };

    // Everyone at the same time, and one person's trouble never stops the others.
    const results = (await Promise.all(targets.map((m) => ringPerson(m).catch((e): Result[] => {
      console.log(`group push call=${call!.id} to=${m.user_id} failed: ${(e as Error)?.message}`);
      return [{ user_id: m.user_id, platform: "-", sent: false, reason: "server error" }];
    })))).flat();

    return json({ sent: results.some((r) => r.sent), results });
  } catch (e) {
    console.log(`group push failed: ${(e as Error)?.message}`);
    return json({ error: "server error" }, 500);
  }
});

/** The rows, or an error: a check that couldn't be read must never count as "nothing found". */
function must<T>(r: { data: T; error: { message: string } | null }): T {
  if (r.error) throw new Error(r.error.message);
  return r.data;
}
function time(at: string) { return new Date(at).getTime(); }
/** Apple refuses messages over 5 KB. */
function short(name: string) { const c = [...name]; return c.length > 60 ? c.slice(0, 60).join("") + "…" : name; }

function primaryHost() { return Deno.env.get("APNS_ENV") === "production" ? "api.push.apple.com" : "api.sandbox.push.apple.com"; }
function otherHost() { return primaryHost() === "api.push.apple.com" ? "api.sandbox.push.apple.com" : "api.push.apple.com"; }

async function apns(token: string, jwt: string, payload: unknown, host: string): Promise<{ status: number; reason: string }> {
  const r = await fetch(`https://${host}/3/device/${token}`, {
    method: "POST",
    headers: {
      authorization: `bearer ${jwt}`,
      "apns-topic": `${Deno.env.get("APNS_BUNDLE_ID")}.voip`,
      "apns-push-type": "voip", "apns-priority": "10", "apns-expiration": "0",
    },
    body: JSON.stringify(payload),
    signal: AbortSignal.timeout(APPLE_TIMEOUT_MS),
  });
  return { status: r.status, reason: r.ok ? "" : await r.text() };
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
