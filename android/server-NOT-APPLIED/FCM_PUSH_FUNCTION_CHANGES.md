# NOT APPLIED — optional Google push wake-up for Android in the two push functions

Nothing here has been run or deployed. Production is unchanged. Supabase stays the only backend:
Google (FCM) only carries a tiny "wake up" message with an ID; the phone then reads the real call or
message from Supabase. Nothing is stored in Firebase.

Files: `supabase_migration_v12_android_fcm_tokens.sql` (allow `push_tokens.kind = 'fcm'`) and
`fcm_sender.ts` (copy to `supabase/functions/_fcm.ts`; FCM HTTP v1 API, secret `FCM_SERVICE_ACCOUNT_JSON`).

## send-voip-push (calls)
After the existing block / "calls muted" checks, before the `voip` token lookup:

```ts
import { sendFcm } from "../_fcm.ts";
// ...
const { data: fcm } = await admin.from("push_tokens").select("token")
  .eq("user_id", callee_id).eq("kind", "fcm").maybeSingle();
if (fcm) {
  const r = await sendFcm(fcm.token, { type: "call", call_id }, 0);   // ttl 0: a late ring is useless
  if (r.unregistered) await admin.from("push_tokens").delete().eq("user_id", callee_id).eq("kind", "fcm");
  if (!tok) return new Response(JSON.stringify({ sent: r.sent, status: r.status }), { headers: corsHeaders });
}
```
(The APNs VoIP push to iPhones below it stays exactly as it is. Note `tok` is looked up after this
block today, so move the `voip` lookup above it or check `fcm` first and fall through.)

## send-message-push (messages)
After the receiver's mute settings check, before the `apns` token lookup:

```ts
const { data: fcm } = await admin.from("push_tokens").select("token")
  .eq("user_id", message.receiver_id).eq("kind", "fcm").maybeSingle();
if (fcm) {
  const r = await sendFcm(fcm.token, { type: "message", message_id: message.id, chat_id: message.chat_id }, 3600);
  if (r.unregistered) await admin.from("push_tokens").delete().eq("user_id", message.receiver_id).eq("kind", "fcm");
}
```
(Message text is NOT sent through Google; the Android app fetches it from Supabase.)
