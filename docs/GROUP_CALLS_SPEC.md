# Let Talk group calls — shared spec (v1)

Status: **draft for implementation**. Desktop/web builds first (branch `web/desktop-app`);
Android and iPhone follow this document. Database changes are in
`docs/NOT_APPLIED_09_group_calls.sql` and are **not applied** until Skreet approves.

Up to **4 people**, voice or video, **mesh WebRTC** (every person connects to every other
person; no media server). Live translation works per speaker.

---

## 0. Non-negotiables

1. **1-on-1 calls do not change.** `calls`, `call_signals`, `push_tokens`, the
   `"subtitles"` data channel, and the `video` / `lang` / `subtitle` packets keep their exact
   meaning. Group calls use **new tables, new functions and new packet types only**.
2. **iPhone build 1.0 must never see a group call.** Verified in `CallKitManager.swift`
   (origin/main): `pushRegistry(_:didReceiveIncomingPushWith:)` reports **every** VoIP push to
   CallKit as a 1-on-1 call, using `call_id` / `caller_name` / `video` and ignoring any type
   field. Answering it calls `WebRTCCallManager.answerCall(callId:)`, which updates the
   `calls` row with that id. So a group push to an old build would ring a **bogus call** that
   fails when answered. Therefore:
   - Group rings are **never** sent through `send-voip-push` and never to tokens in
     `push_tokens`.
   - A **new** function `send-group-call-push` sends only to tokens stored in the **new**
     `group_call_devices` table, which only group-capable builds register.
   - Old builds poll `calls` for `callee_id = me AND status = 'initiated'`; group calls never
     create `calls` rows, so the in-app poll can't see them either.
   - On the 1-on-1 data channel, old builds ignore unknown packet types (verified:
     `handleVideoPacket` returns false unless `type == "video"`, and
     `LiveTranslationSession.handleIncoming` hits `default: break`). That makes the `group`
     upgrade packet (§6) safe to send.
3. **Max 4** is enforced by the database functions, not only the UI.

---

## 1. Data model (additive)

| Table | Purpose |
|---|---|
| `group_calls(id, host_id, kind 'audio'/'video', from_call_id, created_at, ended_at)` | One row per group call. `id` is an uppercase UUID string, like `calls.id`. |
| `group_call_participants(call_id, user_id, state, invited_by, language, invited_at, joined_at, left_at, updated_at)` | One row per person. `state`: `invited` → `ringing` → `joined` → `left`, or `declined` / `missed`. |
| `group_call_signals(id, call_id, from_id, to_id, type, sdp, candidate, sdp_mline_index, sdp_mid, created_at)` | **Per-recipient** signaling. `type`: `offer`, `answer`, `iceCandidate`, `bye`. |
| `group_call_devices(device_id, user_id, platform 'ios'/'android'/'web', app_version, voip_token, push_token, updated_at)` | Installs that support group calls. Only these are rung. |

User ids are the lowercased `auth.users.id`, the same as everywhere else.

### RLS
- `group_calls`, `group_call_participants`: **SELECT only, for participants**
  (`is_group_call_member(call_id)`). No direct INSERT/UPDATE/DELETE; all writes go through the
  functions below (security definer), which enforce the rules.
- `group_call_signals`: SELECT where `to_id = me OR from_id = me`. INSERT only with
  `from_id = me`, sender is **joined**, recipient is a participant of the same call.
- `group_call_devices`: each user reads and writes only their own rows.

### Functions (RPC)
| RPC | Who | Does |
|---|---|---|
| `create_group_call(p_invitees text[], p_kind, p_from_call_id, p_language) → id` | anyone | Me = host, `joined`; 1–3 invitees `invited`. Skips blocked users either way. Errors: `GROUP_NO_INVITEES`, `GROUP_FULL:4`. |
| `invite_to_group_call(p_call_id, p_user_id)` | a joined participant | Adds/re-invites one person if active (invited+ringing+joined) < 4. Errors: `GROUP_FULL:4`, `GROUP_ENDED`, `GROUP_BLOCKED`. |
| `set_group_call_state(p_call_id, p_state, p_language) → 'active'/'ended'` | the participant themself | `ringing`, `joined` (fails with `GROUP_FULL:4` / `GROUP_ENDED`), `declined`, `left`, `missed`. Sets `ended_at` when nobody is joined and no invite is younger than 45 s, or when one person is left alone with no pending invites. |
| `group_calls_supported(p_user_ids text[]) → text[]` | anyone | Which of these users have a group-capable install (seen in the last 60 days). Exposes no tokens. |

Signals are inserted directly (`insert into group_call_signals`), subject to RLS.

### Device registration (every group-capable build, every launch after sign-in)
Upsert into `group_call_devices`: `device_id` (random UUID kept in app storage), `user_id`,
`platform`, `app_version`, and on iOS the **PushKit token of this install** in `voip_token`
(Android: its own wake-up token in `push_token`; web: neither). Delete the row on sign-out.

iPhone and Android should do this with `register_group_call_device` (`webapp/server-changes/NOT_APPLIED_09e_group_calls_shared_phone.sql`)
instead of a direct upsert, so a phone always belongs to whoever is signed in now.

---

## 2. Lifecycle

```
host: create_group_call ──► host joined (alone, waiting)
invitee device: sees row state=invited (poll/realtime/push) ──► set_group_call_state(ringing) ──► rings
invitee: Accept ──► set_group_call_state(joined) ──► sends offers to everyone already joined
invitee: Decline ──► set_group_call_state(declined)      (45 s no answer ──► 'missed')
anyone: Leave ──► 'bye' signal to each peer ──► set_group_call_state(left) ──► close peers
```

### Discovering things (polling, same cadence family as iOS 1-on-1)
- **Incoming**: every 1.5 s, `group_call_participants where user_id = me and state = 'invited'
  and invited_at > now() - 45 s`, joined with `group_calls.ended_at is null`. Announce each
  `call_id` once. Ignore if busy in any call (1-on-1 or group); leave it `invited` (it times out).
- **Roster**: while in a call, every 1.5 s read all participants of the call (+ `ended_at`).
- **Signals**: every 0.5 s, `group_call_signals where call_id = X and to_id = me order by
  created_at`, process each `id` once; offers/answers before ICE candidates in the same batch.
- Realtime on these tables is optional (SQL section 6) and only makes it faster.

---

## 3. Mesh rules

- **Max 4 people → at most 3 peer connections per device.**
- **Who offers (glare avoidance):** the **newest joiner** sends an `offer` to **every
  participant whose state is `joined` at the moment it joins** (excluding itself). Everyone
  already in the call only **answers** offers addressed to them. Nobody else ever offers to a
  newcomer.
- **Simultaneous joins** (A and B both see each other as joined and both offer): tie-break by
  user id. The peer with the **lexicographically smaller user id is "impolite"** and keeps its
  offer; the larger one is "polite": on receiving an offer while it has its own pending offer
  to that peer (`signalingState == have-local-offer`), it rolls back
  (`setLocalDescription({type:'rollback'})`, or recreates the peer connection on platforms
  without rollback), then answers. The impolite peer ignores the colliding offer.
- **Roster-driven connections:** when the roster shows a peer `left` (or no longer listed as
  joined) close that peer's connection. When a peer is `joined` but I have no connection and I
  joined **after** them, offer; if I joined **before** them, wait for their offer (give up on
  that peer after 20 s and show "Couldn't connect to <name>").
- **Media per peer connection** (same shape as 1-on-1, so codecs/behaviour match):
  audio m-line first, then video m-line **always present** (`sendrecv`; track null / disabled
  when the camera is off), then the data channel. The **offerer** creates the data channel,
  label `"group"`, ordered.
- **TURN:** same `turn-credentials` function and caching as 1-on-1 (refresh 10 min before
  expiry; fallback STUN list). One `RTCConfiguration` reused for all peers in the call.
- **ICE restart:** if a peer's ICE state is `disconnected` for 5 s, or `failed`: the side that
  originally **offered** that link sends a new offer with `iceRestart: true` (max 2 tries,
  5 s apart). After that, close the link and show the tile as "Reconnecting…" then remove it
  if the roster still shows them joined but nothing connects within 20 s.
- **Leaving:** send `bye` to each peer (signal row), `set_group_call_state('left')`, close all
  connections, stop tracks. Receivers of `bye` close that link immediately (no waiting for the
  roster).
- **Host leaving:** nothing special. The host only matters for history; the call continues
  while ≥ 2 people are joined. Any joined person can invite.
- **End:** the call ends for me when I leave, or when I'm the only one joined and nobody is
  ringing (the function returns `'ended'`; leave automatically after showing
  "Everyone left").

---

## 4. Ringing

- **In-app (all platforms):** the incoming poll in §2. Ring 45 s, then
  `set_group_call_state('missed')`.
- **App closed / phone locked:** NEW Edge Function `send-group-call-push`
  (NOT APPLIED; source in `docs/NOT_APPLIED_10_send-group-call-push/`):
  POST `{ call_id }` with the host's JWT. For each participant in `invited` state, after the
  same checks as `send-voip-push` (not blocked; callee settings `allowCalls`,
  `notifications.calls`, `notifications.push` not false), push to **each row of
  `group_call_devices`** for that user:
  - iOS: APNs VoIP (`apns-push-type: voip`, topic `<bundle>.voip`) to `voip_token`, payload
    ```json
    { "type": "group_call", "kind": "group", "group_call_id": "<id>", "caller_id": "<inviter id>",
      "caller_name": "<inviter name>", "video": true, "participants": ["Ana", "Ben"] }
    ```
    **No `call_id` key** (so even a mis-routed old build can't find a 1-on-1 call with it).
    New iOS builds must branch on `type == "group_call"` in PushKit **before** anything else, report
    to CallKit with a new UUID, and on Answer join the group call (not `answerCall`).
  - Android: no push yet (no FCM); the Android app's always-ready service polls and rings.
    The function has a marked spot for an optional FCM data-message wake-up later.
  - Web: none (rings only while open; see web-push proposal).
- The host's app calls `send-group-call-push` right after `create_group_call` /
  `invite_to_group_call` (best effort, like 1-on-1).

---

## 5. Translation in group calls

Packets travel on each peer's `"group"` data channel as JSON text. Absent fields are omitted.
Reused shapes from 1-on-1, with group meaning:

```jsonc
{ "type": "lang", "lang": "es", "voice": "female-3", "name": "Ana" }        // once on channel open + on change
{ "type": "subtitle", "source": "es", "original": "¿Dónde estás?",           // my own words, NOT translated
  "voice": "female-3", "seq": 17 }
{ "type": "video", "on": "1" }                                               // camera state, as 1-on-1
{ "type": "speaking", "on": "1" }                                            // optional hint for the speaker highlight
```

- **Send once, translate on receive.** Speech-to-text runs once per device. Each stable chunk
  (same 0.7 s debounce and "send only what's new" rule as 1-on-1) is sent as one `subtitle`
  packet **to every peer**, with `original` and `source` and **no `translated`**.
- **Each receiver translates into its own language** with the existing `translate` function
  (`source` = sender's language, `target` = mine). If `source` equals my language, show as is.
  Cache by `sender + seq`.
- **Subtitles are per speaker:** show under that person's tile, labelled with their name
  ("Ana: Where are you?"), cleared 6 s after their last line.
- **Translated voice:** only one voice at a time.
  - Keep a FIFO queue of `{speaker, text, voice}` (the speaker's `voice` slot, in my language,
    via the existing `speak` function; device TTS fallback).
  - Only the **active speaker** is voiced: when an item from a different speaker arrives, drop
    queued items from the previous speaker that haven't started. Never play two at once.
  - Drop items older than 8 s; queue at most 3.
  - While a translation plays, duck **that speaker's** remote audio to 25 %; others stay at 100 %.
  - Ignore my own microphone text while any translation plays (echo guard), like 1-on-1.
- Muting stops speech recognition (nothing sent), as 1-on-1.

---

## 6. "Add person" (upgrade a 1-on-1 call)

**Chosen option: move both people into a new group call.** The existing pair connection is
not reused; it simply stays up until the group link between the same two people connects, so
there's no silence. Reasons: one code path for all group calls, no renegotiation of the 1-on-1
`calls` row (which iPhone 1.0 owns), and old builds are never involved.

1. Only offered when **both** the other person and the person being added have a
   group-capable install (`group_calls_supported`). Otherwise the button explains
   "<name> needs the latest Let Talk to join group calls."
2. Adder: `create_group_call([peer, newPerson], kind, from_call_id = <1-on-1 calls.id>)`,
   then `send-group-call-push`, then sends on the **1-on-1** data channel:
   ```json
   { "type": "group", "call_id": "<group id>" }
   ```
   and joins its own group call immediately (it's the host, already `joined`).
3. Peer (new build) receiving the `group` packet: joins the group call **without ringing**
   (`set_group_call_state('joined')`), then — as the newest joiner — offers to the adder.
4. When the peer's group link to the adder reaches `connected`, **both** sides end the 1-on-1
   call normally (`calls.status = 'ended'`). If the peer hasn't joined within 15 s, the adder
   keeps the 1-on-1 call, leaves the group call and shows "Couldn't add people right now".
5. The new person is rung normally (§4) and joins as the newest joiner.

---

## 7. Bandwidth (mesh: each device uploads one stream per peer)

| People in call | Video sent per peer | Notes |
|---|---|---|
| 2 | 1280×720, 30 fps, max 1.5 Mbps | same as 1-on-1 |
| 3–4 | **640×360, 15 fps, max 500 kbps** | `scaleResolutionDownBy` / `maxFramerate` / `maxBitrate` via `RTCRtpSender.setParameters`; capture at 640×360 when possible |

- **Audio first:** audio sender `priority = "high"`, `networkPriority = "high"`; video
  `"low"`. Opus with DTX/FEC defaults.
- **Audio-only fallback:** if `availableOutgoingBitrate < 300 kbps` or video
  `qualityLimitationReason == "bandwidth"` for 10 s, stop sending video (sender track → null),
  send `{"type":"video","on":"0"}`, and show "Video paused to keep audio clear". Offer a
  manual "Audio only" toggle as well. Re-enable automatically after 30 s of
  ≥ 800 kbps available.
- Tiles for peers whose video is off show avatar + name.

---

## 8. UI (all platforms)

- Grid: 1 tile = full screen, 2 = split, 3–4 = 2×2. Local preview is a tile too.
- **Speaker highlight:** yellow ring on the loudest remote tile (audio level > threshold for
  300 ms), from `getStats` `audioLevel` / native equivalent, or the `speaking` packet.
- Per tile: name, mute/camera-off icons, per-speaker subtitle line.
- Controls: mute, camera, translation (language, speak aloud), **Add person** (max 4), leave.
- Entry points: "Add person" during a 1-on-1 call; "New group call" in Contacts (pick up to 3).
- Incoming group call screen: host name + other participants, Accept (video/voice) / Decline.

---

## 9. Platform checklist

| | Web/desktop | Android | iPhone |
|---|---|---|---|
| Register `group_call_devices` row | ✓ (no token) | ✓ + `push_token` | ✓ + **this install's** PushKit token |
| Incoming poll + roster + per-recipient signal poll | ✓ | ✓ | ✓ |
| PushKit `type == "group_call"` branch **before** 1-on-1 handling | – | – | ✓ (CallKit: `supportsGrouping` stays false; one CallKit call per group call) |
| Newest-joiner offers; polite/impolite tie-break | ✓ | ✓ | ✓ |
| `"group"` data channel; packets in §5 | ✓ | ✓ | ✓ |
| Adaptive video + audio-only fallback | ✓ | ✓ | ✓ |
| `{"type":"group"}` packet on the 1-on-1 channel (send + receive) | ✓ | ✓ | ✓ |
| Feature flag until the migration is live | `VITE_GROUP_CALLS=1` | build flag | build flag / remote config |

**iPhone safety:** keep group code in new files (`GroupCallManager`, `GroupSignalingService`);
don't change `WebRTCCallManager`, `SupabaseSignalingService` or the 1-on-1 PushKit path except
the single early `kind == "group"` branch. The app must still work if the group tables don't
exist (feature off → no polling of them).

---

## 10. Server work to approve (NOT APPLIED)

1. `docs/NOT_APPLIED_09_group_calls.sql` (tables, RLS, functions).
2. New Edge Function `send-group-call-push` (§4): `docs/NOT_APPLIED_10_send-group-call-push/`.
3. Optional: Realtime publication for the two tables.
