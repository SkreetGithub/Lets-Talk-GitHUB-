# Let Talk web — architecture

```
webapp/
  src/core/            ← ALL Let Talk logic. No React, no CSS, no import.meta.env.
    index.ts           LetTalkCore: wires everything from one CoreConfig; plan / can() / lockedFeature()
    plans.ts           Phone / Pro $10 (30 invites/mo) / Teams $49 flat ≤20 / Business custom; features + limits
    platform.ts        CoreConfig + KeyValueStore + EnterpriseOptions (the host seams)
    auth.ts            sign in/up, Google, SSO, profile, Let Talk number, voice, delete account
    data.ts            chats, messages, contacts, call history, block/report, private media
    translation.ts     per-reader message translation + AI-consent flag (iOS MessageTranslation)
    backend.ts         Edge Function calls (translate, speak, turn-credentials, pushes, delete)
    calls/signaling.ts calls + call_signals tables, same polling cadence as iOS
    calls/callEngine.ts RTCPeerConnection, media, data channel (iOS WebRTCCallManager)
    calls/liveTranslation.ts speech → translate → "lang"/"subtitle" packets (iOS LiveTranslation)
    calls/groupSignaling.ts  group-call tables/RPCs (docs/GROUP_CALLS_SPEC.md); fake in dev/group-loopback.ts
    calls/groupEngine.ts     4-person mesh: newest joiner offers, polite/impolite tie-break, ICE restart, adaptive video
    calls/groupTranslation.ts send original once, each receiver translates; one translated voice at a time
  src/ui/              React screens. Only talk to the core through LetTalkCore.
  src/i18n/            12 languages generated from the iOS Localizable.strings (npm run i18n)
  src/mock.ts          demo data for ?mock (design review, smoke tests)
  public/              manifest, service worker, icons (PWA)
  dev/loopback.*       two call engines talking over in-memory signaling (WebRTC test)
  server-changes/      backend changes the web app wants — NOT APPLIED
```

The UI subscribes to small `Store<T>` objects exposed by the core (`auth.session`, `calls.state`,
`live.state`, `prefs`, `translator.entries`) via `useSyncExternalStore`. Any other UI layer
(a Chrome side panel, a different framework) can do the same.

## Compatibility with the iPhone app (do not change one side without the other)

| Thing | Shape |
|---|---|
| User ids | `auth.users.id` lowercased text (iOS: `uuidString.lowercased()`) |
| Chat id | the two user ids sorted and joined with `_` |
| Message write | `metadata` and `attachments` stored as JSON **strings** (`{"lang":"es"}`); `status: "sent"`; then `chats.last_message`, `hidden_for: []`, `send-message-push` |
| Private media | `lettalk-media://<bucket>/<path>`; chat files at `chat-files/<chatId>/…`; signed URLs (1 h) |
| Read receipts | `mark_message_read` / `mark_messages_read` RPCs (receiver only) |
| Delete chat / call | `hide_chat` / `hide_call` RPCs (hidden for me only) |
| Number | `"(AAA) EEE-LLLL"`, `numbers_available` RPC, DB enforces uniqueness + 1 change/year |
| QR code | `lettalk:add:<user id>` |
| Calls | `calls` row (`initiated → answered → ended/rejected/missed`), `call_signals` rows (`offer`, `answer`, `iceCandidate` with `candidate`/`sdp_mline_index`/`sdp_mid`, `callEnd`), 45 s ring timeout |
| Media | audio m-line then video m-line on every call (video track off for voice); caller creates ordered data channel `"subtitles"` |
| Data channel | `{"type":"video","on":"1"}` camera state; `{"type":"lang","lang":"es","voice":"female-3"}`; `{"type":"subtitle","lang":target,"source","original","translated","voice"}` |
| Translated voice | `speak` function with the speaker's `voice_id`, in the listener's language; other voice ducked to 25 % while it plays |

`dev/loopback.ts` proves the web↔web path (offer/answer/ICE, channel, packets, mid-call video).
Web↔iPhone uses the same rows and packets but has **not** been tested against a real iPhone yet.

## Live translation in browsers

Speech-to-text is the `SpeechToText` interface; the default is the Web Speech API.

| Browser | Send my translated speech | Receive subtitles + translated voice |
|---|---|---|
| Chrome / Edge (desktop) | Yes (Web Speech; audio goes to Google's speech service) | Yes |
| Safari 14.1+ (macOS) | Partly (webkitSpeechRecognition; stops often, restarted automatically) | Yes |
| Firefox | No (no SpeechRecognition) | Yes |

Server-side fallback (not built): implement `SpeechToText` with a `MediaRecorder`/AudioWorklet
on the mic track, stream ~1 s Opus/PCM chunks to a new Edge Function (or a WebSocket service)
that calls Google Cloud Speech-to-Text streaming / OpenAI Whisper / Deepgram, and emit the
partial transcripts through `onText`. Nothing else changes. Costs per audio minute apply.

## Seams for the next two builds

### (a) Chrome extension (Manifest V3, side panel)
- Bundle `src/core` + a small side-panel UI (can reuse most of `src/ui`).
- `CoreConfig.storage` → an adapter over `chrome.storage.local` (the `KeyValueStore` interface is
  async-ready). Session stays in the extension, not in web pages.
- `CoreConfig.openAuthUrl` → `chrome.identity.launchWebAuthFlow`, with
  `authRedirectUrl = https://<extension-id>.chromiumapp.org/` added to Supabase redirect URLs;
  `signInWithGoogle` already uses `skipBrowserRedirect` when `openAuthUrl` is set.
- Calls: MV3 service workers can't hold a peer connection or mic. Run `CallEngine` in the side
  panel document (or an offscreen document with `USER_MEDIA` reason). The side panel needs mic
  permission requested once from an extension page.
- Ringing when the panel is closed: background service worker polls/receives web push and opens
  the panel/notification.
- Extension origin must be added to Edge Function CORS if CORS is ever restricted
  (`server-changes/NOT_APPLIED_05_shared_cors.ts`).

### (b) Enterprise build (Okta / company SSO)
- `CoreConfig.enterprise = { ssoDomain: "acme.com", ssoOnly: true }` hides consumer sign-in;
  `core.auth.signInWithSSO()` calls Supabase SAML SSO. Server setup:
  `server-changes/NOT_APPLIED_06_enterprise_sso.md`.
- Same Supabase project or a dedicated one per customer: only `supabaseUrl`/`anonKey` change.
- Future core modules (not built): organizations/members, admin console, company directory
  instead of number search, retention/export policies, audit log, SCIM provisioning.

## Group calls & onboarding tour

Group calls follow `docs/GROUP_CALLS_SPEC.md` (also on branch `feat/group-calls-spec`) and stay
off until `VITE_GROUP_CALLS=1` and `server-changes/NOT_APPLIED_09_group_calls.sql` is applied.
They never touch `calls` / `call_signals`; the only link to 1-on-1 is the additive
`{"type":"group","call_id"}` packet used by "Add person". The first-run product tour (coach
marks) follows `docs/ONBOARDING_TOUR_SPEC.md` (`src/ui/Tour.tsx`, strings in `src/i18n/tour.ts`).

## Plans

`profiles.plan` (not live yet → everyone is `free`) drives `core.can(feature)`. With
`VITE_ENFORCE_PLANS=1` the desktop app shows the "Start Pro" paywall to free users, and a
business build (`VITE_SSO_DOMAIN` / `VITE_SSO_ONLY=1`) requires Business. Off by default
because billing isn't built: every upgrade button opens a "Coming soon — join the waitlist"
step and nothing is charged. Stripe plan: `server-changes/NOT_APPLIED_07_billing_stripe.md`.

## Configuration

Only public values, via Vite env (see `.env.example`): `VITE_SUPABASE_URL`,
`VITE_SUPABASE_ANON_KEY`, `VITE_AUTH_REDIRECT_URL`. Never a service-role key.
