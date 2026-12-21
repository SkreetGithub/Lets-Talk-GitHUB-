# iPhone: group calls + first-run tour — status

Branch `ios/group-calls-tour` (from `origin/main`). Specs followed: `docs/GROUP_CALLS_SPEC.md`
(updated version at a6b3588, payload `type: "group_call"`), `docs/NOT_APPLIED_09_group_calls.sql`,
`docs/NOT_APPLIED_10_send-group-call-push/` and `docs/ONBOARDING_TOUR_SPEC.md` on
`origin/feat/group-calls-spec`. Desktop reference: `webapp/src/core/calls/group*.ts` and
`webapp/src/ui/Tour.tsx` on `origin/web/desktop-app`.

**Nothing on the server was changed.** The group tables and `send-group-call-push` are still NOT
APPLIED. That is why group calls ship **OFF**.

## Flags (new file `GroupCalls/GroupCallsFeature.swift`; Config.swift is untouched)

```swift
extension Config {
    static let groupCallsEnabled = false     // OFF until the SQL + Edge Function are live
    static let onboardingTourEnabled = true  // UI only, no network
}
```

**To turn group calls on:** apply `NOT_APPLIED_09_group_calls.sql`, deploy
`send-group-call-push`, then change `groupCallsEnabled` to `true` and build. Nothing else.

## Not compiled here

This was written on Linux (no Xcode, and the Swift toolchain download host is blocked). What was checked:

- **Syntax:** every new and changed Swift file was parsed with the tree-sitter Swift grammar,
  with **0 errors**. The same check gives 0 errors on all 85 existing files, so it is a fair
  syntax check. It does **not** check types.
- **WebRTC API names** were checked against the real headers of the WebRTC M139 package that the
  project uses (stasel/WebRTC 139.x): `RTCRtpEncodingParameters.networkPriority/bitratePriority/maxBitrateBps/maxFramerate`,
  `RTCRtpSender.track` (settable), `RTCRtpTransceiver.mediaType`, `RTCSdpType.rollback`,
  `RTCVideoSource.adaptOutputFormat(toWidth:height:fps:)`, `kRTCMediaConstraintsIceRestart`.
- Patterns copy what the app already does: Supabase queries and `rpc`, polling Tasks, `Backend.call`,
  the CallKit/PushKit code and the call window.
- `strings` files: all 12 parse, no duplicate keys, every key used in code is present, and the
  `%@`/`%ld` placeholders match English in every language.
- No `!` force unwraps, `try!`, `fatalError` or `as!` in new code.

If Xcode reports an error, it is most likely in one of these places: the Swift 6 language-mode
`Sendable` warnings (the project uses Swift 5 mode, so they should only be warnings), or the
`@MainActor` closure types in `GroupSignalingService.startWatchingInvites/watchSignals`.

## Files added (all inside the synced folder; nothing to add to the project by hand)

The project uses `PBXFileSystemSynchronizedRootGroup` for `Let Talk 3.0/`, so Xcode picks up new
files and folders automatically. **`project.pbxproj` was not edited.**

| File | What it is |
|---|---|
| `Let Talk 3.0/GroupCalls/GroupCallsFeature.swift` | The two flags, max 4 people, app version string |
| `Let Talk 3.0/GroupCalls/GroupSignalingService.swift` | New tables and RPCs only: device registration, create/invite/set state/supported, invite poll (1.5 s), roster, per-recipient signals (0.5 s), `send-group-call-push` |
| `Let Talk 3.0/GroupCalls/GroupCallManager.swift` | Mesh engine with its own factory (created lazily): newest joiner offers, polite/impolite glare rule with rollback, ICE restart (2 tries), 20 s give-up, roster-driven links, `bye`, adaptive video (2 people 720p30/1.5 Mbps; 3–4 people 360p15/500 kbps; audio high priority), automatic audio-only fallback, speaker highlight |
| `Let Talk 3.0/GroupCalls/GroupTranslationSession.swift` | Recognize speech once and send the original words; each receiver translates; per-speaker subtitles (cleared after 6 s); one translated voice at a time (active speaker only, queue ≤ 3, drop items older than 8 s, duck that speaker to 25 %); echo guard; mute stops recognition |
| `Let Talk 3.0/GroupCalls/GroupCallPushRouter.swift` | PushKit `group_call` handling with its **own** CXProvider (see below) |
| `Let Talk 3.0/GroupCalls/GroupCallCoordinator.swift` | Call window, starting the invite poll and registration, "Add person" (adder and receiver), keeping 1-on-1 and group calls from overlapping, the `{"type":"group"}` hook |
| `Let Talk 3.0/GroupCalls/GroupCallView.swift` | 2×2 grid, yellow speaker ring, per-tile subtitles, controls (mute, camera, audio only, speaker, flip, translation, Add person, leave), incoming screen |
| `Let Talk 3.0/GroupCalls/GroupCallEntryPoints.swift` | "New group call" button (Contacts), "Add person" button (1-on-1 call screen), people picker |
| `Let Talk 3.0/Onboarding/ProductTour.swift` | Tour state, the 7 steps, seen-state, `.tourTarget()` marker |
| `Let Talk 3.0/Onboarding/ProductTourOverlay.swift` | Spotlight overlay and tooltip (accessibility, reduced motion, right-to-left) |
| `Let Talk 3.0/Onboarding/MainScreenAddOns.swift` | `.letTalkAddOns(showSettings:)`: the one main-screen hook, plus the "Show me around" row |
| `*.lproj/Localizable.strings` (12) | 71 new keys each (`tour.*` from the spec, `group.*`), appended at the end |

## Existing files touched (19 lines in total)

### `CallKitManager.swift`: PushKit routing (+3)
```diff
         let dict = payload.dictionaryPayload
+        // Group-call pushes ("type": "group_call") are reported by their own handler, which always
+        // reports to CallKit and calls completion. Returns false for every 1-on-1 push.
+        if GroupCallPushRouter.shared.handleIfGroupPush(dict, completion: completion) { return }
         let callId = (dict["call_id"] as? String) ?? UUID().uuidString
```
**Why it's safe:** `handleIfGroupPush` returns `false` unless the payload has `type == "group_call"`
(or `kind == "group"`). The 1-on-1 payload from `send-voip-push` is
`{caller_id, caller_name, call_id, video}` and has neither key, so 1-on-1 pushes take exactly the
same path as before. This check runs whatever the flag is set to (see below).

### `WebRTCCallManager.swift`: 1-on-1 data channel (+1)
```diff
         if handleVideoPacket(data) { return }
+        if GroupCallUpgrade.handleOneToOnePacket(data) { return }   // false unless group calls are on
```
**Why it's safe:** with the flag off, the function returns `false` on its first line before it
parses anything, so every packet goes to `LiveTranslationSession` as before. With the flag on, it
only takes `{"type":"group","call_id":…}`. Before this change, that packet reached
`LiveTranslationSession`, which ignored it (`default: break`).

### `MainTabView.swift`: tour + group start-up hook, tour targets (+3)
```diff
+        .letTalkAddOns(showSettings: $showSettings)   // product tour + group calls (Onboarding/, GroupCalls/)
 ...
                     TabButton(tab: tab, selectedTab: $selectedTab, namespace: namespace)
+                    .tourTarget(tab.tourTarget)
 ...
                 .buttonStyle(PlainButtonStyle())        // the "More" button (where Settings lives)
+                .tourTarget(.settings)
```
**Why it's safe:** `.tourTarget` is only an anchor preference, with no layout or behaviour change.
The add-ons modifier adds an overlay that exists only while the tour is showing, and calls
`GroupCallCoordinator.startIfNeeded()`, which returns at once when the flag is off.

### `CallInterfaceView.swift`: "Add person" in the 1-on-1 controls (+5)
```diff
+                    if GroupCallsFeature.isEnabled && callManager.callStatus == .connected {
+                        AddPersonCallButton()
+                            .frame(maxWidth: .infinity)
+                    }
```
**Why it's safe:** with the flag off the button is never created, and the row is the same as before.

### `ContactsView.swift`: "New group call" (+5)
```diff
             .toolbar {
+                if GroupCallsFeature.isEnabled {
+                    ToolbarItem(placement: .topBarLeading) { NewGroupCallButton() }
+                }
```
**Why it's safe:** flag off means no item.

### `SettingsPages.swift`: Settings › Help & Legal › "Show me around" (+1)
```diff
             Section {
+                if ProductTour.isEnabled { TourReplayRow() }
                 Link(destination: LegalURLs.support) {
```
**Why it's safe:** it is a single row. Tapping it closes Settings and starts the tour.

### `AuthManager.swift`: delete this install's `group_call_devices` row before sign-out (+1)
```diff
     func signOut() async throws {
+        await GroupCallCoordinator.shared.stopForSignOut()   // no-op unless group calls are on
```
**Why it's safe:** its first line is `guard GroupCallsFeature.isEnabled else { return }`. With the
flag on, everything in it is best effort and nothing throws.

## Push routing and CallKit: the exact handling

`pushRegistry(_:didReceiveIncomingPushWith:for:completion:)` (PushKit queue = main):

1. **First**, `GroupCallPushRouter.handleIfGroupPush(dict, completion:)`:
   - The payload is not a group payload (no `type == "group_call"` and no `kind == "group"`): it
     returns `false` and the old 1-on-1 code runs unchanged.
   - The payload is a group payload: it **always** reports a call to CallKit, using its **own**
     CXProvider (created lazily, `supportsGrouping = false`, one CallKit call per group call, new UUID,
     caller name "Ana + 2"), and calls PushKit's `completion` exactly once, in
     `reportNewIncomingCall`'s completion handler. It never reads `call_id`, so the group push can
     never be treated as a 1-on-1 call or reach `answerCall`.
2. **Flag OFF** (or the payload has no `group_call_id`): it reports the call, then immediately calls
   `reportCall(with:endedAt:reason: .unanswered)`. This meets the iOS rule that every VoIP push
   reports a call, so iOS won't kill the app or stop VoIP pushes. Nothing rings for more than a
   moment and nothing touches the network. (While the flag is off, no `group_call_devices` row is
   ever written, so the server never sends these pushes to this phone anyway.)
3. **Flag ON**: it reports a ringing call, then:
   - It marks the invite as announced, so the in-app poll doesn't ring the same call a second time.
   - If I'm already in a 1-on-1 or group call, it ends the CallKit call (`unanswered`) and leaves
     the invite as `invited`, like the in-app poll does.
   - Otherwise it sets my state to `ringing` and checks the roster every 2 s. If the call ended or
     my state is no longer invited/ringing (for example, answered or declined on another device), it
     ends the CallKit call (`remoteEnded`). After about 46 s it sets `missed` and ends it.
   - **Answer** (`CXAnswerCallAction`): wait up to about 6 s for the signed-in user (the app may
     have been woken from closed), then
     `GroupCallManager.joinExisting(group_call_id)` → `set_group_call_state('joined')` → offer to
     everyone joined. `fulfill()` on success, `fail()` otherwise (also if a 1-on-1 call is busy).
   - **End/Decline**: leave if joined, otherwise `declined`.
   - **Mute** from the iPhone call UI mutes the group call and its translation.
   - When the group call ends in the app, `reportEnded(groupCallId:)` closes the CallKit call.
4. **How the app finds the invite after a push:** the payload's `group_call_id` is the
   `group_calls.id`. Answering joins that call directly. The roster and the other members are read
   from `group_call_participants` (RLS: participants only). The in-app 1.5 s poll
   (`state = 'invited'`, `invited_at` within the last 45 s) finds the same invite when the app is open.

The 1-on-1 CXProvider, its delegate, its UUID map and `push_tokens` are not touched.
`group_call_devices.voip_token` stores the same PushKit token this install already has
(`UserDefaults "voipPushToken"`).

## Device registration (flag ON only)
After sign-in, when the main screen appears, and again 20 s later (in case PushKit hands over the
token late), the app upserts `group_call_devices`: a random `device_id` stored in UserDefaults
(`lettalk.deviceId.v1`), `user_id`, `platform 'ios'`, `app_version` (for example `ios-1.0(4)`),
`voip_token` and `updated_at`. The row is deleted on sign-out.

## Design choices and differences from desktop
- **One call engine at a time on iPhone.** Running two WebRTC audio engines at once on iOS risks
  broken audio, so "Add person" works like this:
  - Adder: create the group call → ring → send `{"type":"group","call_id"}` on the 1-on-1 channel →
    wait (up to 15 s) until the partner shows as `joined` → end the 1-on-1 call → start group media.
    The partner's offer is already waiting and gets answered.
  - Receiver: end the 1-on-1 call → join the group call → offer to the adder.
  - The cost is about 1–2 s of silence instead of desktop's seamless overlap. If the partner doesn't
    join within 15 s, the 1-on-1 call continues and the adder sees "Couldn't add people right now".
- A 1-on-1 call ringing **during** a group call is declined. Answering or placing a 1-on-1 call
  (for example from the lock screen) leaves the group call. This is done by watching
  `WebRTCCallManager.$callStatus` from the new code, with no change to the 1-on-1 code.
- The group engine has its **own** `RTCPeerConnectionFactory`, created only when a group call
  starts. With the flag off it is never created.
- Camera off and audio-only both set the video sender's track to `nil`. The video m-line is always
  present, as the spec requires.
- The tour's "invite" step falls back to the Contacts tab (the iPhone has no QR button on the main
  screen; My QR is inside Settings). The "group" step points at the Contacts tab when the toolbar
  button can't be measured. The spec allows both fallbacks.
- The tour's seen-state is per user and per device, so people who update the app see the tour once too.

## Test checklist for Xcode

1. **Build**: Product › Clean Build Folder, then build for a device. It should build with 0 errors
   (Sendable warnings, if any, are fine). Check that `GroupCalls/` and `Onboarding/` appear in the
   navigator automatically.
2. **Flag OFF (as shipped), 1-on-1 must be unchanged:**
   - [ ] Voice and video calls from iPhone to iPhone or desktop: ring, answer, audio both ways,
         camera on/off, mute, speaker, hang up from either side.
   - [ ] Live translation subtitles and translated voice still work in a 1-on-1 call.
   - [ ] The app is closed or the phone is locked, and a 1-on-1 call comes in: the CallKit ring
         appears, answering it connects, hanging up closes the iPhone call UI.
   - [ ] The 1-on-1 call screen has no "Add person" button. Contacts has no group button.
   - [ ] Settings › Help & Legal shows "Show me around".
   - [ ] Optional: send a fake VoIP push with `{"type":"group_call","group_call_id":"X"}` (for
         example from the Push Notifications Console). The phone shows a call for a moment and
         ends it straight away. The app is **not** killed, and a normal 1-on-1 VoIP call afterwards
         still rings.
3. **Tour:**
   - [ ] Fresh install (or a new user) → after sign-in and picking a number, the tour appears
         about 0.6 s after the main screen.
   - [ ] Steps: Chats, Calls, Live subtitles (centered card with sample), Contacts, Invite (on
         Contacts), Language & voice (on "More"), plus Group calls when the flag is on. "1 of 6"
         (or 7), dots, Back from step 2, "Got it" on the last step.
   - [ ] Skip or Got it ends it. Relaunching doesn't show it again. Settings › Help & Legal ›
         "Show me around" closes Settings and replays it.
   - [ ] Tapping the dimmed area or the highlighted tab does nothing.
   - [ ] VoiceOver: each step reads "Step x of y, Title, Body", focus lands on Next, and the
         two-finger scrub skips.
   - [ ] Settings › Accessibility › Reduce Motion on: steps change with no animation.
   - [ ] Switch the app language to **Arabic**: the tooltip text and buttons are right-to-left,
         and the spotlight still sits on the right tab. Spot-check Japanese and Hindi.
4. **Flag ON** (after the SQL and Edge Function are live; set `groupCallsEnabled = true`):
   - [ ] Launch, sign in → a `group_call_devices` row exists for this install, with `voip_token`.
   - [ ] Contacts › group button → pick 2 → video call → Android and desktop ring. Their tiles
         appear in a 2×2 grid.
   - [ ] With 3 people, video looks like 360p and is smooth. Add a 4th person with "Add person" →
         4 tiles. Try adding a 5th: the button is hidden, and the server would reply GROUP_FULL.
   - [ ] Speaker highlight (yellow ring) follows whoever talks.
   - [ ] Each person speaks a different language: each tile shows "Name: translated text". Only
         one translated voice plays at a time, and the speaker's own voice is ducked meanwhile.
   - [ ] Mute stops your subtitles. Camera off shows your initials tile to others. "Audio only"
         stops your video for others.
   - [ ] A 1-on-1 call with an Android or desktop user → Add person → the third person rings →
         the 1-on-1 call becomes the group call (expect a short pause).
   - [ ] The desktop adds the iPhone user during a 1-on-1 call → the iPhone moves into the group call.
   - [ ] iPhone locked or app closed → someone starts a group call with you → CallKit rings
         ("Ana + 1") → answer → you're in the grid. Decline → the others see you declined.
   - [ ] Everyone else leaves → "Everyone left" → the screen closes.
   - [ ] Sign out → the `group_call_devices` row is gone.
