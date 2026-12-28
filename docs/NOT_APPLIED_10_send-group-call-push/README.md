# NOT APPLIED — `send-group-call-push` Edge Function

Rings people invited to a **group call** when their app is closed. Not deployed. Needs
`NOT_APPLIED_09_group_calls.sql` and `webapp/server-changes/NOT_APPLIED_09d_group_calls_ring_once.sql`
applied first and Skreet's approval.

## What it does
`POST { call_id }` with the inviter's JWT (the caller must be `joined` in a call that hasn't ended).
For everyone **the caller invited** who is still `invited` (within 45 s) and hasn't been rung for this
invite yet (`pushed_at`), all at the same time, after the same checks as `send-voip-push`
(not blocked either way; the callee's `allowCalls` / `notifications.calls` / `notifications.push`
not off), it reads **only `group_call_devices`** for that user and:

| platform | action |
|---|---|
| `ios` | APNs **VoIP** push to that install's `voip_token` (topic `<APNS_BUNDLE_ID>.voip`). Same provider-token cache (`apns_token_cache`), expired-token retry and sandbox/production fallback as `send-voip-push`. A 410 clears that install's `voip_token`. |
| `android` | Nothing sent: Android rings from its always-ready service (polling). A clearly marked **OPTIONAL FCM WAKE-UP** block shows where an FCM data message would go later. |
| `web` | Nothing sent: rings while open. |

It never reads `push_tokens` and never calls `send-voip-push`, so **iPhone build 1.0 can't receive
it** (1.0 shows any VoIP push as a 1-on-1 call — see GROUP_CALLS_SPEC.md §0).

## iOS VoIP payload (what the iPhone build must handle)
```json
{
  "type": "group_call",
  "kind": "group",
  "group_call_id": "<UPPERCASE UUID>",
  "caller_id": "<inviter user id>",
  "caller_name": "Ana",
  "video": true,
  "participants": ["Chloe"]
}
```
`participants` is the others on the call, without the caller and without the person being rung, so the
iPhone's "Ana + 1" is right. Names are cut at 60 characters (Apple refuses messages over 5 KB).
- In `pushRegistry(_:didReceiveIncomingPushWith:)`, check `type == "group_call"` **first**, report a
  CallKit call (new UUID, caller name, `hasVideo = video`), and on Answer join the group call
  (`set_group_call_state('joined')`, then offer to everyone joined). Never treat it as 1-on-1.
- There is intentionally **no `call_id`** key.

## Response
`{ sent: boolean, results: [{ user_id, platform, sent, status?, reason? }] }`

No `device_id`: whoever knows a phone's id can register it, so it only appears in the server log.

## To deploy (after approval)
```bash
mkdir -p supabase/functions/send-group-call-push
cp docs/NOT_APPLIED_10_send-group-call-push/index.ts supabase/functions/send-group-call-push/index.ts
supabase functions deploy send-group-call-push --project-ref tbjsaubpwyloyjpiibbr
```
It imports `../_shared_cors.ts`, so it must sit next to the other functions (CLI deploy, not the
dashboard editor). Secrets: the existing `APNS_KEY_P8`, `APNS_KEY_ID`, `APNS_TEAM_ID`,
`APNS_BUNDLE_ID`, `APNS_ENV` — nothing new.

## Checked
`node webapp/scripts/group-push.mjs`: 36 of 36 in Deno 2.9 (`supabase-js` 2.45.4, `jose` 5.9.6) against a
throwaway Postgres and a pretend Apple server over HTTP/2 that checks the pass, topic, push type and size.
`deno check` and `deno lint` clean. **UNTESTED:** the real Apple server, a real iPhone, a real Supabase project.

A phone that fails (Apple silent for 8 s, or unreachable) doesn't stop the others. If nobody's phone took the
ring, the next request may ring that person again. A check that can't be read (block list, settings) means no ring.
