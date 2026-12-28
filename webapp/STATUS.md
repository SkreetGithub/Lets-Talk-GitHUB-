# Let Talk desktop: status

Branch `web/desktop-ready`. Updated Dec 27, 2026, 9:25 PM ET (run 4). Nothing is live. No server, website or key was touched.

## Run 4: installing from the browser
New test `npm run e2e:install`: Chrome really installs the finished build, then the test cuts the internet, breaks the host and publishes a new version.
On the old code 2 of 20 passed. Now 20 of 20, four runs in a row. One-to-one 49 of 49 and group 29 of 29 still pass.
1. The part that makes the app work offline often never started (it waited for a page event that had already passed). When it did start, it saved
   only some of the files, so opening without internet could show a blank page. Now the first visit saves everything, in all 12 languages.
2. A host outage page (or a connection that never answers) replaced the app. Now the saved copy opens, after 4 seconds at most.
3. After a release, a window that was still open could ask for files that no longer existed, and a web page could be saved as a program file. Both fixed.
4. New: "A new version of Let Talk is ready. [Update]" bar. It never reloads by itself and waits until a call is over. Looks for a new version when
   opened and once an hour.
5. New: Install button on the start page and in Settings > About, or the steps for Chrome, Edge and Safari. Hidden once installed. 12 languages.
6. The app claimed a custom title bar it has no layout for (window buttons could have covered the page). Removed.

UNTESTED: a person clicking through Chrome's own install question (the test uses Chrome's install command), real Mac and Windows, Edge, Safari's Add to Dock.
Mac and Windows packages: ARCHITECTURE.md doesn't call for them, and the installed web app gives its own window and icon. Not built.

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
npm run e2e:install             # 20 steps, installing, offline and new versions. No database needed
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
Close the UNTESTED rows in FEATURES.md that need no real service, each with a step in e2e/flow.mjs: add by email, pin a chat, change number,
reset password button, call alert in the background, the voice page, changing microphone or camera during a call.

## After that
- Then the Chrome extension (side panel), only when the above is finished. Seams are described in ARCHITECTURE.md.
- Test for: muted before being added to a group call. Run the iPhone group ringing function against a pretend Apple server.

## Only Skreet can do
1. Say yes to `server-changes/01` (sign-in addresses) and `02` (put it on app.lettalkapp.com). Both are needed to go live.
2. `10` Apple sign-in for browsers. Without it, people who joined with Apple can't use the desktop version.
3. One test call between the desktop version and his iPhone, once there is a test address.
4. Later: group calls (`server-changes/GROUP_CALLS_WHAT_IT_NEEDS.md`), `04` alerts when closed, `07` and `08` payments.
