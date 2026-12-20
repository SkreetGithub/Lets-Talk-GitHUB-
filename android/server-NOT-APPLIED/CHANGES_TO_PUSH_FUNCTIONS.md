# NOT APPLIED — proposed changes so iPhone ⇄ Android calls/messages ring when the app is closed

Nothing in this folder has been run or deployed. Production is unchanged.

## 1. Database (`supabase_migration_v11_android_push_tokens.sql`)
Allows `push_tokens.kind = 'fcm'` (today only `apns` / `voip`).

## 2. `send-voip-push` (calls)
After the existing block / "calls muted" checks, before looking up the `voip` token, add:

```ts
import { sendFcm } from "../_fcm.ts";   // copy android/server-NOT-APPLIED/fcm.ts to supabase/functions/_fcm.ts
// ...
const { data: fcm } = await admin.from("push_tokens").select("token")
  .eq("user_id", callee_id).eq("kind", "fcm").maybeSingle();
if (fcm) {
  const r = await sendFcm(fcm.token, {
    type: "call", call_id, caller_id: user.id, caller_name: String(caller_name ?? ""), video: video ? "1" : "0",
  }, 0);
  if (r.unregistered) await admin.from("push_tokens").delete().eq("user_id", callee_id).eq("kind", "fcm");
  if (!tok) return new Response(JSON.stringify({ sent: r.sent, status: r.status }), { headers: corsHeaders });
}
```
(The rest of the function — the APNs VoIP push to iPhones — stays exactly as it is.)

## 3. `send-message-push` (messages)
Same idea: after the receiver's settings check and the translated `body` is built, if the receiver
has an `fcm` token send `{ type: "message", message_id, chat_id, sender_id, title: sender name, body }`.

## 4. Secret
`FCM_SERVICE_ACCOUNT_JSON` — from a Firebase project for package `com.upappllc.lettalk`.

## 5. Android app side (not built yet, because it needs the Firebase project)
- Add `google-services.json` + the `com.google.gms.google-services` Gradle plugin and
  `firebase-messaging`.
- A `FirebaseMessagingService` that saves the token (`push_tokens` upsert, kind `fcm`) and, for
  `type=call`, calls `CallManager.onIncomingPush(call_id)` + shows the full-screen call notification
  (`IncomingCallNotifier`), for `type=message` posts a normal notification.
- Optional: Android `ConnectionService` (self-managed) so calls show in the system call UI and
  Bluetooth/car controls work.
