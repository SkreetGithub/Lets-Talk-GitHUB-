// =====================================================================================
// NOT DEPLOYED. Proposed shared helper for send-voip-push and send-message-push, so they can
// also reach Android phones (push_tokens.kind = 'fcm'). Needs Skreet's approval + a Firebase
// project before it is copied into supabase/functions and deployed.
// =====================================================================================
//
// Secret needed (supabase secrets set):
//   FCM_SERVICE_ACCOUNT_JSON  - the Firebase project's service-account key (JSON), with the
//                               "Firebase Cloud Messaging API (V1)" enabled.
//
// Android expects DATA-ONLY messages (no "notification" block) so the app's
// FirebaseMessagingService always runs and can ring with a full-screen call screen:
//   call:    { type: "call", call_id, caller_id, caller_name, video: "1"|"0" }  priority HIGH, ttl 0
//   message: { type: "message", message_id, chat_id }                             priority HIGH
// Only IDs travel through Google; the app reads the call/message itself from Supabase.
import { SignJWT, importPKCS8 } from "https://esm.sh/jose@5";

let cached: { token: string; exp: number; project: string } | null = null;

async function accessToken(): Promise<{ token: string; project: string } | null> {
  const raw = Deno.env.get("FCM_SERVICE_ACCOUNT_JSON");
  if (!raw) return null;
  if (cached && cached.exp > Date.now() + 60_000) return cached;
  const sa = JSON.parse(raw);
  const key = await importPKCS8(String(sa.private_key).replace(/\\n/g, "\n"), "RS256");
  const now = Math.floor(Date.now() / 1000);
  const assertion = await new SignJWT({ scope: "https://www.googleapis.com/auth/firebase.messaging" })
    .setProtectedHeader({ alg: "RS256", typ: "JWT" })
    .setIssuer(sa.client_email).setSubject(sa.client_email)
    .setAudience("https://oauth2.googleapis.com/token")
    .setIssuedAt(now).setExpirationTime(now + 3600)
    .sign(key);
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
  });
  if (!r.ok) return null;
  const j = await r.json();
  cached = { token: j.access_token, exp: Date.now() + (j.expires_in ?? 3600) * 1000, project: sa.project_id };
  return cached;
}

/** Sends a data-only FCM message. Returns { sent, status, unregistered }. */
export async function sendFcm(token: string, data: Record<string, string>, ttlSeconds = 0) {
  const auth = await accessToken();
  if (!auth) return { sent: false, status: 0, unregistered: false, reason: "fcm not configured" };
  const r = await fetch(`https://fcm.googleapis.com/v1/projects/${auth.project}/messages:send`, {
    method: "POST",
    headers: { Authorization: `Bearer ${auth.token}`, "Content-Type": "application/json" },
    body: JSON.stringify({ message: { token, data, android: { priority: "HIGH", ttl: `${ttlSeconds}s` } } }),
  });
  const text = r.ok ? "" : await r.text();
  return { sent: r.ok, status: r.status, unregistered: r.status === 404 || text.includes("UNREGISTERED"), reason: text.slice(0, 200) };
}
