# Internal testing (DRAFT, Dec 28, 2026)

The first upload should go to **Internal testing** (up to 100 people by email address, no public page). It is still an upload to Google, so the owner does it or says yes to it.

## Owner, once
1. The server key as a GitHub secret and the upload key (`../SIGNING.md`). Without both, the finished file can't be used: today it is unsigned and can't sign anybody in.
2. Play Console: create the app (name, English, App, free or paid. **Free can't be changed to paid later**), Testing, Internal testing, add a list of email addresses.
3. Upload the `.aab` from the artifact `LetTalk-store-bundle` of a green run on all three test phones (`../SIGNING.md`; files are kept 3 days), and `mapping.txt` with it.
4. Paste the notes below, save, start the internal test, send the link to the testers.
5. A personal developer account made after November 13, 2023 must also run a **closed** test with at least 12 people for 14 days before going public. A company account doesn't. [The owner has a developer account already; check in Play Console whether it is personal or a company one, and from when.]

## Release notes (500 letters at most)
> First test version for Android. Calls, video calls and messages with translation, translator with voice and camera, 12 languages. Please try calls between two phones, also with the screen locked, on Wi-Fi and on mobile data, and with a
> Bluetooth headset. Group calls are not in this version.

## What testers should try, because no emulator can
Write down: phone model, Android version, what you did, what happened, the time.

| # | Try | Should happen |
|---|---|---|
| 1 | Two Androids: A calls B, B answers, both speak | both hear each other within a few seconds, no echo |
| 2 | Android and iPhone, both ways | the same, with subtitles in each language |
| 3 | B's phone locked, screen off for 10 minutes, then A calls | rings, screen lights up, Answer works without the PIN |
| 4 | Let Talk swiped away on B, then A calls | rings within about 15 seconds |
| 5 | B's phone restarted, Let Talk not opened, then A calls | rings |
| 6 | During a call: speaker on and off, plug in a cable headset, connect Bluetooth, disconnect it | the sound follows; after "speaker off" it goes back to the headset |
| 7 | During a call: leave the Wi-Fi so the phone goes to mobile data | "Disconnected" for a moment, then on again. Android to Android only; with an iPhone this may end the call |
| 8 | A third person calls during a call | the call goes on, afterwards "Missed Call" with the name |
| 9 | Video: camera on in the middle of a call, switch the camera | picture on both sides, writing in the back camera is readable |
| 10 | Speak without pausing for a minute with translation on | all sentences arrive, in order |
| 11 | A message of 3,000 letters, sent and translated, once with "Standard" and once with "Advanced" (Settings, Language) | complete, no missing end |
| 12 | Samsung, Xiaomi, OnePlus: overnight, then call | rings (these makers stop apps in the background) |
| 13 | Sign up, forgot password, Sign in with Google, delete the account | each works, and after deleting nobody finds the account |

**Stop and don't go public** if: a call doesn't connect, a locked phone doesn't ring, a translation is wrong in a way that changes the meaning, or the app closes by itself.
