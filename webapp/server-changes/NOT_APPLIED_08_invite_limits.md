# NOT APPLIED — Pro: 30 invites a month (server-side)

- `webapp/src/core/plans.ts` declares `invitesPerMonth: 30` for Pro and the app shows
  "30 invites a month". The app does **not** enforce it: a browser-side counter is trivial to bypass.
- Enforcement = `NOT_APPLIED_08_invite_limits.sql`: an `invites` table (only written by the
  `record_invite()` function), a per-user advisory lock and a calendar-month (UTC) count. Over the
  limit it raises `INVITE_LIMIT:30`, which the app turns into "You've used your 30 invites this month".
- Wiring after approval: every "Invite to Let Talk" action (iPhone, web, Android) calls
  `rpc("record_invite", { p_channel, p_target_hash })` first and only shares/sends if it succeeds.
  If invites are sent by a server function (SMS/email), that function calls it instead.
- Phone, Teams and Business have no invite limit today (`invite_limit()` returns NULL); change it
  there if that should differ.
