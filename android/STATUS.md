# Let Talk Android — status


_Work branch: **`android/play-ready`** (from `android/onboarding-tour`, which contains supabase-wiring and group-calls). Kotlin + Jetpack Compose, package `com.upappllc.lettalk`._

## Google Play readiness (Dec 27, 2026) — run 52067120111, all jobs passed

| What | Result | How it was checked |
|---|---|---|
| Targets Android 16 (API 36) | PASS | builds, and the tests run on an Android 16 emulator |
| 16 KB memory pages | PASS | `ci/check-16kb.sh` on the store bundle (4 libraries), and tests on an emulator with real 16 KB pages (Android 15) |
| Store bundle (`.aab`, shrunk with R8) | PASS, **unsigned** | built every push; signs itself once the owner adds his key (`SIGNING.md`) |
| Shrunk store code opens and survives | PASS | `ci/store-code-check.py`: sample data, chat, Photo, demo call, 1,500 random taps, on Android 16 and on 16 KB |
| Real call engine | PASS on one phone | `WebRtcEngineTest`: two ends inside one emulator connect, with audio and video tracks and a subtitle across. **Not** a call between two phones |
| Sample-data walkthrough + group call screens | PASS | Android 11, 15 (16 KB), 16; screenshots from Android 11 and 16 looked at |

Fixed on the way: the app closed when Photo was tapped on a phone with no photo picker (also links and Share);
Back on a Settings page closed the app; unreadable clock/battery on call and sign-in screens; the keyboard could
cover fields in sign-in, sign-up and Add Contact; double gap at the top of Settings pages; cut-off tab names and
edge-to-edge call buttons on small phones; phone numbers shown out of order in Arabic; the camera button in a
group call did nothing when the camera wasn't allowed yet; notification icon was a white square.
The sample-data mode can no longer be opened in the store version (`DEMO_ALLOWED`).

Still UNTESTED: anything against the real server, two real phones, dark mode screenshots,
notification look, the camera-permission button in group calls. (Group-call media is now tested, see below.) The store bundle has no server key yet
(`SERVER KEY: MISSING` in the build log), so that build can't sign in.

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

## Round 2 additions

| Area | What it does |
|---|---|
| **Always ready for calls** (no Firebase needed) | Setting, on by default after sign-in (Settings › Audio & Video). A low-power foreground service with a small "Ready for calls" notification keeps one **Supabase Realtime** websocket subscribed to new `calls` (me = callee) and `messages` (me = receiver); RLS still applies. New call → ringtone + **full-screen call notification** + Android call system; new message → notification. Restarts on **boot / app update** (BootReceiver), START_STICKY, survives swipe-away. Asks once to **exempt Let Talk from battery optimisation**. Safety net: polls every 15 s (60 s once Realtime has delivered something). |
| **Google push wake-up (optional)** | Firebase is used **only as the push pipe**: a tiny data-only, high-priority message `{type:"call",call_id}` / `{type:"message",message_id,chat_id}`; the app then reads the real call/message from **Supabase**. Nothing is stored in Firebase. Switched on only when `android/app/google-services.json` exists (it doesn't now — the build passes without it). When on, the token goes to `push_tokens` with kind `fcm`, and "Always ready" defaults to off (can be turned back on). Setup steps: `server-NOT-APPLIED/SETUP_FCM.md`. |
| **Android call system** | Self-managed Telecom `ConnectionService`: Bluetooth/car/headset answer & hang up, system audio routing (speaker/earpiece/Bluetooth), other audio pauses, calls in the phone's call log (Android 11+). Best effort: if Telecom refuses, the call still works. |
| **Find Friends** | READ_CONTACTS → numbers hashed on the phone (SHA-256 of last 10 digits, same as iOS) → `match-contacts` → "On Let Talk" list with Add, everyone else with Invite (SMS / share). |
| **Voice messages** | Mic in the composer: tap to record, tap ■ to send. AAC `.m4a` to private `chat-audio/<chat>/<id>.m4a`, `type: audio`, played back through a signed URL. |
| **Files** | + → Document: up to 25 MB to private `chat-files/<chat>/<id>_<name>`, `type: file`, opened through a signed URL. |
| **Demo mode + emulator test** | Launch extra `lettalk_demo=true` runs the app on in-memory sample data (no network, no key) — `demo/Demo.kt`, guarded at the top of each server call. CI job **emulator-test** boots an Android 11 emulator and walks through sign-in, chats, a translated chat (+ Show Original), sending, a voice call (ringing → connected with a translated subtitle), contacts, add contact, settings, and switching to Arabic (checks right-to-left) and back. Screenshots: artifact **LetTalk-android-screenshots**. |

### Honest trade-offs of "Always ready" (no push)
- **Battery:** one open websocket + heartbeat every 25 s, plus a poll every 15–60 s. Small but not zero; more than push.
- **Phone makers that kill background apps** (Xiaomi/MIUI, Samsung "sleeping apps", Huawei, OnePlus, Oppo/Vivo) can still stop the service despite the battery exemption. Users may need to set Let Talk to "Unrestricted"/"No restrictions" and allow autostart. See https://dontkillmyapp.com.
- **Doze:** in deep sleep Android delays networking; the foreground service + battery exemption is the best an app can do without push. The optional Google push wake-up (above) fixes this on phones with Google services.
- **Realtime needs a server change** to be instant (`server-NOT-APPLIED/supabase_migration_v11_realtime_calls_messages.sql`); until then it rings via the 15 s poll.
- **Firebase-free alternative for later:** UnifiedPush (e.g. with an ntfy server) — open protocol, works on phones without Google services; would need a small sender in the push functions.

## Group calls (branch `android/group-calls`) — OFF by default

Up to 4 people, mesh WebRTC, following **docs/GROUP_CALLS_SPEC.md** exactly (shared with iPhone and
desktop; on `feat/group-calls-spec`). Turned on only by building with `LETTALK_GROUP_CALLS=true`
(Gradle property / env / local.properties), because it needs the server migration
`docs/NOT_APPLIED_09_group_calls.sql` (+ optional `docs/NOT_APPLIED_10_send-group-call-push`) —
**not applied**; Android reuses those files and adds no server changes of its own.
1-on-1 calls are untouched (the only hooks: a `{"type":"group"}` packet on the 1-on-1 channel and
"busy" checks).

- "New group call" in Contacts (pick up to 3) and "Add person" during a 1-on-1 call (both people
  move into a new group call; the 1-on-1 ends when the group link is up, 15 s fallback).
- Incoming group ringing (poll 1.5 s, also kept alive by the always-ready service), roster poll,
  per-recipient signals, newest joiner offers, polite/impolite glare rule, ICE restart, `bye`.
- Grid 1 / 2 / 2×2 with my camera as a tile, yellow ring on the active speaker (audio levels),
  per-speaker translated subtitles ("send once, translate on receive"), translated voice for the
  active speaker only (queue ≤ 3, 8 s), that speaker ducked to 25 %.
- Adaptive video: 720p/30/1.5 Mbps for 2 people, 360p/15/500 kbps for 3–4, audio priority,
  automatic audio-only fallback (< 300 kbps for 10 s, back after 30 s ≥ 800 kbps), manual "Audio only".
- Android call system: group calls appear as one Telecom call (answer/decline/hang up from
  Bluetooth/car).
- `group_call_devices` row registered after sign-in (removed on sign-out).
- Emulator screenshots (demo mode): `g01_group_pick_people`, `g02_group_grid_2x2_subtitles`,
  `g03_one_to_one_add_person`, `g04_group_after_add_person`.

### Group calls tested with real connections (Dec 27, 2026) — run 52084108725, all 11 tests passed on Android 11, 15 (16 KB) and 16

`GroupCallRealTest` runs the app's real group-call code with the switch ON. The app is one person; up to three
made-up people, with their own real WebRTC connections, are on the same emulator. The server is in memory and
copies the rules of `NOT_APPLIED_09`.

| Tested | Test |
|---|---|
| Joining late (2, 3, then 4 people), a fifth person refused, leaving, call ends when everyone left; sound packets arriving at each person | `peopleJoinLateMuteAndLeave` |
| Mute and "Audio only", also for someone who joins afterwards | same |
| Ringing, answering, leaving, being called back into the same call; phone clock 10 minutes wrong | `ringsAnswerLeaveAndComeBack` |
| Declining, being called again, caller gives up while it rings | `declineAndCallerGivesUp` |
| Blocked people can't be added and don't ring | `blockedPeopleCannotBeAddedOrRing` |
| Lost requests, someone's app dying and coming back, someone who never comes back | `droppedRequestsCrashAndGhost` |
| Airplane mode on and off during a call: the call is kept and Ana, whose link the app repairs, reconnects | `internetGoesAwayAndComesBack` |
| Hanging up while the call is still starting; no internet when starting | `hangUpWhileStarting`, `noInternetWhenStarting` |

Bugs found and fixed: the call screen never closed after "Everyone left"; a dropped request could close the app or
leave a person unconnected for good; connection details could arrive before the offer and be lost; being called again
into the same call didn't ring, and old signals ran again; a wrong phone clock could stop ringing and connecting;
people joining late could get my camera during "Audio only"; restarts were used up while the internet was gone;
hanging up while starting left me in the call; group calls didn't show over the lock screen or ask for the
microphone; plugging in a headset could switch a muted microphone back on (1-on-1 too); after "Add person", the end
of the 1-on-1 call stopped the microphone service. The last four (lock screen, microphone question,
headset, "Add person") are fixed in code but **UNTESTED**, and so is ringing on a phone with a wrong clock against the
real server (the test covers connecting, with an in-memory server).

Addition to the shared spec: Android sends `{"type":"mute","on":"1"|"0"}` so others can show the muted icon.
iPhone and desktop ignore it today.

Still **UNTESTED** for group calls: the real server, two or more real phones (also with iPhone or desktop), real
voices and cameras, moving a real 1-on-1 call into a group, translation of real speech, the app in the background.

**What turning group calls on needs (only Skreet):**
1. Approve and run `docs/NOT_APPLIED_09_group_calls.sql` (branch `feat/group-calls-spec`), then
   `android/server-NOT-APPLIED/09b_group_calls_call_again.sql`. 09b fixes a gap in 09: someone whose phone was off
   couldn't be called again and kept a place. Tried on a throwaway Postgres 16: fails before, works after.
   Then, in this order, `09c` (someone signed in on a phone and a computer), `09d` (nobody is rung twice), `09e` (a phone passed on to the next person;
   Android needs it) and `09f` (the server's clock counts), all in `android/server-NOT-APPLIED/`.
2. Optional: deploy `docs/NOT_APPLIED_10_send-group-call-push` (rings iPhones whose app is closed; Android doesn't use it).
3. Build with `LETTALK_GROUP_CALLS=true`, then try it on real phones before the store version.

## 1-on-1 calls tested with real connections (Dec 27, 2026) — run 52100508189

`CallRealTest` (11 tests) runs the app's real 1-on-1 call code against a made-up person with the iPhone's protocol and
an in-memory server (`CallFakes.kt`). `GroupCallRealTest` got 2 more tests: "Add person" both ways.

| Phone | Result |
|---|---|
| Android 16 | PASS, all 24 tests and the store code check |
| Android 11 | The 11 call, 2 walkthrough and 10 group tests ran through; then `WebRtcEngineTest` hung, so the job counts as **FAILED**. Likely cause: that test's own lock (its WebRTC callback waited for it). Changed, not confirmed yet |
| Android 15, 16 KB pages | **FAILED**: the app process crashed about 12 s in, during the first call tests (SIGSEGV inside Android's own `libart.so`, main thread). Cause **unknown**: could be this emulator image or our code. No call test has passed on 16 KB yet. The store code check failed too, most likely because it counted this same crash (it didn't clear the events log; changed) |

Run **52105972079** (commit aaffe63) repeats everything with those two changes. Its result was not known when this was written.

Tested: calling, answering, declining, no answer for 45 s, caller gives up (also in the second I answer), hanging up from
either side and while starting, calling again right away, muting while it rings, subtitle, camera on/off message, blocked caller, lost requests, no
internet, airplane mode on and off (as the caller), the other phone dying, ringing and talking with the app in the background.

Bugs found and fixed:
- The clean-up of a call was started from the very loop it stopped, so it could be cut off halfway: when the other person
  hung up or nobody answered, the call screen could stay open.
- Hanging up while the call was starting left the other phone ringing; two quick taps could start two calls.
- A blocked caller could still ring through the always-ready service.
- One lost request could end the call, and answering a call the caller had just ended could hang on "Connecting".
- Hanging up waited for the internet. Now it closes at once and the server is told in the background.
- Muting while it rang wasn't kept once the call connected.
- A lost connection is now kept for 40 s and repaired between two Androids (the caller sends a new offer). iPhone and
  desktop ignore a second offer today, so with them only WebRTC's own recovery works.
- Hanging up right after starting could make Android close the app (call service stopped too early).

These were found by reading the code; the old code was not run against the new tests.

Still **UNTESTED**: the real server, two real phones, real voices and cameras, airplane mode when I was the one called,
answering from a headset or the lock screen, microphone permission refused.

## When something goes wrong (Dec 27, 2026) — run 52124732095 (commit 082f837)

| Phone | Result |
|---|---|
| Android 11 | PASS, all 33 tests + the "Don't allow" test |
| Android 16 | PASS, all 33 tests + the "Don't allow" test + store code check |
| Android 15, 16 KB pages | All 33 tests (calls included) and the store code check PASS. The "Don't allow" test **FAILED**: Android's own question didn't react to the tap. It passed there in run 52121702511. The test now taps again; not confirmed |

The 16 KB crash of run 52100508189 hasn't come back in Let Talk in three later runs. In run 52121702511 the emulator's own
system screen (`com.android.systemui`) crashed in Android's code with the same kind of error, so that emulator image is the
likely cause. Likely, not proven.

`FailureTest` runs the real screens and real requests against a pretend server inside the app's HTTP client.
`PermissionRefusedTest` runs alone after `ci/run-emulator.sh` has taken the permissions away.

Tested: wrong password; no internet at sign-in, at opening, and later; sign-up when the internet goes right after the account
was made; a number taken at the last moment; a message without internet, with a lost answer, after closing the chat, read back from
the phone's storage, and refused by the server; the server ending the sign-in; "too many requests" and server errors; a too-old token;
sign-out; microphone and contacts refused. Dark screenshots of Chats, a chat, Calls, Translator, Add Contact, Find Friends,
Settings, Language, QR and Sign Out looked at on Android 11 and 16.

Bugs found by reading the code and fixed (the old code was not run against the new tests):
- An unsent message was lost when the chat was closed, and "Retry" could send it twice (`Outbox.kt`).
- Leaving a chat right after Send could skip the chat list update and the other person's notification.
- A failed photo, voice message or file had to be picked or recorded again. Now "Try Again" sends the same one (**UNTESTED**).
- When the server ended the sign-in, the app stayed open with nothing loading. Now it goes to Sign In and says why.
- "Too many requests" signed people out. A phone with a slow clock could be refused for good.
- Sign-up that lost the internet halfway answered "account already exists".
- Endless spinners without internet in Chats, Calls, Contacts and a chat.
- After "Don't allow", nothing led to the phone's Settings, and Find Friends' Continue did nothing.
- After signing out, translated messages stayed in the app's private storage.
- Message notifications could be skipped if the internet was gone while checking (**UNTESTED**).
- 25 error texts were English only; now in 12 languages (`tools/gen_extra_strings.py`), not read by native speakers.

Not confirmed: smaller state names in the number picker on small phones ("Washington" broke in two), changed after that run.
Not fixed: long names are cut in the chat title on small phones; a sign-in ended while the app is in the background gives no notification.

## Notification buttons and the remaining failure cases (Dec 27, 2026) — run 52147424721 (commit 27accc4)

| Phone | Result |
|---|---|
| Android 11 | 41 of 42 tests and both "Don't allow" tests PASS. `editProfileWithoutInternet` **FAILED**: Save was below the edge of the small screen and the test didn't scroll |
| Android 16 | 41 of 42 tests, both "Don't allow" tests and the store code check PASS. `answerAndDeclineOnTheNotification` **FAILED**: the buttons are on the screenshot, the test didn't find them, so tapping them is **not confirmed on Android 16** (it passed on Android 11) |
| Android 15, 16 KB pages | **NOTHING TESTED**: that emulator's own Android crashed before Let Talk was installed. More evidence that the emulator image is at fault, not our app |

Both tests and the installing on the 16 KB emulator were changed afterwards; **not confirmed yet**, read the newest run.
The run before it (52128071322, commit 075585b) passed everything on all three phones, including "Don't allow" on 16 KB.

New and tested on the phones above, except where it says otherwise:
- Android's own **Answer** and **Decline** buttons on the ringing notification. Decline works without opening the app.
- "Before we translate" in a call no longer covers the person or the Translate button, and has "Not Now".
- Photo, file and voice message: fail, "Try Again", lost answers: one upload, one message.
- Forgot password; coming back from Google (cancelled, no internet, in; the code is used once); QR codes (wrong, my own, deleted
  account, no internet, twice); edit profile (Android 16 only); report, block, unblock; delete account; camera refused; microphone refused when answering.

Bugs fixed on the way (found by reading; the old code was not run against the new tests):
- Turning the phone or changing the language replayed the last Google sign-in link or notification tap.
- A failed Google sign-in started from Sign Up showed nothing; unknown server errors showed raw technical text.
- A QR code scanned without internet said the account no longer exists.
- "Delete account failed" was written below the edge of the page; several buttons could be tapped twice.
- Blocking asked the server for an update it has no rule for (would matter when blocking the same person again).
- Refusing the microphone when answering ended the call without a word. Refusing it for a group call too (**UNTESTED**).
- Group call: with the camera already allowed, answering "video" after the microphone question joined without camera (**UNTESTED**).
- Report reasons and notification texts were English only (12 new texts, not read by native speakers).

Still **UNTESTED**: the notification buttons for group calls, on a locked phone, or after Android closed the app; the browser part of
Google sign-in; the real camera scanner; changing the profile photo.

## Locations, contact cards, and photos that stay (Dec 27, 2026, run 6)

Run 52165545903 (commit af0eb63). Android 11: 46 of 47 tests PASS; Android 15 with 16 KB pages: 46 of 47; Android 16: 45 of 47.
"Don't allow" 2 of 2 on all three; store code check PASS on 15 and 16. The red ones were changed in the commit after it: see the tracker.

| What | Result |
|---|---|
| Location and contact card in the iPhone's exact format shown; map opens; "Add Contact"; broken ones don't close the app | PASS on 11, 15, 16 |
| Sending a contact, without internet first; what is sent has every field `Contact.swift` insists on | PASS on 11, 15, 16 |
| Sending my location: phone's location off, found, no internet, Retry, `latitude,longitude` | PASS on 11; on 15 and 16 the test was stopped by Google's own question about location (test changed) |
| Location refused ("Don't allow") | PASS on 11, 15, 16 |
| Notifications say Location / Contact / Photo instead of the raw data | PASS on 11, 15, 16 |
| A failed photo stays when the chat is closed or Android closes the app, Retry sends it once, Delete gives up | PASS on 15 and 16; on 11 keeping and Retry worked, then a second photo was added below the visible part (app fixed) |
| Decline and Answer on the ringing notification | finger tap PASS on 11; on 15 and 16 only the buttons' own actions PASS (test changed to tap) |

- New permission: location (approximate or exact), asked only when "My Location" is tapped, read once, never in the background. No Google
  Play services needed. **It must be in the Data safety answers.**
- A shared contact card holds the name, number, email and Let Talk ID, as on the iPhone.
- **UNTESTED**: a real iPhone receiving these, real GPS, a real map app, "approximate" only, failed files and voice messages kept
  after closing the chat (same code as the photo).

## The whole journey against a throwaway server, and what it found (Dec 27, 2026, run 7)

`RealServerJourneyTest` + `android/e2e`: made-up people use the app's own code over real HTTP against a real Postgres built from this
project's SQL files (all access rules on), PostgREST, and the project's own Edge Functions. Sign-in, storage and translation are stand-ins.
No real keys, no production data. Android 14 emulator. Details: `e2e/README.md`.

Run 52187736193 (commit "Privacy & Safety"), 3 of 5 PASS:

| Test | Result |
|---|---|
| `accountsNumbersAndContacts`: sign up, number once a year, number and email search, QR, address book, profile photo, block, report | PASS |
| `callingAndBeingCalled`: call, be called, decline, "Allow Incoming Calls" off, blocked, history | PASS |
| `groupCalling` with 09 and 09b: four people, a fifth refused, leaving, ringing again after 45 s, being called, blocked, strangers see nothing | PASS |
| `chattingBothWays` | **FAILED**: a real bug, the first one below. Fixed, **not confirmed yet**. What comes after that point in the test hasn't run yet |
| `deletingMyAccount` | **FAILED**: a real bug, the second one below. Fixed, **not confirmed yet**. The deleting itself hasn't run yet with the app; the server's own function works (`e2e/smoke.mjs`) |

Found by it and fixed:
- **Messages sent right after each other could end up in the wrong order.** The app takes the time from the server's answers, which only
  have whole seconds, so its clock jumped up to a second with every request.
- **A photo, file or voice message as the first thing in a chat was refused for good** when the chat couldn't be opened before (no internet).
- **Sign-up**: by the SQL files people may change their own `profiles` row but not insert one, and both apps save it with "insert or replace",
  which such a database refuses. Android now fills in the row the server already made. The live project probably has a rule that isn't in
  the files, because the iPhone app signs up the same way (**not checked**, only Skreet can look).

Other changes in this run:
- A photo that loaded late pushed its own "Retry" out of view (Android 11). The chat now hangs from the bottom, so the newest is always in view.
- Turning the phone emptied everything typed (sign-in, sign-up, message, contact). Now kept, except passwords, on purpose.
- A typed email with `_` could find somebody else's account (`_` means "any letter" to the database).
- New page **Privacy & Safety**, like the iPhone: Show Online Status, Allow Incoming Calls, message notifications. Saved with the account.
- Message notifications arrive in my language (the original after 8 seconds or without internet).

Emulators, same run (the fixes marked "not confirmed" came after it):

| Phone | Result |
|---|---|
| Android 11, Android 16 | 48 of 49 tests PASS on each, "Don't allow" 2 of 2; store code check PASS on 16. `demoWalkthrough` **FAILED**: the test tapped the upper "Show Original" instead of the lower one (the screenshot shows the chat is right). Test changed, not confirmed |
| Android 15, 16 KB pages | "Don't allow" 2 of 2 and store code check PASS. The main tests **stopped at the sixth**: Android's own test tool crashed inside Android's code (thread `UiAutomation`, nothing of ours in the trace). The script now runs everything once more after exactly that crash |

PASS on 11 and 16: photo stays with Retry in view, typed text after turning the phone, Privacy & Safety (also without internet).
The run before (52168924850) passed all 47 on Android 16 and 16 KB: sending my location, voice message Try Again, and a finger tap on Answer and Decline.
**UNTESTED**: translated notifications, the chat list's place while reading older messages when a new one arrives.

## Dial pad, camera, message menu, icon, and a Google sign-in bug (Dec 27, 2026, run 8)

Run 52208252802 (commit f6ca9d9):

| Phone | Result |
|---|---|
| Android 11 | PASS, all 52 tests, "Don't allow" 2 of 2 |
| Android 16 | PASS, all 52 tests, "Don't allow" 2 of 2, store code check |
| Android 15, 16 KB pages | 51 of 52, "Don't allow" 2 of 2 and store code check PASS. `googleSignIn` **FAILED**: a real bug, see below |
| Whole journey (throwaway server, now also with the SQL 09c) | PASS, chatting and deleting an account included (also in run 52190963992) |

New, PASS on all three phones, screenshots from 11 and 16 looked at:
- **Dial pad** in Calls: voice or video, shows a saved contact's name, says when nobody has the number, when it is my own, and when there is
  no internet. No `*` and `#`: Let Talk numbers don't use them. (`dialPad`, up to the call reaching the pretend server)
- **Take Photo** in a chat and for the profile photo, with the phone's own camera app. Camera refused: reason and Open Settings. The photo
  doesn't stay in the app's cache. The test plays the camera app; a **real camera is UNTESTED**. (`takingAPhoto`)
- **Long press on a message**: Copy (what is shown: translation or original), Send Again for a failed one, Report for theirs, with the
  message's ID in the report. (`copyAndReportAMessage`)
- Big photos (50 MP) are read with a quarter of the memory or less; before, they could fail as "Photo unavailable". Tested with 12 MP, sideways.
- Icon says **LET TALK** (picture from the desktop branch) and is now an adaptive icon, so phones cut their own shape instead of
  putting the old square on a white plate. Checked as a picture, not on a phone's home screen.

**Bug found: Sign in with Google cancelled itself.** Coming back from Google, the app stopped its own request at the next screen redraw. Only a
server answering within milliseconds, like the one in the test, got through; on a real network it would fail most of the time with
"The coroutine scope left the composition". Fixed in the commit after that run, and the test's network is now slow (0.7 s). Confirmed:
all 52 tests PASS on Android 11, 15 (16 KB) and 16 in run 52212022972 (commit 5d8765f). The browser part with the real Google is still UNTESTED.

`internetGoesAwayAndComesBack` (red once on Android 11 in run 52190963992, the call still "Connected" after 30 s) passed on all phones. The test now
checks that the phone has no address left and switches again if it has. Why it failed that once is **not known**; if it fails again
although the log says "internet off ... left: []", the app is at fault.

Group calls, server part: `server-NOT-APPLIED/09c_group_calls_two_devices.sql` (from the desktop builder) comes after 09 and 09b: someone signed in on a
phone and a computer was dropped from the call when the other device reported "missed" late. It loads and can run twice; the two-device
case itself is tested by the desktop's `npm run e2e:group`, not here.

## Appearance, a translator that listens, and a crash at the start (Dec 28, 2026, run 9)

Run 52230444657 (commit ed84a03):

| Phone | Result |
|---|---|
| Android 11 | PASS, all 54 tests, "Don't allow" 2 of 2. Screenshots looked at |
| Android 16, and Android 15 with 16 KB pages | **FAILED**: the app closed during `sendingAContact`, a real bug, see below. The tests after it did not run, so the new screens are **not proven** there. Store code check PASS |
| Whole journey (throwaway server) | **FAILED**: the app's process ended after 2 minutes, with no Java error in the log. **Cause not known** |

**Bug found: opening a chat while the app was still starting closed it** (Android 13 and newer, slow internet). The start-up work was cancelled when
the chat opened, but every request in it swallowed that and it went on to ask for the notification permission from a screen that was gone. Fixed in
commit a1527c7 with its own test (`openingAChatWhileTheAppIsStillStarting`). **Confirmed: run 52234575383, all 55 tests on Android 11, 15 (16 KB) and 16, whole journey PASS.**
It came out because the pretend server in `FailureTest` now takes 150 ms for every answer; before, it answered at once.

New, PASS on all three phones (run 52234575383, screenshots looked at):
- **Settings › Appearance**: Light, Dark, System and the iPhone's seven colors. Saved with the account under the iPhone's name (`settings.theme`), the other
  settings stay; changed without internet it goes up at the next start. The colors are darker than the iPhone's, so white letters on them can be
  read (4.5 : 1 or better, checked in the test). (`appearance`)
- **Translator**: speaking into the box, history (last 100), favorites with the five languages used most, Clear, stop speaking, speak automatically. Only on
  this phone, per account, removed when the account is deleted. The microphone stops when leaving the tab, the app, or when a call comes in.
  (`translatorSpeakHistoryAndFavorites`; it goes through Android's own speech path to a pretend speech service, `PretendEars.java`.
  A **real voice, Google's speech service, and stopping for a call are UNTESTED**.)
- Microphone refused in the translator: reason and Open Settings. (`everythingRefused`)
- **The text before translating was wrong on Android**: it said speech is turned into text on the phone. The phone's speech service (often Google's) does it
  and may use the internet. Corrected in 12 languages (not read by native speakers). The Data safety answers and the privacy policy must say the same.

Small flaw seen, not new: on 320 dp wide phones the highlight behind "More" is cut off at the edge of the screen.

## Quiet calls, vibration, mirror, QR from a photo, and settings the iPhone can read (Dec 28, 2026, run 10)

Run 52254882191 (commit 427f6a7):

| Phone | Result |
|---|---|
| Android 16 | PASS, all 58 tests, "Don't allow" 2 of 2, store code check. Screenshots looked at |
| Android 11 | 56 of 58. New things PASS. Failed: the walkthrough looked for a field that is now further down (test changed), and losing internet in a call (below) |
| Android 15, 16 KB pages | **FAILED**: stopped halfway. A test tapped a button that had just been redrawn (changed), then the app crashed inside Android's own runtime; the emulator's keyboard app crashed 40 seconds earlier. The image is the likely cause, **not proven**. Ringing and vibration passed first; the rest is not proven there. Store code check PASS |
| Whole journey | **FAILED**: the made-up person's connection was closed in a way that ends the app inside WebRTC. That is test code (`GroupPerson`); probably closed twice at once. Changed. It is likely, not proven, that run 52230444657 had the same cause |

Changed tests: commit 5a14375, run **52260080245**: Android 11 and 16 all 58 tests PASS, whole journey PASS. The 16 KB phone crashed inside Android again, see run 11 below.

New:
- **Settings saved on Android were lost on an iPhone.** The iPhone reads its settings all or nothing, and Android saved only its own. The iPhone ignored
  them and would write its own over them. Android now always saves the complete set (`IphoneSettings.kt`, checked in `privacySettings` and
  `audioAndVideoSettings`). Not tried with a real iPhone.
- **A phone on vibrate did nothing for a call.** It now vibrates while ringing (Android's own vibration log confirms it), with a switch in Audio & Video.
- Call notifications on/off: off means no ringing and no notification while Let Talk is not open; the caller is not turned away. (`ringingVibrationAndQuietCalls`)
- Mirror Front Camera. The back camera is no longer mirrored (signs were unreadable): **UNTESTED**, needs a real camera.
- Scan a QR code from a saved photo; "Also save to Android Contacts" opens the phone's Contacts filled in, no new permission. (`qrCodeFromAPhoto`)

Losing internet in a call on Android 11: the call stayed "Connected" for 30 s after the network was gone. Same as in run 52190963992, passed in the runs between.
Both ends are inside one emulator, so the test may be at fault; **not known**. The test now waits until the network stays away and prints what is left.

Play pack started: `play/DATA_SAFETY_AND_PERMISSIONS_DRAFT.md`. It found that **"Always ready for calls" may be refused by Google**.

## Chat & Call Style, volume, video quality, Quick Pairs, Data & Storage (Dec 28, 2026, run 11)

Run **52283667271** (commit 16d5488), 60 tests on each phone. Android 11, 16 and 15 with 16 KB pages: 58 PASS, the same 2 **FAILED** on all three.
"Don't allow" 2 of 2 everywhere, store code check PASS on 16 and 16 KB, whole journey PASS.

| What | Result |
|---|---|
| Quick Pairs (Translator › Favorites), history saved to and read from a file in the iPhone's format, clearing it | PASS on all three |
| Video quality is saved | PASS. What the camera then really sends is **UNTESTED** (the emulator has no camera). Group calls keep their own size |
| Bubble color is saved, and goes back when there is no internet | PASS |
| Sliders: volume, corners, letter size | **FAILED**: the test tapped the slider's end and nothing changed. App or test at fault: **not known**. The test now drags and writes down what happens |
| Colors, corners and letters really used in a chat, and the call screen's color | written, **NOT TESTED**: the test stopped at the slider before it |

- 16 KB phone: the crash was Android's own "Profile Saver" thread (`libart`, "Check failed: copied_methods_start"), not Let Talk. `ci/run-emulator.sh`
  switches that thread off on that image only. No crash in this run; one run is not proof.
- Settings are now saved one after the other (before, a second change made while the first was being saved was dropped).
- The iPhone's own bubble and call colors are too pale for white letters; Android uses darker shades of the same colors.
- Play drafts: `play/LISTING_DRAFT.md`, `play/graphics/` (icon, banner).

Run **52289138654** (commit d4e0ba3): dragging the sliders PASS on all three phones; colors, corners, letters and the call color really used in a chat and a call
PASS on 16 and 16 KB (all 60 tests), screenshots looked at. On Android 11 the same test stopped one step earlier because the **test** looked for a row that is
further down on a small phone; changed, PASS in run 52313831190.

## Scanning text in the translator (Dec 28, 2026, run 12)

Camera button next to the microphone: take a photo or choose one, the printed text goes into the box. The text is read **on the phone** (Google's ML Kit,
built into the app, no Google Play services and no internet needed); the picture is not uploaded or kept.

Run **52313831190** (commit e82a272):

| Phone | Result |
|---|---|
| Android 11 and Android 16 | 61 of 62 tests PASS, "Don't allow" 2 of 2, store code check PASS on 16. Screenshots looked at |
| Android 15, 16 KB pages | **FAILED**: Let Talk's process ended inside code made by that image's own Android (null pointer in the JIT cache while drawing), before the new tests. The "Don't allow" failure after it follows from that. Store code check PASS |
| Whole journey | PASS |

- PASS on 11 and 16: English, Spanish, French, German, Portuguese, Chinese, Japanese, Korean and Hindi, each read letter for letter from a clean printed line
  (`readingEveryKindOfLetters`); a photo taken sideways; closing the camera; no text; not a photo; camera refused; tapping a slider.
- **FAILED on both: a text over 5,000 letters** (`scanningTextInTheTranslator`, last step). A real flaw: the box grew with the text and pushed Translate far below
  the keyboard. The box now stops at 8 lines and scrolls inside. **Not confirmed yet**, see the newest run.
- **Russian and Arabic can't be scanned** (this reader doesn't know the letters; the iPhone's does more). The app says so instead of showing nonsense.
- UNTESTED: a real camera, small print, handwriting, bad light; scanning in the shrunk store build (the opening check doesn't scan).
- The store file grew from 26 to 48 MB (all phone types together; one phone downloads less). All 6 native libraries are 16 KB ready.
- ML Kit reports technical details about itself to Google: the row in `play/DATA_SAFETY_AND_PERMISSIONS_DRAFT.md` still has to be filled in from Google's page.
- The 16 KB phone is now Android **16** instead of 15 (newer image). First try is the newest run.

Store pictures: `StorePicturesTest` takes them at full size with sample data and group calls hidden; `play/tools/store-pictures.py` puts them in 1080 x 1920 frames.
Tried with small pictures only; the real ones come out of the newest run.

### iPhone screens compared with Android (Dec 28, 2026)
Nothing known is missing any more, except scanning Russian and Arabic, and the iPhone's separate "Scan Document" mode (Take Photo does the same job).

## Everything green, and what the store pictures showed (Dec 28, 2026, run 13)

Run **52343989670** (commit 9d02036): **every job passed, for the first time on all phones.** Android 11, Android 16, and Android 16 with 16 KB pages: 62 of 62
tests and "Don't allow" 2 of 2 on each. Store code check PASS on both Android 16 phones. Whole journey PASS (5 tests). Screenshots of the translator and Sign Up
looked at (Android 11 and 16). This confirms the open points of run 12: a text over 5,000 letters, and the 16 KB phone on Android 16.

Found and changed after that run, **NOT CONFIRMED until the newest run**:
- **Sign Up never showed the terms.** The iPhone does, and Google wants them accepted before anyone can send something. Now above Create Account, with
  `signUpShowsTheTerms` (both links must open the right page).
- **Two store pictures (chat and call) were the wrong ones**: the store code check saved its own under the same names, with a group call button and a running
  clock. Its pictures now start with `k_`. The other four are fine except for a "no internet" mark on the Wi-Fi sign, also changed. No picture is in `play/graphics` yet.
- The store code check now also reads text from a saved picture (`ci/scan-me.png`). The log says `STORE CODE SCAN TEXT: PASS`, or `UNTESTED` if Android's own
  picture chooser couldn't be used; a picked picture that isn't read is a failure.
- New draft: `play/CONTENT_RATING_AND_VIDEO_DRAFT.md`. It found that the **terms page only describes a paid iPhone app**.

## Release audit (Dec 28, 2026, run 14)

Run **52351347189** (commit ebaf6b1) confirmed run 13's open points: 63 of 63 tests and "Don't allow" 2 of 2 on all three phones, whole journey 5 of 5, store code PASS on both
Android 16 phones, `STORE CODE SCAN TEXT: PASS`. The store file in it is **unsigned** and has **no server key**, so it can't be used yet.

Added, **confirmed in run 52375941396** (commit 9807078): update PASS, 63 of 63 tests, 0 crashes and 0 freezes on all three phones, store code PASS on both Android 16 phones, whole journey PASS, no advertising ID permission:
- **Update test** (`ci/update-check.sh`): a Dec 28 version is installed, set to Spanish, and the new one goes over it. Must open, keep language and settings, not crash. Log: `UPDATE CHECK`.
  It does not cover staying signed in.
- **No signed store file without the server key**: such a file could reach Google and nobody could sign in.
- The build lists every permission of the finished store file, including what libraries add (`STORE PERMISSION`), and stops at an advertising ID or a debuggable file.
- The log counts Let Talk's own crashes and freezes during the app tests.
- ML Kit answers filled in, deletion page text (`play/DELETE_ACCOUNT_PAGE_DRAFT.html`, not online), contact email as on the live site.

## Missed calls, full-screen calls, group calls in the background (Dec 28, 2026, run 15)

Store pictures: the six in `play/graphics/phone-*.png` come from run 52351347189, looked at one by one (clock 10:00, no group call button, no "no internet" mark).
Sign Up with the terms looked at on Android 11 and 16: nothing cut off.

Written after that. Run 52383080434: all PASS on Android 11, 16, and 16 with 16 KB pages, except `fullScreenCallsNotAllowed`, where the test set the wrong
switch; corrected, PASS on both Android 16 phones in run 52406309877:

| What | Test |
|---|---|
| **A missed call left no trace** unless the Calls tab was opened. Now a notification with the name; tapping it opens Calls. Not when I declined or answered on another phone, and not with Calls notifications off | `missedCallLeavesANotification`, `missedCallOpensTheCallsTab` |
| Full-screen calls: on Android 14 and newer that switch can be off, and then a call is only a small banner. Audio & Video now says so and leads to Android's switch | `fullScreenCallsNotAllowed` |
| Group call with Let Talk in the background: Decline and Answer on the notification, the call goes on after leaving the app, a missed one is noted | `groupCallInTheBackground` |
| Fixed: after a very quick answer or decline, Android's call system could put the ringing notification of a group call back up (found by reading the code, not seen) | none |
| Message notification in my language, the original when that fails, nothing sent out before I agreed | `messageNotificationInMyLanguage` |
| The "Always ready for calls" question and page, and every text in group calls, were English in all 12 languages. Translated, not read by native speakers | only the English ones are used in tests |

## Calls on a locked phone (Dec 28, 2026, run 16)

**Found by reading the code:** Let Talk told Android "show over the lock screen" from the drawn screen, and that stands still while the app is in the
background. So on a locked phone an incoming call could stay hidden behind the lock screen, and after a call that ended with the screen off, the
chats could be seen for a moment without unlocking. Now `MainActivity` does it itself, also in the background. (The old code was not run through the new tests.)

| What | Result (run 52406309877, commit ee390df) |
|---|---|
| Locked with a PIN, screen off: a 1-on-1 call lights up the screen, Answer works without the PIN, the call goes on with the screen off, afterwards only the lock screen shows, a missed call is noted (`ringsOnALockedPhone`) | PASS on Android 11, 16, and 16 with 16 KB pages |
| The same with a group call (`groupCallOnALockedPhone`) | PASS on all three |
| Audio & Video says when full-screen calls are off (`fullScreenCallsNotAllowed`) | PASS on both Android 16 phones |
| Whole journey | PASS |
| **The run as a whole** | **FAILED**: the new tests left the emulator on its lock screen, and tests after them looked at that. Now they run last, alone, and switch the lock screen off again. **Not confirmed until the newest run** |

The lock screen's clock over the ringing screen: answered in run 17, it is gone.

UNTESTED: real phones, Let Talk closed by Android while locked, a headset button.

## Evening of Dec 28, 2026 (run 17): the red run explained, translation that always says what it is doing, second caller, speaker

**Run 52413081356 was red twice:**
- *Whole journey:* a **real bug in the app**. When Let Talk was opened again while it was still asking the server who I am, it closed. The old screen took "I was
  stopped" for "no internet" and went on to the chats, on a screen that no longer existed. Fixed, with `openedAgainWhileStarting`.
- *`chatAndCallStyle` on the 16 KB phone:* the **test** at fault. It scrolled down to "Mint" and back up, reading an old list of what is on the screen. The color is there (picture looked at).

**Locked phone:** the open question of run 16 is answered. On Android 16, with and without 16 KB pages, no lock screen clock covers the caller 3 seconds after it lights up
(`c_09_ringing_locked`, `r_10_ringing_locked`), and afterwards the log says `unlocked again: secure=false locked=false` on all three phones.

Found by reading the code and fixed (the old code was not run against the new tests):
- **Words got lost in translated calls.** If I went on talking while my last words were being translated, they were thrown away and "unavailable" was shown. Now they go out one after
  the other, in order, with one more try. The message disappears when it works again. (`myWordsAreTranslatedInOrder`)
- After three refusals by the speech service the call still said "Translating". Now it says "Translate" and why, in 12 languages; "Turn translation on" tries again. **UNTESTED.**
- **Chats said nothing while a message was being translated or couldn't be**, and asked again every 2 seconds. Now "Translating...", or the reason with Retry; by itself after 10 s, 30 s, 2 min, 5 min.
  The original stays readable. (`chatSaysWhatTheTranslationIsDoing`)
- The translator showed the last answer while working on a new one. Now "Translating..." in its place. (`translatorStatesWithTheKeyboardOpen`)
- One message was sent to the translation service up to three times (chat list, chat, notification). Now once. (`eachMessageIsTranslatedOnce`)
- "Advanced" translation: the server lets OpenAI answer with 1,000 tokens at most and cuts off the rest. Android sends texts over 800 letters the default way instead. **The iPhone and the server still have this.**
- **A second person calling during a call left no trace.** Now a missed call with the name; if my call ends in time, it rings. (`secondCallerWhileTalking`)
- "Start Calls on Speaker" was forgotten once Android's call system took over, and "speaker off" went to the ear even with a Bluetooth headset. (`speakerEarpieceAndHeadset`;
  the emulators have no headset and only a speaker, so the way back to a headset is only checked as a rule: **needs a real phone**)
- New tests for a slow line (`slowInternet`, every request takes 1.5 s) and for Let Talk swiped away while its process lives (`ringsAfterTheAppWasSwipedAway`). Process killed by Android: tested in run 21, see below.
- **No sample people in the store file:** the sample mode can't be switched on there and its data is left out. Every build checks it (`ci/no-samples-check.py`), also that the real server's address is in it.
- Call buttons for screen readers and Android's notification categories were English only.
- New drafts in `play/`: privacy policy and terms for Android, instructions for reviewers, internal testing notes. **For a lawyer / the owner, nothing is online.**

**Result: run 52435840990 (commit 8d76ec2), every job passed.**

| | Android 11 | Android 16 | Android 16, 16 KB pages |
|---|---|---|---|
| App tests | 77 of 77 | 77 of 77 | 77 of 77 |
| "Don't allow" / locked phone | 2 of 2 / 2 of 2 | 2 of 2 / 2 of 2 | 2 of 2 / 2 of 2 |
| Update over the older version | PASS | PASS | PASS |
| Shrunk store code | not run there | PASS | PASS |
| Crashes, freezes of Let Talk | 0, 0 | 0, 0 | 0, 0 |

Whole journey against the throwaway server: 5 of 5. Store file: **unsigned and without the server key**, so it can't be used yet.

On the way: run 52422915854 (journey PASS; 74 to 75 of 76, the red ones were two of the new tests) showed that on Android 11 **Android's call system refused Let Talk's calls**
(no Bluetooth or car buttons). Let Talk now introduces itself before every call; since run 52429066726 no call is refused on any of the three. All three emulators have a speaker and
nothing else, so switching to the ear or a headset during a call is **UNTESTED**.

### Every place that needs a real service before release

| What | Needs | State today |
|---|---|---|
| Sign-in, profiles, chats, calls list, files | the Supabase project and its public key in the build | code uses the real address (checked in every store file). **The key is missing in GitHub**, so today's store file can't sign anybody in |
| Emails: confirm account, forgot password | Supabase's mail settings | **not checked** |
| Sign in with Google | the Google provider in Supabase, with `lettalk://auth-callback` allowed | coming back is tested with a pretend server; the real Google page is **not** |
| Translating messages, calls, translator | function `translate` with the Google key (and OpenAI for "Advanced") | tested with a stand-in |
| Spoken translations | function `speak` with Google Text-to-Speech | tested with a stand-in; without it the phone's own voice speaks |
| Speech to text | the phone's own speech service (often Google's) | tested with a stand-in; real speech **never** |
| Calls between different networks | function `turn-credentials` with Cloudflare | without it many calls on mobile data can't connect; **not tried** |
| Ringing at once while closed | `v11` SQL (Realtime), or Google push (Firebase) | neither is on: up to 15 seconds late |
| Find Friends, Delete Account | functions `match-contacts`, `delete-account` | run in the whole journey against the throwaway server |
| Reports | somebody who reads the table `reports` | owner |
| Privacy, terms, support, deleting without the app | pages on lettalkapp.com | iPhone only today; Android drafts in `play/` |
| Group calls | SQL 09, 09b, 09c | off in the store version |
| Payments, subscriptions | nothing | the Android app sells nothing and has no payment code |

## Someone calls while I'm in a call, now for group calls too (Dec 29, 2026, run 18) — GitHub run 52454745369, all jobs passed

- **Fixed:** a group call I was invited to while in another call (1-on-1 or group) left no trace. Now it rings if my call ends in time; otherwise it becomes a
  missed call with the name. Nothing is shown when I joined, declined or left it (also on another device), or when I blocked the person.
- **Fixed:** the server then kept me as "invited" for good, and `invite_to_group_call` only invites people again who declined, left or missed, so nobody could
  call me into that same group call a second time. The app now tells the server "missed" when the invitation has run out. No server change.
- A 1-on-1 call during a group call was already handled; it had no test. It has one now.
- "Add person" (a 1-on-1 call becoming a group call) leaves no false missed call: checked in `sheAddsAPersonToOurCall`.

New tests: `othersCallDuringAGroupCall`, `aGroupCallsWhileITalkToOnePerson` (in-memory server, real WebRTC). The app-test suite passed 79 of 79 on Android 11, 16, and 16 with
16 KB pages; locked phone 2 of 2 and "Don't allow" 2 of 2 on each; update over an older version PASS; store code check PASS on both Android 16 emulators (not run on Android 11);
whole-journey job PASS; 0 crashes, 0 freezes. **UNTESTED:** the real server, real phones. Group calls stay off in the store version.

## Fewer build minutes before the repo goes private (Dec 29, 2026, run 19, task LT-14)

No app code and no test changed, only when they run (`.github/workflows/android.yml`, `ci/phones.sh`).

| | Ordinary push | Before a release |
|---|---|---|
| How | any push | `[all phones]` in the commit message, or "Re-run all jobs" on an old run |
| Test phones | Android 16 with every test, and the store code check | Android 11, 16, and 16 with 16 KB pages |
| Whole journey, store file checks, update over an older version | yes | yes |
| Store file | made and checked, never signed | signed when the owner's key is there |

- A problem only on Android 11 or only on 16 KB pages is now found at the release check, not at every push. Use `[all phones]` also for anything about calls, permissions or the call system.
- Files are kept 3 days (90 before), the parts the test phones pick up 1 day. A later small push can't cancel a release check.
- **Both ways run for real, all jobs passed:** ordinary push, run 52538810001 (e705e30), one phone, about 50 minutes of GitHub time; release check, run 52538859252 (352ffe2), three phones, about 126.
  Each phone: 79 of 79 tests, "Don't allow" 2 of 2, locked phone 2 of 2, update PASS, 0 crashes. Store code check PASS on both Android 16 phones (not run on Android 11). Whole journey PASS in both.
- Checked only by `phones.sh --test`, not on GitHub: that "Re-run all jobs" picks three phones. **UNTESTED:** signing with a real key (there is none yet).
- About 5 GB of older build files (made before this change, kept 90 days) are still stored. GitHub's free plan has 0.5 GB for private repos. Not deleted: the owner decides.

## Live translation: nothing twice, nothing before I agree (Dec 29, 2026, run 20, task LT-11) — GitHub run 52575095243 (3e1a659), all jobs passed on all three phones

**iPhone (LT-11): yes, it has the problem.** Proved with the iPhone's own class (run 52572814026). Test, two proposed patches and what they do:
`iphone-NOT-APPLIED/README.md`. The iPhone code was not changed.

**Android had it too**, in calls and in group calls. Speech recognition hands over everything it heard since it started; one changed letter or comma at the
start sent all of it to the translation service again, and the other person heard it twice. Fixed (`call/NewWords.kt`):
- A change in the last 8 words goes out again from that word on. A change further back is not sent again, so the other person does not hear that correction.
- When the recognizer begins a new text by itself, all of it is sent.
- When it ends without a final text, what was left is sent at once, and the next text starts from nothing. Before, the end of one text while a
  translation was being spoken could send my previous sentence again.

**Group calls (off in the store version), found on the way:**
- Unmuting started speech recognition even if I had never agreed to "Before we translate", and other people's words went to the translation service without
  my yes. Now neither happens. The group call screen asks, as the 1-on-1 call does; before, it never asked.
- Somebody speaking my own language was read aloud over their real voice. Not any more (same as the iPhone).

Tests: `NewWordsTest` (4), new steps in `CallRealTest.myWordsAreTranslatedInOrder` and `GroupCallRealTest.peopleJoinLateMuteAndLeave`, and
`GroupCallRealTest.translatesOnlyAfterIAgree` (a pretend speech service through Android's real speech path). **UNTESTED:** real speech, two real phones.
Each phone: 84 of 84 tests, "Don't allow" 2 of 2, locked phone 2 of 2, update PASS, 0 crashes. Store code check PASS on both Android 16 phones. Whole journey PASS.
Pictures of the new question looked at (Android 11 and 16): readable, buttons free. On the smallest phone (320 wide) a caption covers the person's round picture
while the question is on screen; left as it is.

## Does it ring when Let Talk is closed? (Dec 29, 2026, run 21, task LT-05) — GitHub run 52610978818 (df5c0dc), all jobs passed

New check `ci/closed-app-check.py`, part of the job "Whole journey": a copy of the app built for the throwaway server, used from outside like a phone.
It signs in on the screen and goes to the home screen. Then nobody opens Let Talk again, and somebody calls and writes after each of these. 25 of 25 on
Android 14 and on Android 16 (Android 16 only in `[all phones]` runs):

| Situation | Call rings after |
|---|---|
| In the background | about 1 s |
| Android ended the app (process killed); Decline works from the notification | about 3 s |
| Phone restarted, app never opened | 2 to 3 s once Let Talk is back; that took 8 s (Android 14) and 25 s (Android 16) |
| Deep sleep (Doze), battery question refused | 3 s and 17 s |
| Deep sleep, battery question allowed | 1 to 2 s |

Sign-ins last 90 seconds in this check, so the app also renewed its sign-in while closed.

**Fixed in `ReadyService`:**
- Messages that came while Android had ended the app, or while the phone was off, never showed a notification. The time of the last check is now saved
  on the phone (a week back at most). Seen failing with the old code (both cases) and passing with the new code, run 52605001362.
- After a restart the first look for calls came after 15 s; now after 1 s.
- After a restart the app did not know whom I had blocked, so by the code a blocked person's message could show. It now asks the server first.
  **NOT PROVEN:** the old code passed that step of the check too, and I don't know why. So the step may not be able to fail.
- When the live connection drops, it goes back to asking every 15 s instead of every 60 s. **UNTESTED** (the live connection needs v11 on the server).

**Not proven:** real phones and their makers' own battery savers (Samsung, Xiaomi...), hours of real sleep, the live server, calls missed while the phone
was off (they are in the Calls list, no notification). After "Force stop" in Android's settings nothing rings until the app is opened: that is Android's rule.
Google may still refuse the always-ready service; see "Before Google Play" and `SETUP_FCM.md`.

## A group call with the real desktop app (Dec 29, 2026, run 22, task LT-12) — GitHub run 52643906006 (27b9c54), all jobs passed on all three phones

The app in the emulator and three windows of the real desktop app (branch `web/desktop-ready`, version a064641) in Chrome, in one group call on the
throwaway server, on Android 14 and 16: `RealServerJourneyTest.groupCallWithDesktop` + `e2e/desktop.mjs`. **14 of 14 steps PASS on both**: Android calls,
desktop calls, sound both ways, muting, camera picture from the desktop, words translated both ways, closing a window and coming back, leaving and being
added again, four people, everyone leaving.

| Bug found by it | Before | Now |
|---|---|---|
| Someone leaves the group call and comes back: their first translated lines never showed on Android (their words are numbered from 1 again, and Android thought it had seen them) | step failed in run 52635740959 | fixed, passes |
| The last person on this phone never got to sign out: the next one couldn't be added to group calls ("Needs the latest Let Talk") | failed in the same run | fixed with the desktop's server file 09e, passes |
| A computer with a slow clock: Android asks only for messages newer than its own joining, and the desktop writes its own computer's time | read in the code; not seen failing on Android | new server file `09f`, NOT APPLIED; four people with a clock two minutes slow pass |
| After coming back, one connection to a desktop stayed on "Connecting..." for more than 30 s | once, run 52639643794, Android 16 | Android now makes a new connection after 10 s and says goodbye to the old one first. **The exact case was not reproduced**, so this fix is not proven by a test |

The likely cause of the last one is in the desktop app: it throws a fresh connection away when its list of people arrives a moment late. That was provoked on
purpose with desktop windows alone (12 s without sound) and with Android (a new step; Android gets through by restarting the connection).

**For the desktop builder** (nothing changed there):
1. `groupEngine.ts`, `onRoster`: don't drop a connection younger than about 4 s because the list doesn't show that person as joined yet (Android does this).
2. `groupSignaling.ts`, `send`: leave out `created_at`, so the server's clock counts. `watchIncoming` compares with the computer's clock too: more than 45 s ahead and group calls never ring (from reading, untested).
3. It doesn't send or show `{"type":"mute"}`: Android can't show that a desktop person is muted.

**"Somebody I blocked stays silent" is proven now.** Run 21 couldn't make it fail because the server's own rule already hides a blocked person's messages.
The check now takes that rule away (throwaway database only), so the app itself must keep quiet. With the app's part switched off on purpose both steps
failed (run 52635740959); with it on they pass.

Server order for group calls is now: 09, 09b, 09c, 09d, 09e, 09f. Android needs **09e**: without it no Android phone is listed for group calls.

**Not proven:** real phones, voices and networks, a real camera on Android's side (the emulator has none), an iPhone in the same call, the live server.

## The same group call with the desktop's newer version (Dec 30, 2026, run 23) — GitHub run 52738256139 (41d2918)

The desktop builder changed group calls in aee60de and asked for a new test with Android. App code on Android is unchanged; only the test and its server
moved. The whole run is green: 84 of 84 on Android 16, calls while closed 25 of 25 on Android 14, update and store code PASS. **16 of 16 steps PASS on Android 14** (not run again on Android 16 with the desktop; run 22 did that with the older desktop version).

New in the test: the crossed-out microphone in both directions (icon comes and goes, only on the right person), somebody who comes late or comes back sees
who is already muted (pictures from phone and desktop looked at), Cam's computer clock two minutes **fast** (used to never ring) with Dee's two minutes slow.
The three points for the desktop builder in run 22 are done there and confirmed from Android's side. The late list of people no longer costs a connection,
so that step no longer makes Android start a connection anew: **Android's restart after 10 s is UNTESTED with this desktop version** (from reading, they fit).

`server-NOT-APPLIED/09g_group_calls_fresh_invites.sql` is the desktop builder's file, copied unchanged. Server order for group calls: 09, 09b, 09c, 09d,
09e, 09f, 09g. Android doesn't need 09g; the desktop rings by the computer's own clock without it.

## Old call connection data goes, and coming back into a group call (Dec 30, 2026, run 24, task LT-17) — GitHub run 52773324225, all jobs passed on all three phones

**1. Server file `server-NOT-APPLIED/supabase_migration_v13_remove_old_call_data.sql` (NOT APPLIED), way back `supabase_migration_v13_UNDO.sql`.**
The live privacy policy says call connection data (network addresses two devices swap) is kept "only as long as needed to set up the call"; today it stays until the
account is deleted. With this file the server removes it once an hour when it is over an hour old, so nothing stays longer than about two hours. The call list and messages stay.
The hour counts from when the server got it (new column `call_signals.received_at`), not from the phone's clock. iPhone, Android and desktop need no update.
It doesn't depend on group calls; their data is removed too once 09 and 09f are there. Uses Supabase's timer `pg_cron`.

| Checked | Result | How |
|---|---|---|
| What goes, what stays, wrong phone clocks, nobody but the server can start it, twice, before and after group calls, table busy | PASS | `e2e/old-call-data-check.sh`, throwaway Postgres, on every run |
| The timer really removes it by itself | PASS | same script, real pg_cron, set to every minute only for the test |
| Way back, and putting it in again | PASS | same script |
| Android calls, group calls and the desktop app keep talking when it runs two hours into the call, and someone can still join after it | PASS on Android 14 and 16 | journey, `/__test/hours-pass` |
| The iPhone app with it | only read in the code: it reads each row once by its id and ignores columns it doesn't know | UNTESTED on an iPhone |
| The live Supabase project | UNTESTED | not touched |

**2. Real bug fixed: stuck on "Connecting..." after coming back into the same group call.** Run 52767888837 caught it (the desktop step "I leave and Cam adds me again").
While it rings again, the list of people still shows my first joining time. If the messages were read before the new list came, everything from before I left ran once more and
Android answered an offer nobody waited for. Now only the time of this stay counts, and an offer that arrives while mine is being written waits for it (`GroupCallManager.myJoin`, `makingOffer`).
New test `GroupCallRealTest.comingBackDoesNotRepeatOldMessages` forces the slow list; it passes on all three phones. It was not run against the old code, so that it would have failed there is not shown.
After the fix every connection in the desktop call came up within 1.2 s (the log now says how long each took: `LetTalkGroup: connected to`).
Not explained: in the red run, starting the connection anew after 10 s didn't help within the remaining 14 s either.

## The group call with the desktop's version 46b39a3, and lost messages (Jan 1, 2027, run 26) — GitHub run 53130579382 (a0fa1cd)

The desktop builder changed how group calls connect (LT-18: lost messages, two offers at once, starting a connection anew). Android's app code is unchanged;
the test, its server and the desktop version in `android.yml` moved. **20 of 20 steps PASS on Android 14.** The whole run is green: also 85 of 85 tests, update and store code on Android 16, calls while closed 25 of 25 on Android 14.
With this desktop version Android 16 is UNTESTED
(the 17 older steps passed there in run 52773324225 with aee60de).

Three new steps. The throwaway server says "saved" and throws the message away (`/__test/lose`); each step also checks that the messages really got lost:

| Lost | What happened | Result |
|---|---|---|
| my offer to Ben, and Cam's answer to me | Android started both connections anew after 10 s, up 0.5 s and 0.9 s later | PASS |
| Ben's offer to me | his desktop started anew, Android answered | PASS |
| my answer to Ben | his desktop started anew, Android dropped its half connection and followed | PASS |

So Android's restart after 10 s (UNTESTED in run 23, "not proven" in run 22) is proven for a connection that never came up because of a lost offer or answer.
The user sees "Connecting..." for about 11 s then. Still not explained: run 52767888837, where starting anew didn't help within 14 s.
Not covered: lost network details only, a lost "bye", an iPhone, real phones and networks.

## First-run product tour (coach marks) — branch `android/onboarding-tour`

Follows **docs/ONBOARDING_TOUR_SPEC.md** (copied to `android/tools/`, strings generated by
`android/tools/gen_tour_strings.py` into `res/values*/strings_tour.xml`, 12 languages, Arabic RTL).
Steps: Chats → Calls → Live subtitles (centered sample card) → Contacts → Invite (falls back to the
Contacts tab) → Language & voice (Settings tab) → Group calls (only when group calls are on).
The screen dims, the real control gets a rounded cut-out with a yellow outline, the tooltip has
Skip / Back / Next (Got it on the last), "2 of 7" and dots. Shows once per user ~0.6 s after the
main screen (never over a call); stored locally as `lettalk.tourSeen.v1.<userId>`; replay from
**Settings › Help › Show me around**. TalkBack: the app behind is hidden, the tooltip is announced
("2 of 7, Calls, …") and focus moves to Next; system Back ends the tour; reduced motion = no fade.
Emulator screenshots: `t..._tour_1_chats` … `t..._tour_7_group`.

## Build

- GitHub Actions builds `app-debug.apk` on every push to `android/*` (Actions → "Android build" → artifact `LetTalk-android-test`; store file: `LetTalk-store-bundle`). Small copies of every screenshot are also in the emulator job logs (`SHOT|` lines).
- **The app needs the public Supabase anon key** (the same value as `SUPABASE_ANON_KEY` in the iPhone's `Secrets.xcconfig`).
  It is not in the repo. Add it as a GitHub Actions secret named **`LETTALK_SUPABASE_ANON_KEY`**
  (or, locally, `LETTALK_SUPABASE_ANON_KEY=…` in `android/local.properties`). Without it the APK builds but shows
  "Server key missing" on Sign In. Never use the service-role key.

## Not done / still to check

1. **Real-device test** of Android⇄iPhone chat and calls both ways (the emulator test uses demo mode, not the server).
2. Speech recognition during calls depends on the phone's speech service (fed the call audio on Android 13+); needs a device test.
3. Answering from a Bluetooth headset while Let Talk is fully in the background may need the app opened on Android 14+ (mic permission rules); to verify on a device.
4. Location / contact-card messages: built, see above; to try with a real iPhone.
5. Play: Data safety and permission drafts in `play/`; listing text, icon and banner drafts there too; screenshots: see run 12. Signing is ready for the owner's key (`SIGNING.md`).

## Decisions that were already made (Dec 31, 2026, run 25)

No new Android job and no newer desktop version, so no app code changed and nothing was built; the last test result is still run 52773324225.
Three points were listed as open although the owner had settled them. Drafts and lists now say so:
- **Google push:** yes, only as the wake-up signal, next to "Always ready for calls" (Dec 20). Still to do: the steps in `server-NOT-APPLIED/SETUP_FCM.md`. Still open: Google may refuse "Always ready" in the store version; may it be left out there once push works?
- **Contact email:** lettalksupport@gmail.com. The website files in this repo still show support@lettalkapp.com.
- **Google Play developer account:** exists. Still to check: personal or company, and active.

## Server-side items waiting for Skreet (NOT applied) — `android/server-NOT-APPLIED/`

- `supabase_migration_v11_realtime_calls_messages.sql` — put `calls` + `messages` in the Realtime publication (instant ringing for the always-ready service). No RLS or data change.
- `supabase_migration_v13_remove_old_call_data.sql` — removes call connection data after one to two hours, as the live privacy policy promises. Way back: `supabase_migration_v13_UNDO.sql`. See run 24.
- Optional Google push wake-up: `supabase_migration_v12_android_fcm_tokens.sql` (allow `push_tokens.kind='fcm'`), `fcm_sender.ts` + `FCM_PUSH_FUNCTION_CHANGES.md` (send-voip-push / send-message-push, FCM HTTP v1), secret `FCM_SERVICE_ACCOUNT_JSON`, and `google-services.json` in the app — step by step in `SETUP_FCM.md`.
- GitHub secret `LETTALK_SUPABASE_ANON_KEY` (public anon key) so the real build can sign in; without it the app shows "Server key missing".

## Before Google Play

1. Anon key secret; apply v11 (and, if wanted, the push wake-up items).
2. Device test Android⇄iPhone.
3. Release keystore + Play App Signing; Data safety (microphone, camera, contacts hashed, speech text sent for translation, account deletion); declarations for full-screen intent (calling app), foreground services (microphone, remote messaging), battery-optimisation exemption (calling app), MANAGE_OWN_CALLS.
