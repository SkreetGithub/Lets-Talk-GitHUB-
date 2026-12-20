# NOT APPLIED — Stripe billing for Pro / Teams / Business

Nothing is built or signed up for. Prices agreed:

| Plan | Price | What it unlocks in the app (`src/core/plans.ts`) |
|---|---|---|
| Phone (iPhone app) | free download, 7-day trial, then $4.99/mo or $29.99/yr | billed by Apple In-App Purchase, not Stripe |
| Pro | $10/month, one person | `desktop`; 30 invites a month (enforced server-side, item 08) |
| Teams | $49/month per team, flat, up to 20 people | `desktop`, `groupCalls` (group calls + shared team space not built) |
| Business & Enterprise | custom pricing, more than 20 people — sales-led, no self-serve checkout | + `sso` (Okta), `businessTranslation`, `admin` (not built) |

## Steps (each needs Skreet's yes)
1. Stripe account (Let Talk App LLC). Create 2 self-serve Prices: Pro $10/month and Teams
   $49/month (flat, quantity 1; the 20-person cap is enforced in our `org_members`, not Stripe).
   Business & Enterprise is invoiced per contract (Stripe Invoicing or a custom Price per
   customer, set up after a sales call). Secrets: `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`,
   `STRIPE_PRICE_PRO`, `STRIPE_PRICE_TEAMS`.
2. Run `NOT_APPLIED_07_profiles_plan.sql` (adds `profiles.plan`, guarded so users can't set it).
3. New Edge Function `create-checkout` — POST `{ plan: "pro" | "teams" }` (Business is refused: sales-led) with the user's JWT →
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
7. Teams/Business: an `organizations` table (owner, plan, max_members: 20 for Teams) and
   `org_members` (a trigger refuses member 21 on Teams); the webhook updates the org and members
   inherit its plan. Business contracts set the seat count by hand. Not designed in detail yet.

Apple rule: the iPhone app must not link to this web checkout for iPhone features; desktop
plans are sold on the web only.
