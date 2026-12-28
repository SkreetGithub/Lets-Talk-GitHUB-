# Group calls: what the server needs (NOT APPLIED)

The desktop side is finished and tested with the switch on. The released version keeps the switch off, so nobody sees it.

## Skreet's yes covers these, in this order
| # | What | File | If it's skipped |
|---|---|---|---|
| 1 | Four new tables, their access rules and three functions | `NOT_APPLIED_09_group_calls.sql` | Group calls don't exist |
| 2 | Call someone again who didn't answer | `NOT_APPLIED_09b_group_calls_call_again.sql` (the Android builder's file, copied unchanged) | Someone who didn't answer can't be called again and keeps a place |
| 3 | Signed in on a phone and a computer | `NOT_APPLIED_09c_group_calls_two_devices.sql` | The phone that wasn't answered can pull its owner out of the call |
| 4 | Remember who was already rung | `NOT_APPLIED_09d_group_calls_ring_once.sql` | The ringing function (5) doesn't work |
| 5 | Ring iPhones when the app is closed | `docs/NOT_APPLIED_10_send-group-call-push/` | People are only rung while Let Talk is open |
| 6 | Turn on the switch: build with `VITE_GROUP_CALLS=1` | none | Stays hidden |

1 to 4 are pasted into Supabase > SQL Editor. They only add things: no existing table, rule or function changes, and running them
twice is safe. 5 is deployed from the command line and uses the Apple push keys already on the server. It needs nothing new.

## Before the switch goes on for real people
- **iPhone:** version 1.0 can't join group calls and shows as "Needs the latest Let Talk for group calls". The iPhone code is on
  `ios/group-calls-tour` and isn't released.
- **Android:** the group code is on `android/play-ready`. A call between Android and the desktop is UNTESTED.
- **The relay for difficult networks (TURN):** every person sends their picture to up to three others, so a relayed group call
  uses several times the data of a one-to-one call. Check the price first.

## Tested (`npm run e2e:group`, 29 steps in five browser windows, on a throwaway database with files 1 to 3)
Start, ring, join, subtitles per person, add a person, a fifth refused by the screen and by the server, an outsider who can't read,
join or send, leaving, being added back, closing the window, a crashed computer, declining, no answer, camera or microphone
refused, blocked people, calls turned off, background notification, moving from a one-to-one call, sign-out and account deletion.

The iPhone ringing function (`node scripts/group-push.mjs`, 28 checks, run in Deno against a throwaway database with files 1 to 4 and
a pretend Apple server): right phones, right message, once per invite, one failing phone doesn't stop the others, blocked and
muted people, expired pass, deleted app, strangers refused.

## UNTESTED
The ringing function with the real Apple server and a real iPhone. Real Supabase, real networks, real voices and real speech recognition.

## Known limits
- If a computer crashes mid-call, the others stop seeing that person after about 20 to 30 seconds, but the server still counts
  them as in the call. They keep one of the four places and can't be added back until that call is over. Closing the window
  normally doesn't have this problem.
- Two people who blocked each other can still meet in a call started by a third person. Only the person who invites is checked.
- If someone signs out of a phone without internet, that phone stays listed under their name for group calls. The next person to sign
  in on it can't be listed, and the first person's group calls would ring there. Needs a small server change before release.
- `group_call_signals` rows are only needed while connecting. File 1 ends with a one-line clean-up to run now and then.

## To undo
Build without `VITE_GROUP_CALLS`. The tables can stay; nothing else uses them.
