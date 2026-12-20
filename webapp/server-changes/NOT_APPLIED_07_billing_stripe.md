# NOT APPLIED — Stripe billing for Pro / Teams / Business

Nothing is built or signed up for. Prices agreed:

| Plan | Price | What it unlocks in the app (`src/core/plans.ts`) |
|---|---|---|
| Phone (iPhone app) | free download, 7-day trial, then $4.99/mo or $29.99/yr | billed by Apple In-App Purchase, not Stripe |
| Pro | $9.99/month | `desktop` |
| Teams | $14.99/month per user | `desktop`, `groupCalls` (group calls not built) |
| Business | $49.99/month per user | + `sso` (Okta), `businessTranslation`, `admin` (not built) |

## Steps (each needs Skreet's yes)
1. Stripe account (Let Talk App LLC). Create 3 Products/Prices (monthly; Teams/Business with
   quantity = seats). Secrets: `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, price ids
   `STRIPE_PRICE_PRO`, `STRIPE_PRICE_TEAMS`, `STRIPE_PRICE_BUSINESS`.
2. Run `NOT_APPLIED_07_profiles_plan.sql` (adds `profiles.plan`, guarded so users can't set it).
3. New Edge Function `create-checkout` — POST `{ plan, seats? }` with the user's JWT →
   creates/reuses a Stripe Customer (store `stripe_customer_id`), creates a Checkout Session
   (`mode: "subscription"`, `success_url: https://app.lettalkapp.com/?upgraded=1`,
   `cancel_url: https://app.lettalkapp.com/`, `client_reference_id: user.id`) → `{ url }`.
4. New Edge Function `stripe-webhook` (no JWT; verifies the Stripe signature) — on
   `checkout.session.completed`, `customer.subscription.updated|deleted` set `profiles.plan`
   and `plan_renews_at` with the service role. Cancelled/unpaid → `free`.
5. Optional `customer-portal` function → Stripe Billing Portal URL for "Manage plan".
6. Web app: in `PlansView.tsx` replace the waitlist step with
   `core.backend.call("create-checkout", { plan })` and `location.assign(url)`; then set
   `VITE_ENFORCE_PLANS=1` so the desktop app requires Pro (business build requires Business).
7. Teams/Business seats: an `organizations` table (owner, plan, seats) and `org_members`; the
   webhook updates the org, and members inherit its plan. Not designed in detail yet.

Apple rule: the iPhone app must not link to this web checkout for iPhone features; desktop
plans are sold on the web only.
