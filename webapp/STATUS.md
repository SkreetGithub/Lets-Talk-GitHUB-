# Let Talk desktop: status

Branch `web/desktop-ready`. Updated Dec 27, 2026, 3:35 PM ET (run 3). Nothing is live. No server, website or key was touched.

## Run 3: every screen looked at, plan screens translated, calls that get cut off
Pictures: 27 screens at 1280, 1440 and 1920, light and dark (162), plus all of them in the other 11 languages at 1280 light.
`scripts/gallery.mjs` also checks for cut-off, faint and overflowing text and broken pictures. The first run found 189 problems (some were false alarms); now 0.
1. Icon said "LET'S TALK". The corrected one isn't in the repo (it's on Skreet's Mac), so the same edit was made here: `docs/icon-1024-let-talk.png`.
   The iPhone and Android folders still have the old icon. People who already opened the app get the new one (offline copy renamed to v2).
2. Fixed: message previews chopped mid-letter, faint red text, invisible "Hold to Lock In" and "Coming soon" in the dark, huge online dot, Settings and
   Translator stuck to the left on big screens, German menu name and plan text too wide, uneven plan cards.
3. Plan and company sign-in screens: all 12 languages. Removed the wrong iPhone price line and "Desktop app for Mac and Windows" (it runs in the browser today).
4. Closing the window during a one-to-one call left the other person on "Connecting...". Now it ends within seconds. While ringing: stops and counts as missed.
5. After a crash or lost connection the other person waited over a minute. Now 20 seconds, then "The call was cut off.", and the call record is closed.
6. Tests added: translation off stays off (one-to-one), and the three cases above. One-to-one 49 of 49, group 29 of 29, run at the same time on a busy machine.

Known limit: the "I'm closing" message can get lost on a very slow computer (seen twice in tests before it was sent earlier). Then rule 5, or the 45 second ring limit, ends the call.

## Run 2: group calls finished and tested, switch still off
First time on the real group call SQL, with five people in browser windows. Most steps failed at first. Fixed:
1. A group call rang without any sound, and showed no notification when the tab was in the background.
2. Someone who left or declined never rang again when added back, and old connection messages were replayed to them.
3. Someone who never answered showed "Calling..." forever and kept one of the four places.
4. Closing the window, or a crashed computer, left a frozen picture for everyone else, and the call never ended.
5. A refused camera ended the call. Now it becomes a voice call, like one-to-one. A refused microphone no longer leaves the caller waiting.
6. Hanging up while the browser asked for the microphone still rang everyone.
7. "Allow Incoming Calls" off was ignored.
8. "Turn translation off" switched itself back on. The same mistake was in one-to-one calls; fixed there too, but only the group one has a test.
9. A second person signing in on the same computer never got group calls, and signing out kept the computer registered.
10. A phone still ringing could pull its owner out of the call they answered on the computer (server file `09c`).
11. Muted, then moved into a group call: you were unmuted (fix is in, UNTESTED). Three people left a hole in the picture. Group texts were English only.

What the server part needs, and the known limits: `server-changes/GROUP_CALLS_WHAT_IT_NEEDS.md`.

## Bugs found and fixed in run 1
1. The unread dot never went away with a real database.
2. Unanswered calls were never marked missed, so the other side could keep ringing (the update was never sent).
3. Opening without internet asked people to pick a NEW number.
4. "Show Online Status" off on the iPhone was ignored: the desktop showed them online.
5. "Allow Incoming Calls" off was ignored: the desktop rang.
6. The voice picked at sign-up was lost.
7. Signing in on an English computer changed a Spanish speaker's account to English.
8. Hanging up while the browser asked for the microphone still rang the other person.
9. If the person answering had no microphone, the caller was left ringing.
10. A shared contact showed as raw code. An email with `_` could match the wrong person. "No connection" was reported as "isn't on Let Talk".
11. "Online" stayed on forever for someone who closed the app. Phone numbers read backwards in Arabic.

## Run the tests
```
npm ci && npm run build
npm run e2e:group               # 29 steps, group calls, five people
npm run e2e                     # 49 steps, needs Postgres 16 and Playwright. E2E_SHOTS=folder keeps pictures
node scripts/i18n-check.mjs     # every text in all 12 languages
npx vite &                      # then:
node scripts/gallery.mjs folder [--lang=de]   # every screen, with checks
node scripts/loopback.mjs; node scripts/group-loopback.mjs; node scripts/smoke.mjs; node scripts/tour-check.mjs
```
The Journey's sign-in, storage and web API are small local copies written for the test (e2e/server.mjs). The database, its
access rules and delete-account are the repo's own. It does NOT prove: real Supabase, Google translation and voices,
speech recognition, calls across two networks, or a call with a real iPhone.

## Next exact task
Install from the browser: serve the production build, check that Chrome accepts it as installable, opens offline from the installed copy, and picks up
a new version. Add a clear Install button and Safari/Edge steps if missing. Mark PASS only with a test result.

## After that
- Unsigned Mac and Windows test packages, if ARCHITECTURE.md still calls for them. Then the Chrome extension.
- Test for: muted before being added to a group call. Run the iPhone group ringing function against a pretend Apple server.
- UNTESTED rows in FEATURES.md that need no real service: add by email, pin a chat, change number, reset password button, call alert in the background.

## Only Skreet can do
1. Say yes to `server-changes/01` (sign-in addresses) and `02` (put it on app.lettalkapp.com). Both are needed to go live.
2. `10` Apple sign-in for browsers. Without it, people who joined with Apple can't use the desktop version.
3. One test call between the desktop version and his iPhone, once there is a test address.
4. Later: group calls (`server-changes/GROUP_CALLS_WHAT_IT_NEEDS.md`), `04` alerts when closed, `07` and `08` payments.
