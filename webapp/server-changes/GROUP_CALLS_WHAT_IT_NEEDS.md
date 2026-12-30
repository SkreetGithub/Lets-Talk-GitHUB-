# Group calls: what the server needs (NOT APPLIED)

The desktop side is finished and tested with the switch on. The released version keeps the switch off, so nobody sees it.

## Skreet's yes covers these, in this order
| # | What | File | If it's skipped |
|---|---|---|---|
| 1 | Four new tables, their access rules and three functions | `NOT_APPLIED_09_group_calls.sql` | Group calls don't exist |
| 2 | Call someone again who didn't answer | `NOT_APPLIED_09b_group_calls_call_again.sql` (the Android builder's file, copied unchanged) | Someone who didn't answer can't be called again and keeps a place |
| 3 | Signed in on a phone and a computer | `NOT_APPLIED_09c_group_calls_two_devices.sql` | The phone that wasn't answered can pull its owner out of the call |
| 4 | Remember who was already rung | `NOT_APPLIED_09d_group_calls_ring_once.sql` | The ringing function (8) doesn't work |
| 5 | One phone, several people: it belongs to whoever is signed in now | `NOT_APPLIED_09e_group_calls_shared_phone.sql` | After a sign-out without internet, the first person's group calls ring on the next person's phone |
| 6 | The server's clock on every connection message | `09f_group_calls_server_clock.sql` (the Android builder's, on `android/play-ready` in `android/server-NOT-APPLIED/`) | Nothing for up-to-date apps: the desktop no longer sends its own time. It protects against older ones |
| 7 | The server's clock decides which invites still ring | `NOT_APPLIED_09g_group_calls_fresh_invites.sql` | On a computer whose clock is more than 45 seconds ahead, group calls never ring; on one that is behind, old calls ring |
| 8 | Ring iPhones when the app is closed | `docs/NOT_APPLIED_10_send-group-call-push/` | People are only rung while Let Talk is open |
| 9 | Turn on the switch: build with `VITE_GROUP_CALLS=1` | none | Stays hidden |

1 to 7 are pasted into Supabase > SQL Editor. They only add things: no existing table, rule or function changes, and running them
twice is safe. 8 is deployed from the command line and uses the Apple push keys already on the server. It needs nothing new.

## Before the switch goes on for real people
- **iPhone:** version 1.0 can't join group calls and shows as "Needs the latest Let Talk for group calls". The iPhone code is on
  `ios/group-calls-tour` and isn't released.
- **Android:** the group code is on `android/play-ready`. A call between Android and the desktop passed 14 of 14 on a
  private server (run 22), before the desktop changes of Dec 30. Not run again since: UNTESTED with this version.
- **The relay for difficult networks (TURN):** every person sends their picture to up to three others, so a relayed group call
  uses several times the data of a one-to-one call. Check the price first.

## Tested (`npm run e2e:group`, 29 steps in five browser windows, on a throwaway database with files 1 to 3)
Start, ring, join, subtitles per person, add a person, a fifth refused by the screen and by the server, an outsider who can't read,
join or send, leaving, being added back, closing the window, a crashed computer, declining, no answer, camera or microphone
refused, blocked people, calls turned off, background notification, moving from a one-to-one call, sign-out and account deletion.

The iPhone ringing function (`node scripts/group-push.mjs`, 36 checks, run in Deno against a throwaway database with files 1 to 5 and
a pretend Apple server): right phones, right message, once per invite, one failing phone doesn't stop the others, blocked and
muted people, expired pass, deleted app, strangers refused, and one phone used by two people.

Late messages, wrong clocks and muting (`node scripts/group-late-and-clock.mjs`, 13 steps in four browser windows, files 1 to 5 and 7,
two of the computers with a clock 2 minutes off): a new connection survives a late list of people, a slow or fast clock
doesn't stop a call or ring an old one, a caller who gives up stops the ringing, and everyone sees who is muted.

## UNTESTED
The ringing function with the real Apple server and a real iPhone. Real Supabase, real networks, real voices and real speech recognition.

## Known limits
- If a computer crashes mid-call, the others stop seeing that person after about 20 to 30 seconds, but the server still counts
  them as in the call. They keep one of the four places and can't be added back until that call is over. Closing the window
  normally doesn't have this problem.
- Two people who blocked each other can still meet in a call started by a third person. Only the person who invites is checked.
- If someone signs out of a phone without internet and nobody else signs in on it, their group calls can still ring there until
  someone signs in on that phone. File 5 only helps once the next person signs in. The app should finish the sign-out
  as soon as there is internet.
- The iPhone and Android apps don't use file 5 yet (see below). Until they do, a shared phone has the old fault.
- `group_call_signals` rows are only needed while connecting. File 1 ends with a one-line clean-up to run now and then.

## For the iPhone and Android builders
On every launch after sign-in, and when a new token arrives, call `register_group_call_device` instead of writing to
`group_call_devices`: `p_device_id` (the UUID kept on the phone), `p_platform`, `p_app_version`, and `p_voip_token` (iPhone) or
`p_push_token` (Android). No token yet: leave it out. Signing out stays as it is. Never show or log the id or the token.
The desktop keeps a separate id per person and needs no change.

Muting: send `{"type":"mute","on":"1"}` or `"0"` to everyone when it changes and to each person when their channel opens. Android
and the desktop do. For the iPhone this is new.

## To undo
Build without `VITE_GROUP_CALLS`. The tables can stay; nothing else uses them.
