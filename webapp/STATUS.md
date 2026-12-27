# Let Talk desktop: status

Branch `web/desktop-ready`. Updated Dec 27, 2026, 3:20 AM ET (run 1). Nothing is live. No server, website or key was touched.

## Bugs found and fixed in run 1
1. The unread dot never went away with a real database.
2. Unanswered calls were never marked missed, so the other side could keep ringing (the update was never sent).
3. Opening without internet asked people to pick a NEW number.
4. "Show Online Status" off on the iPhone was ignored: the desktop showed them online.
5. "Allow Incoming Calls" off was ignored: the desktop rang.
6. The voice picked at sign-up was lost.
7. Signing in on an English computer changed a Spanish speaker's account to English.
8. Hanging up while the browser asked for the microphone still rang the other person.
9. If the person answering had no microphone, the caller was left ringing.
10. A shared contact showed as raw code. An email with `_` could match the wrong person. "No connection" was reported as "isn't on Let Talk".
11. "Online" stayed on forever for someone who closed the app. Phone numbers read backwards in Arabic.

## Run the tests
```
npm ci && npm run build
npm run e2e                     # 45 steps, needs Postgres 16 and Playwright. E2E_SHOTS=folder keeps pictures
node scripts/i18n-check.mjs     # every text in all 12 languages
npx vite &                      # then:
node scripts/loopback.mjs; node scripts/group-loopback.mjs; node scripts/smoke.mjs; node scripts/tour-check.mjs
```
The Journey's sign-in, storage and web API are small local copies written for the test (e2e/server.mjs). The database, its
access rules and delete-account are the repo's own. It does NOT prove: real Supabase, Google translation and voices,
speech recognition, calls across two networks, or a call with a real iPhone.

## Next exact task
Group calls on the real rules: start the test server with `server-changes/NOT_APPLIED_09_group_calls.sql` (it takes
`extraSql`), build with `VITE_GROUP_CALLS=1`, and run four people through start, join, Add person, a fifth person refused,
leave, and a stranger who can't read the call. Then write what the server part needs (the group push function is not written),
and translate the group call texts.

## After that
- Pictures of every screen at 1280, 1440 and 1920, light and dark, and fix what looks wrong.
- Plan screens: translate them, and correct the line about the iPhone price: it says "7-day free trial, then $4.99/month", but the app is simply free today.
- Install from the browser, then Mac and Windows test packages. The Chrome extension comes last.

## Only Skreet can do
1. Say yes to `server-changes/01` (sign-in addresses) and `02` (put it on app.lettalkapp.com). Both are needed to go live.
2. `10` Apple sign-in for browsers. Without it, people who joined with Apple can't use the desktop version.
3. One test call between the desktop version and his iPhone, once there is a test address.
4. Later: `09` group calls, `04` alerts when closed, `07` and `08` payments.
