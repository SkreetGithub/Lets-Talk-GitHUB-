# Google Play: Data safety and permission answers (DRAFT, Dec 28, 2026)

Written from the code on `android/play-ready` and Google's own pages, read Dec 28, 2026. Nothing was sent to Google. Check each
answer in Play Console on the day: Google changes the forms.

## Settle these first

1. **"Always ready for calls" may be refused.** It runs as a foreground service of type `remoteMessaging`. Google describes that type as
   relaying text messages to another device (its example: a web client linked with a QR code), and wants a video showing it.
   Keeping a connection open for calls is not that. [Google's page](https://support.google.com/googleplay/android-developer/answer/13392821?hl=en)
   The way that fits is Google's push wake-up (Firebase). The app side is written and off (`server-NOT-APPLIED/SETUP_FCM.md`).
   With it on, the store version can leave the service, the restart-after-boot and the battery question out. **Owner's decision.**
2. **The privacy policy (lettalkapp.com/privacy) only describes the iPhone app.** Before the listing it has to add: Android; location, photos,
   camera photos, files and voice messages sent in chats; on Android speech goes to the phone's speech service (often Google's);
   the text of a translation also goes to Google Cloud Text-to-Speech for the spoken voice (the policy says a voice built into the phone does it).
   Google compares the policy with the form.
3. **Deleting an account without the app.** Google asks for a web address for this. The live policy offers lettalksupport@gmail.com (read Dec 28, 2026; the copy of the website in this repo still says support@lettalkapp.com); a short page
   with its own address (for example lettalkapp.com/delete-account) is safer. Text ready in `DELETE_ACCOUNT_PAGE_DRAFT.html`, **not online**.

## Data safety form

Encrypted on the way: **yes** (HTTPS; calls DTLS-SRTP). People can ask for deletion: **yes** (Settings › Delete Account).
Sold, or used for ads: **no**. No analytics and no ads library of our own in the app (ML Kit, see the table, reports on itself to Google).

| Data | Collected | Why | Optional | From the code |
|---|---|---|---|---|
| Name, email | yes | account, app functions | no | `profiles`, sign-in |
| Phone number (the Let Talk number) | yes | app functions | no | `profiles.phone` |
| User ID | yes | account, app functions | no | sign-in |
| Other personal info: gender | yes | the first translated voice | asked at sign-up | `profiles.gender` |
| Messages in the app | yes | chats and translation | no | `messages`, `translate` |
| Photos | yes | profile photo, chats | yes | storage, private |
| Voice messages | yes | chats | yes | storage, private |
| Files | yes | chats | yes | storage, private |
| Precise and approximate location | yes, only a place the person sends in a chat | app functions | yes | read once per tap, never in the background |
| Contacts | yes: people saved in Let Talk, and one-way codes (hashes) of address book numbers for Find Friends, not kept | app functions | yes | `contacts`, `match-contacts` |
| App activity: call history, blocks, reports | yes | app functions, safety | no | `calls`, `blocks`, `reports` |
| Device ID: push token | only if the push wake-up is switched on | call and message alerts | - | `push_tokens` |
| App info and performance: diagnostics (ML Kit, Google's text reader) | yes | analytics (Google: "diagnostics and usage analytics") | no, it comes with the library | the picture is read on the phone and not uploaded. ML Kit itself sends Google: phone model and Android version, app name and version, speed, settings, sizes and error codes |
| Device or other IDs (ML Kit) | yes | analytics | no | a code per installation, "not intended to uniquely identify a user or physical device". Sent over HTTPS, not passed to third parties. [Google's page](https://developers.google.com/ml-kit/android-data-disclosure), stored copy of Dec 27, 2026; it says nothing about deletion |
| Call sound and video | not stored. Direct between phones, or encrypted through Cloudflare | - | - | WebRTC |

Google does not count passing data to a company that works for us as "sharing". Those are Supabase, Cloudflare, Google Cloud (translation, voice)
and OpenAI (translation). Speech recognition is done by the phone's own speech service.
Owner to confirm: contracts with these companies, and that none of them may use the data for themselves.

## Permission explanations

**Full-screen calls** (`USE_FULL_SCREEN_INTENT`): "Let Talk is a calling app. When someone calls, the incoming call screen with Answer and Decline
is shown, also on the lock screen. It is used for nothing else." Calling apps get it automatically once this is declared.

**Microphone in the background** (`FOREGROUND_SERVICE_MICROPHONE`): "During a voice or video call that the person started or answered, the call goes on when
they open another app or the screen turns off. A notification shows the call and it stops when the call ends. Without it the other person
would stop hearing them." Needs a short screen video: call, press Home, call goes on, hang up. Not made yet.

**Staying connected** (`FOREGROUND_SERVICE_REMOTE_MESSAGING`) and **battery** (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`): see 1 above. No honest text fits Google's
own description of the first one, so none is written here. With the push wake-up both go away.

**Contacts** (`READ_CONTACTS`): "Find Friends shows which people in the address book already use Let Talk. The numbers are turned into one-way
codes on the phone, only those codes are checked, and nothing is kept. The person starts it, and the app works without it."
We target Android 16, so Google's stricter rule does not apply yet. It starts with apps for Android 17 (required January 27, 2027) and then needs a
declaration; "friend matching" is on Google's list of possible reasons, invitations are not.
[Google's page](https://support.google.com/googleplay/android-developer/answer/16935362?hl=en)

**Precise location** (`ACCESS_FINE_LOCATION`): declaration needed, choice "One time location sharing": "The person taps My Location in a chat to send the place where they are.
Read once per tap, only with the app open. A rough area would not help someone find them." From Android 17 on, Google's own
location button must be used for this. [Google's page](https://support.google.com/googleplay/android-developer/answer/17033915?hl=en)

**Camera**: video calls, taking a photo, scanning a code, scanning printed text for the translator. **Notifications**: calls and messages. **Phone's Contacts app**: "Also save to Android Contacts"
only opens it with the form filled in; the app has no permission to change contacts.

## Still to do for the Play pack
The pictures (made on every run, not chosen yet) and the microphone video (needs real phones, steps in `CONTENT_RATING_AND_VIDEO_DRAFT.md`). Listing text, icon and banner: `LISTING_DRAFT.md` and `graphics/`.
