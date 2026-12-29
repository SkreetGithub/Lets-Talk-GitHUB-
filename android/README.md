# Let Talk — Android (UI shell)

The Android version of Let Talk, built with Kotlin + Jetpack Compose.

**Status:** connected to the Let Talk server (same Supabase project, tables and functions as the
iPhone app): sign-in, number picker, chats with translation, contacts/QR, calls (WebRTC, same
signaling as iOS) with live translation, 12 languages. See **[STATUS.md](STATUS.md)** for what works,
what is stubbed, and the server items waiting for approval (`server-NOT-APPLIED/`).

Screens: Sign In, Sign Up (name, translated voice, email, password), Get Your Let Talk Number
(state → area code → 5 numbers → hold to lock in), Chats, Chat (translated bubbles with Show
Original, block/report), Calls (long-press menu), Contacts (long-press menu), Add Contact,
New Message, Translator, Settings (menu with arrows, language, My Let Talk Number, delete
account), and the Call screen (ringing → connected, translated subtitles, camera box only after
connecting).

## Build
- GitHub builds a test app automatically on every push to an `android/*` branch
  (Actions → "Android build" → artifact `LetTalk-android-test` → `app-debug.apk`, kept 3 days).
- An ordinary push tests on one phone (Android 16). `[all phones]` in the commit message, or "Re-run all jobs", tests on all three: do that before a release.
- Or open this `android/` folder in Android Studio (JDK 17) and press Run.

The app needs the public Supabase anon key: GitHub secret `LETTALK_SUPABASE_ANON_KEY`, or
`LETTALK_SUPABASE_ANON_KEY=…` in `android/local.properties` (git-ignored). Never a service-role key.

UI strings: `python3 android/tools/gen_strings.py` regenerates `res/values*/strings_ios.xml` from the
iPhone's `Localizable.strings`.
