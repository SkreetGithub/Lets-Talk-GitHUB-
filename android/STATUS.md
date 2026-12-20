# Let Talk Android — status

_Branch `android/supabase-wiring` (built from `android/ui-shell`). Kotlin + Jetpack Compose, package `com.upappllc.lettalk`._

## What works in code now

Everything below talks to the **same Supabase project as the iPhone app** (`tbjsaubpwyloyjpiibbr`) with the
same tables, columns, RPCs and Edge Functions, so Android and iPhone users see each other. No production
database, storage, function or secret was changed.

| Area | Android | Same as iPhone |
|---|---|---|
| Sign in | Email + password, **Sign in with Google** (Supabase OAuth + PKCE in a Custom Tab, back through `lettalk://auth-callback`), forgot password | `AuthManager` |
| Sign up | Name, voice (male/female → `gender`, `voice_id`), email, password; then **pick a Let Talk number** (state → area code → 5 free numbers via `numbers_available` → hold to lock in), saved as `(AAA) EEE-LLLL` | `PhoneVerificationView`, v9 number rules |
| Profile | Edit name, profile photo (private `profile-photos/<id>/<time>.jpg`, `lettalk-media://` reference), language synced to `profiles.language`, translated voice male-1…female-8 with preview (`speak`) | v4/v5/v8 |
| Chats | List (polled every 3 s, hidden_for respected, pin/unpin, delete-for-me via `hide_chat`, unread counts), chat screen (polled every 2 s) | `DatabaseManager` |
| Messages | Original text only + `metadata {"lang": …}` (stored as a JSON string like iOS), `last_message` update, `send-message-push` after sending; incoming text **translated on the phone** with `translate` and cached; "Translated from … · Show Original"; photo messages to private `chat-files/<chat>/<id>.jpg`, opened through 1-hour **signed URLs** | `MessageTranslator`, `SupabaseStorageService` |
| Read receipts | `mark_messages_read` / `mark_message_read` for messages on screen; ✓✓ turns green when read | v7 |
| Contacts | List, add manually, **add by scanning a Let Talk QR** (`lettalk:add:<user id>`, upsert on `owner_id,contact_user_id`), **My QR Code**, delete, copy number; message/call a contact (finds the account by linked user or by number in every stored format) | `ContactManager`, `QRCodeContact` |
| New message | By contact, Let Talk number or email | `openChat(withNumberOrEmail:)` |
| Safety | Block / unblock (`blocks`), Blocked Users page, Report with reason (`reports`), blocked callers are declined automatically | `ModerationManager` |
| Account | Sign out, **Delete Account** (`delete-account` function), My Let Talk Number (copy/share/change once a year) | |
| Calls | 1:1 voice and video over **WebRTC** (`stream-webrtc-android`, Unified Plan), **same signaling as iOS**: `calls` row → `call_signals` offer/answer/`iceCandidate` rows (polled), status answered/ended/rejected/missed, 45 s ring timeout, mid-call camera on/off with the `{"type":"video","on":"1"}` packet, mute, speaker, flip camera, **TURN from `turn-credentials`** (STUN fallback), call history with delete-for-me (`hide_call`). Incoming calls are polled every 1.5 s while the app runs; ringtone + full-screen notification when it is in the background; a foreground service keeps the mic during a call | `WebRTCCallManager`, `SupabaseSignalingService`, `STUNTurnConfiguration` |
| Live translation | Speech recognition (Android `SpeechRecognizer`; on Android 13+ it is fed the call's own microphone audio) → `translate` → `{"type":"subtitle",…}` over the `subtitles` data channel; `{"type":"lang","lang":…,"voice":…}` on start and again when the channel opens; incoming subtitles shown and spoken with `speak` in the other person's voice (phone TTS fallback), **their real voice ducked to 25 %** while it plays, mic ignored meanwhile; mute stops translation too | `LiveTranslationSession` |
| Translator tab | Two languages, `translate`, speak, copy | |
| Languages | App UI in the **same 12 languages** (generated from the iPhone's `Localizable.strings` by `android/tools/gen_strings.py`; Arabic right-to-left). Changing the language restarts the screen in it | `AppLanguage` |
| Consent | "Before we translate" asked once before any text goes to the translation services | `AIConsent` |

## Build

- GitHub Actions builds `app-debug.apk` on every push to `android/*` (Actions → "Android build" → artifact `LetTalk-android-test`).
- **The app needs the public Supabase anon key** (the same value as `SUPABASE_ANON_KEY` in the iPhone's `Secrets.xcconfig`).
  It is not in the repo. Add it as a GitHub Actions secret named **`LETTALK_SUPABASE_ANON_KEY`**
  (or, locally, `LETTALK_SUPABASE_ANON_KEY=…` in `android/local.properties`). Without it the APK builds but shows
  "Server key missing" on Sign In. Never use the service-role key.

## Not done / stubbed

1. **Ringing when the app is closed** (Android has no PushKit): needs Firebase Cloud Messaging. Needs a Firebase project,
   `google-services.json`, a `FirebaseMessagingService` in the app, and the server changes in
   `android/server-NOT-APPLIED/` (**not applied**). Until then an Android phone rings only while Let Talk is running
   (foreground or background), and Android users don't get message notifications when the app is closed.
2. **ConnectionService** (system call UI, Bluetooth/car buttons): not built; the app uses its own call screen.
3. Contact sync from the phone's address book (`match-contacts`), voice messages, files, location: not built.
4. Not yet tested on a real phone or against an iPhone: everything above compiles and follows the iOS code, but needs a
   device test (sign up, chat Android⇄iPhone, call Android⇄iPhone both directions, translation in a call).
5. Speech recognition during a call depends on the phone's recognition service: on Android 13+ it is fed the call audio;
   if the phone's service refuses that, the app falls back to the normal microphone, which some phones silence during a call.
6. Release signing, Play Console listing, privacy/data-safety form: not started.

## Server-side items that need Skreet's approval (NOT applied)

All in `android/server-NOT-APPLIED/`:

- `supabase_migration_v11_android_push_tokens.sql` — allow `push_tokens.kind = 'fcm'`.
- `fcm.ts` + `CHANGES_TO_PUSH_FUNCTIONS.md` — add FCM sending to `send-voip-push` (calls) and `send-message-push` (messages).
- New secret `FCM_SERVICE_ACCOUNT_JSON` from a Firebase project for `com.upappllc.lettalk`.
- Supabase Auth: `lettalk://auth-callback` is already the iPhone redirect; nothing new is needed for Google sign-in on
  Android unless the Google provider restricts client IDs.

## Before Google Play

1. Approve + apply the items above and add the Firebase project (for ringing when closed).
2. Device-test Android⇄iPhone chat and calls.
3. Release keystore + Play App Signing, Data safety form (microphone, camera, speech text sent for translation, account
   deletion link), full-screen-intent declaration (calling app), foreground-service (microphone) declaration.
