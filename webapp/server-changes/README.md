# Server changes for the web app — NOT APPLIED

Nothing in this folder has been run against production. Each item needs Skreet's approval and
is applied by hand in the Supabase dashboard / CLI. The web app already works against the
current backend for everything except the items marked **required to go live**.

| # | File | What | Needed for |
|---|------|------|-----------|
| 1 | `NOT_APPLIED_01_auth_redirect_urls.md` | Add the web origins to Supabase Auth → Redirect URLs | **Required to go live** (Google sign-in, email confirm, password reset on the web) |
| 2 | `NOT_APPLIED_02_hosting_app_lettalkapp_com.md` | Static hosting + DNS for app.lettalkapp.com, HTTPS, headers | **Required to go live** |
| 3 | `NOT_APPLIED_03_realtime_publication.sql` | Add `calls` / `call_signals` / `messages` to Realtime | Optional: faster ringing/messages (the app polls like iOS without it) |
| 4 | `NOT_APPLIED_04_web_push.sql` + `NOT_APPLIED_04_web_push.md` | Web push for calls/messages when the tab is closed | Optional, later |
| 5 | `NOT_APPLIED_05_shared_cors.ts` | Lock Edge Function CORS to known origins | Optional hardening (today `*` already lets the web app work) |
| 6 | `NOT_APPLIED_06_enterprise_sso.md` | Okta / SAML SSO through Supabase Auth | Enterprise build, later |
| 7 | `NOT_APPLIED_07_billing_stripe.md` + `NOT_APPLIED_07_profiles_plan.sql` | Stripe checkout + webhook, `profiles.plan` column | Paid plans (Pro $10, Teams $49/team, Business custom) |
| 8 | `NOT_APPLIED_08_invite_limits.md` + `.sql` | Server-side count of invites per user per month (Pro: 30) | Pro invite limit |
| 9 | `NOT_APPLIED_09_group_calls.sql` | Group calls (up to 4): new tables `group_calls`, `group_call_participants`, `group_call_signals`, `group_call_devices` + RPCs + RLS. Additive only. Run with `09b` and `09c`. The iPhone ringing function is written (`docs/NOT_APPLIED_10_send-group-call-push/`), never run. Everything it needs: `GROUP_CALLS_WHAT_IT_NEEDS.md` | Group calls (`VITE_GROUP_CALLS=1`) |
| 10 | `NOT_APPLIED_10_sign_in_with_apple.md` | Apple sign-in for browsers (Services ID + secret in Supabase) | People who joined on the iPhone with Apple can't sign in on desktop without it |
