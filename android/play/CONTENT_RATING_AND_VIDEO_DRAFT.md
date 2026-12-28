# Google Play: content rating, user content, and the microphone video (DRAFT, Dec 28, 2026)

Nothing was sent to Google. Read on Dec 28, 2026 (stored copies, 1 to 8 days old): [content rating](https://support.google.com/googleplay/android-developer/answer/9859655?hl=en),
[user generated content](https://support.google.com/googleplay/android-developer/answer/9876937?hl=en), [how IARC works](https://globalratings.com/how-iarc-works/).
Google does not publish the questions themselves. Below are the facts to answer them with; the exact wording is only seen in Play Console.

## Content rating (Play Console, Policy and programs, App content)
1. Start, give an email address (the rating organization IARC writes to it), choose the category for communication or messaging, answer, Submit.
2. Do it again whenever a new version would change an answer.

| Subject | Answer | Why |
|---|---|---|
| Can people talk to each other or share content? | **Yes** | messages, photos, files, voice messages, voice and video calls |
| Is the person's location shared with other people? | **Yes** | only when they tap My Location in a chat, once |
| Can people buy things in the app? | **No** | nothing in the code sells anything |
| Violence, blood, fear, sex, nudity, bad language, drugs, alcohol, tobacco, gambling, made by us | **No** | the app comes with none |
| What people send each other | **not checked beforehand** | say so if asked. There is block, report and terms, but no filter |
| Can people be blocked and reported? | **Yes** | see below |
| Ads | **No** | no ads code |

Target age: the terms say **13 or older**. So never tick an age group under 13. The app does not ask for an age. Owner decides 13+ or 18+.

## User generated content: what Google asks, and what Android has
| Google asks | Android |
|---|---|
| Terms accepted before anyone can send something | Sign In shows "By continuing you agree to our" with both links. **Sign Up did not, the iPhone does.** Added in run 13, with a test (`signUpShowsTheTerms`); result in `STATUS.md` |
| Terms that say what is forbidden | yes, section 6 of the terms page |
| Report people and content inside the app | yes: long press on a message, chat menu |
| Block people inside the app | yes, also stops their calls |
| Someone acts on reports | **owner**: the terms promise about 24 hours. Reports land in the table `reports`; somebody has to look |

**The terms page does not fit Android yet**: it says Let Talk is a paid app from Apple's App Store, that Apple handles refunds, and that the license is for
Apple devices. Needs a new version before the listing (owner approves; it is his legal text).

## The microphone video (for `FOREGROUND_SERVICE_MICROPHONE`)
Has to be recorded on a real phone, with a second phone as the other person. A sample-data call would not show the real thing.
1. Swipe down, tap Screen record, choose to record sound.
2. Open Let Talk, open a chat, tap the phone button, the other person answers. Say one sentence.
3. Press Home. Pull the notifications down so the call notification shows. Say another sentence; the other person answers it.
4. Tap the notification, hang up, show that the notification is gone.
5. Under 30 seconds, no private names or numbers on screen. Upload to YouTube as "Unlisted" and paste the link in Play Console.
