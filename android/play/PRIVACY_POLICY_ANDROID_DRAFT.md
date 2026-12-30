# Privacy policy that also covers Android (DRAFT for a lawyer, Dec 28, 2026)

**Not online, not approved.** It is the live policy (lettalkapp.com/privacy, effective November 13, 2026) with everything the Android app does added. Each
point was taken from the code: `android/app`, `supabase/functions`. Notes for the owner and the lawyer are in [square brackets] and have to go before publishing.

---

**Privacy Policy** · Effective [date]

Let Talk is an app for iPhone and Android for voice calls, video calls and messages that are translated between languages. This policy explains what we collect, why,
who receives it, and how you can delete it. Let Talk is operated by Lets Talk APP LLC, Atlanta, GA ("we", "us").

## The short version
- We collect what we need to run your account, connect your calls and deliver your messages.
- To translate, what you say is turned into text, and that text is sent to Google Cloud or OpenAI. We do not record or store calls.
- We do not sell your information and do not use it for advertising.
- You can delete your account and its data in the app: Settings, Delete Account.

## 1. Information we collect
**What you give us**
- *Account:* name, email address and password. With "Sign in with Google" (or Apple, on iPhone) we receive the name and email address that service shares.
- *Let Talk number:* the number you pick in the app. It works only inside Let Talk. [Older accounts may have a real phone number here: confirm.]
- *Profile:* photo (optional), language, and gender. Gender is only used to choose the first voice for your translated speech; you can change the voice.
- *Contacts you save in Let Talk:* names, numbers, email addresses, and accounts added by QR code.
- *Messages and what you attach:* text, photos, files, voice messages, contact cards, and a place on the map.
- *Blocks and reports:* people you block, and what you write when you report someone.
- *Settings* that are kept with your account, such as notifications, colors and who can see you online.

**What is created when you use Let Talk**
- *Call records:* who called whom, voice or video, when, and whether it was answered. Not what was said.
- *Connection data:* network addresses and technical details that two devices exchange to connect a call. Removed about one to two hours after the call was connected. [True only once
  `server-NOT-APPLIED/supabase_migration_v13_remove_old_call_data.sql` is applied. Today it stays until the account is deleted, although the live policy says "only as long as needed to
  set up the call". Removed data can stay in Supabase's backups until those expire.]
- *Online status and when you were last active*, if you leave that switched on.
- *Push identifiers*, so we can tell your device about calls and messages. [iPhone today. Android only once Google push is switched on.]

**Your phone's address book (optional).** Find Friends reads the numbers in your address book when you start it. On your phone each number is turned into a one-way code. Only the codes
are sent to our server, compared with Let Talk accounts, and not kept. [The codes are plain SHA-256 of ten digits. Someone who has them could work out the numbers, so do not call them
"anonymous".]

**Location (optional).** Only when you tap My Location in a chat. Let Talk reads your position once, shows it to you, and sends it as a message if you confirm. It never reads your location in the background.

**Camera, photos and microphone.** The camera is used for video calls, photos you take in Let Talk, QR codes and scanning text. The microphone is used for calls, voice messages and speaking into the
translator. A call goes on when you leave the app or lock the phone; Android then shows a notification. On Android, a picture you scan for text is read on your phone and is not uploaded.

## 2. How translation works
Let Talk asks before it sends anything to be translated. After you agree:
- *Speech:* your phone's own speech service turns what you say into text. On iPhone this is Apple's. On Android it is the one your phone uses, often Google's. It may process the sound on the device or on
  its maker's servers, under that company's privacy policy.
- *Text:* the text goes to our server and from there to Google Cloud Translation or OpenAI. This includes messages you receive, which are translated on your side into your language.
- *Voice:* so that a translation can be spoken, its text goes to Google Cloud Text-to-Speech. If that isn't possible, a voice on your phone is used.
- These companies receive only the text. We do not send them your name, number or email address. A message can of course contain such details if someone wrote them.
- Call subtitles are not stored on our servers. Translations of messages, and the history and favorites of the translator, are kept on your phone. [Android: message translations are removed when you sign out.
  Translator history stays on the phone per account until it is cleared.]

## 3. How we use information
To run and secure your account; to connect calls and deliver messages and notifications; to translate; to show which of your contacts use Let Talk; to act on reports and keep people safe; to fix problems.
We do not sell personal information, do not share it for cross-context behavioral advertising, and do not use messages or calls to train AI models.

## 4. Who receives information
| Company | What for | What it receives |
|---|---|---|
| Supabase | database, sign-in, file storage, server functions | account, profile, contacts, messages, attachments, call records |
| Google Cloud | translation and spoken voices | the text to translate or speak |
| OpenAI | translation of shorter texts, if you choose "Advanced" in Settings, Language | the text to translate |
| Cloudflare | passes on calls when two devices can't connect directly | encrypted sound and picture it can't read, network addresses |
| Google (Android) | the text reader (ML Kit) reports on its own work | phone model, Android version, app version, speed, error codes and a code per installation. Not the picture or its text |
| Google | Sign in with Google; [push on Android, once switched on] | sign-in details; [a push identifier and a wake-up signal without content] |
| Apple (iPhone) | push, speech recognition, Sign in with Apple, payment | as described above |
| Your phone's speech service | speech to text | what you say while translation or voice input is on |

Each company handles data under its own terms. [Keep the sentence about OpenAI keeping data up to 30 days only after checking the current contract.] We may also disclose information if the law
requires it, to protect someone's safety, or if the business is merged or sold; this policy would then still apply.

People you write to or call see your name, photo, Let Talk number and online status (unless hidden), and keep what you send them.

## 5. Security
Calls are encrypted between the devices (DTLS-SRTP). Messages and account data are encrypted on the way and stored with Supabase. Photos, files and voice messages are in private storage and open only through
links that expire. Messages are **not** end-to-end encrypted.

## 6. How long we keep it
- Account, profile, contacts, messages, attachments and call records: until you delete your account. "Delete" in the chat or call list hides it for you only; the other person still has it.
- Reports you made: until they are dealt with, or you delete your account. Reports other people made about you may stay after your account is gone. [The code keeps them. Confirm how long.]
- Connection data of calls: about one to two hours. [Only with the server file above.]
- Backups: up to 30 days. [Confirm with the Supabase plan in use.]

## 7. Deleting your account
In the app: Settings, Delete Account. Without the app: [lettalkapp.com/delete-account, once online] or email [lettalksupport@gmail.com] from the address on your account; we do it within 30 days.
This removes your sign-in, profile, photo, saved contacts, messages you sent and received, attachments in your chats, call records, blocks and reports you made. **It also removes the conversation for the
other person.** It happens right away and can't be undone.

## 8. Your choices and rights
Change your profile, language and voice in Settings. Turn off microphone, camera, contacts, location and notifications in your phone's settings; Let Talk works without them, except that calls need the microphone.
Don't agree to translation, or turn it off: calls and messages still work. Depending on where you live (for example the EU, the UK or California) you may have the right to see, correct, delete or receive your
information, or to object. Write to the address below. We don't treat you differently for it.

## 9. Children
Let Talk is not for anyone under 13, or under the minimum age where they live. If you believe a child has an account, tell us and we delete it. [The app does not ask for an age.]

## 10. Other countries
We and these companies may handle information in the United States and other countries with different laws. Where the law asks for it, we use suitable safeguards. [Lawyer: which ones.]

## 11. Changes and contact
If something important changes, we change the date above and tell you in the app first. [The Android app has no such message yet.]
Lets Talk APP LLC, Atlanta, GA · [lettalksupport@gmail.com or support@lettalkapp.com: use one address everywhere]
