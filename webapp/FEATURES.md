# Feature list: iPhone app and desktop version

Updated Dec 27, 2026, run 3. "Group journey" = `npm run e2e:group`, five people, group switch on. "Journey" = `npm run e2e`: three made-up people in real browser windows, on a
throwaway database built from this repo's SQL files. PASS = that test was seen passing. Anything else is UNTESTED.

| Feature | iPhone | Desktop | Tested |
|---|---|---|---|
| Email sign-up, sign-in, sign-out, wrong password | Yes | Yes | PASS, Journey |
| Password reset email, new password screen | Yes | Yes | Request button UNTESTED in the Journey; the email link needs server-changes/01 |
| Google sign-in | Yes | Yes | UNTESTED, needs the real service and server-changes/01 |
| Apple sign-in | Yes | Written, hidden | UNTESTED, needs server-changes/10. **People who joined with Apple can't get in until then** |
| Pick a Let Talk number | Yes | Yes | PASS, Journey |
| Change number once a year | Yes | Yes | UNTESTED |
| Translated messages, original, read receipts, unread count | Yes | Yes | PASS, Journey. Translation itself is made up in tests |
| Photo, document, voice message | Yes | Yes | PASS, Journey, browser to browser |
| Send location, share a contact, add a shared contact | Yes | Yes (new) | PASS, Journey |
| Failed message: Send Again; copy a message | Yes | Yes (new) | PASS, Journey |
| Pin a chat | Yes | Yes | UNTESTED |
| Delete a chat for me only | Yes | Yes | PASS, Journey |
| Contacts by number | Yes | Yes | PASS, Journey. By email: UNTESTED |
| QR: show mine, read a picture, scan with the camera | Yes | Yes (camera new; pictures now work on Windows too) | PASS, Journey |
| Find friends from the phone's address book | Yes | No | Not possible in a browser on a computer. Left out on purpose |
| Voice and video call, camera on/off, mute, hang up, history | Yes | Yes | PASS, Journey, browser to browser on one computer |
| Call between a browser and a real iPhone | n/a | Same rows and packets | **UNTESTED**, needs a real iPhone |
| Live translated subtitles and spoken translation | Yes | Yes (speaking needs Chrome or Edge) | PASS, Journey, with pretend speech recognition and made-up translation |
| Declined, no answer, caller hangs up, camera or microphone refused | Yes | Yes (fixed) | PASS, Journey |
| Translator tab: 44 languages, speak, listen, history, favorites | Yes | Yes (new). No text scan from a photo | PASS, Journey. Speaking into it: UNTESTED |
| Block, unblock, report | Yes | Yes | PASS, Journey |
| Show Online Status, Allow Incoming Calls, notification choices | Yes | Yes (new), shared with the iPhone | PASS, Journey |
| Alerts while the window is in the background | Yes | Yes (messages new) | Message PASS, Journey. Call alert UNTESTED |
| Alerts when the app is closed | Yes | No | Needs server-changes/04 |
| Light, dark, system | Yes, plus color themes | Yes (switch new). No color themes | PASS, Journey |
| Microphone, speaker, camera, video quality, mirror | Partly | Yes (new), with a test view | Test view PASS. Changing devices in a call: UNTESTED |
| Translated voice choice | Yes | Yes | Saving at sign-up fixed and seen working; the voice page UNTESTED |
| 12 app languages, Arabic right to left | Yes | Yes | PASS: every text has all 12 (`scripts/i18n-check.mjs`), Arabic in Journey. New texts, plans and company sign-in included, were not read by native speakers only |
| Delete account | Yes | Yes | PASS, Journey, runs the repo's real delete-account code |
| No internet: banner, opening, retry | Yes | Yes (new) | PASS, Journey |
| Group calls up to 4: start, add someone, leave, be added back, subtitles per person, background alert, 12 languages | Written, not released | Finished, behind a switch, off | PASS, Group journey, on the real group call SQL. With Android or an iPhone: UNTESTED. Needs `server-changes/GROUP_CALLS_WHAT_IT_NEEDS.md` |
| Install from the browser: Install button, own window, opens without internet, picks up new versions | n/a | Yes | PASS, `npm run e2e:install`, Chrome for Testing on Linux. Real Mac and Windows, Edge and Safari: UNTESTED (only the wording of their steps is tested) |
| Mac and Windows packages | n/a | No | Not started |
| Paid plan screens | n/a | Yes, waitlist only, no payment | PASS, `scripts/smoke.mjs` and `scripts/gallery.mjs`, 12 languages |
| Closing the window, or a crash, during a one-to-one call | n/a | Yes (new) | PASS, Journey, between two browsers. With an iPhone on the other end: UNTESTED |
| Every screen at 1280, 1440, 1920, light and dark | n/a | Yes | PASS, `scripts/gallery.mjs`, 162 pictures |
