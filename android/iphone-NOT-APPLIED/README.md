# iPhone live translation: two proposed fixes, NOT APPLIED

Nothing in the iPhone app was changed. Skreet decides; then somebody applies them in Xcode, builds, and tries a real call.

## 1. `LiveTranslation.patch` (LT-11): PROVED in a test, not tried on an iPhone
`test/run.sh` runs the iPhone's own `LiveTranslationSession` with stand-ins for the phone, as it is today and with the patch
(GitHub run 52572814026). Today:

| What happens in a call | Today | With the patch |
|---|---|---|
| Speech recognition changes a comma at the start of a long talk | everything said since it started is translated and spoken again: 247 letters sent for 131 spoken | only the new words: 130 |
| It corrects the last word ("stork" to "store") | the whole sentence again | from the corrected word on |
| I go on talking while my last words are being translated | **those words are lost**, and it says "Translation is unavailable right now." | nothing lost, in order, no false alarm |
| I say "yes", it starts listening again, I say "yes" | the second "yes" is never sent | both are sent |

A change more than 8 words back is not sent again, so the other person does not hear that correction. That is on purpose.
The group call class on `ios/group-calls-tour` (`GroupTranslationSession.swift`) compares texts in the same old way and needs the same
`NewWords` there; not in this patch.

## 2. `RestartAfterFinal.patch`: found by reading, UNTESTED
When Apple's speech recognition delivers a *final* text, `SpeechRecognizer` stops, and nothing tells the call to listen again. The line that did
was lost in commit e367834 (Nov 20). If Apple sends a final text during a call, translation goes quiet for the rest of that call without a message.
How often that happens can only be seen on a real iPhone: talk, pause, and keep talking for more than a minute.

## Apply (after his yes)
`git apply android/iphone-NOT-APPLIED/LiveTranslation.patch android/iphone-NOT-APPLIED/RestartAfterFinal.patch`
Both fit the iPhone code on `main` of Dec 29, 2026.
