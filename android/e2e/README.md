# Whole-journey test

Made-up people sign up, pick numbers, chat, send photos and voice messages, call, group call, block, and delete their account.
`RealServerJourneyTest` does this with the app's own code on an emulator, over real HTTP, against a throwaway server on the same machine.

What is real: Postgres built from this project's own SQL files with all access rules, PostgREST (what Supabase uses), and the project's own
Edge Functions `delete-account`, `match-contacts`, `send-message-push`, `send-voip-push`. Group calls use `docs/NOT_APPLIED_09_group_calls.sql` (branch `feat/group-calls-spec`), `09b` to `09f` (`../server-NOT-APPLIED/`).
What is a stand-in (`gateway.mjs`): sign-in, file storage, translation, call relay addresses. Outside addresses are refused. No real keys, no production data.

Run: `start.sh <postgrest program> <empty folder>`, `node smoke.mjs`, then `../ci/run-journey.sh <apks> <out>`; `stop.sh <folder>` stops it. GitHub runs it on every push (job "Whole journey").

What it does NOT prove: that the live Supabase project matches these SQL files, Google sign-in, pushes, real translation, two real phones.

Found by it: these SQL files let people change their own `profiles` row but not insert one, and both apps save the whole profile
with "insert or replace" at sign-up, which such a database refuses. Android now fills in the row the server already made. The live project probably has an extra rule that isn't in the files.

`../ci/closed-app-check.py <apk built for this server> <out>` runs after it: does a closed Let Talk still ring (app ended, phone restarted, deep sleep)? See STATUS.md, run 21.

`old-call-data-check.sh <empty folder>` checks the server file that removes old call connection data (v13) on its own throwaway database with the real timer (pg_cron): what goes, what stays, the way back. In the journey, `/__test/hours-pass` makes a running call two hours old and runs that cleaning.

`desktop.mjs` opens the real desktop app (branch `web/desktop-ready`, one fixed version named in the workflow) in browser windows on the same computer; `RealServerJourneyTest.groupCallWithDesktop` tells it step by step what to do, so the whole story is in that one test. The browser's pretend microphone beeps, its pretend camera moves. Try only the desktop side without Android: `CHROME=<browser> node desktop.mjs <webapp folder> <out>` and POST to `/__test/desk`.
