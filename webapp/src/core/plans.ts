// Plans and entitlements. The plan comes from profiles.plan when that column exists
// (server-changes/NOT_APPLIED_07_billing_stripe.md adds it); until then everyone is "free".
// Billing is NOT built: upgrade buttons lead to a waitlist, never to a payment.

export type PlanId = "free" | "pro" | "teams" | "business";

export type Feature =
  | "desktop"            // Let Talk on the computer (web app / PWA)
  | "groupCalls"         // calls with 3+ people (Teams; not built yet)
  | "sso"                // company single sign-on (Okta via SAML)
  | "businessTranslation" // business glossary / tone (not built yet)
  | "admin";             // admin console (not built yet)

export interface Plan {
  id: PlanId;
  name: string;
  /** Display price, or null for custom pricing (talk to sales). */
  price: string | null;
  period: string;
  blurb: string;
  features: string[];
  includes: Feature[];
  /** Invites to Let Talk a user can send per month (null = no plan limit). Enforced on the server:
   *  see server-changes/NOT_APPLIED_08_invite_limits.md. The app only shows it. */
  invitesPerMonth: number | null;
  /** Most people the plan covers (Teams is a flat price for up to 20). */
  maxMembers: number | null;
}

export const SALES_URL = "https://lettalkapp.com/business/#contact";

export const PLANS: Plan[] = [
  { id: "free", name: "Phone", price: "$4.99", period: "/month after a 7-day free trial · or $29.99/year",
    blurb: "The Let Talk iPhone app.", features: ["Translated calls and messages", "Your Let Talk number", "12 languages"],
    includes: [], invitesPerMonth: null, maxMembers: 1 },
  { id: "pro", name: "Pro", price: "$10", period: "/month",
    blurb: "Personal use: Let Talk on your computer.",
    features: ["One person, same account as your phone", "Desktop app for Mac and Windows", "Calls, video and live translation from your computer", "30 invites a month"],
    includes: ["desktop"], invitesPerMonth: 30, maxMembers: 1 },
  { id: "teams", name: "Teams", price: "$49", period: "/month per team · up to 20 people",
    blurb: "For small teams, one flat price.",
    features: ["Everything in Pro", "Up to 20 people", "Shared team space (coming soon)", "Group calls (coming soon)"],
    includes: ["desktop", "groupCalls"], invitesPerMonth: null, maxMembers: 20 },
  { id: "business", name: "Business & Enterprise", price: null, period: "For more than 20 people",
    blurb: "For companies. Talk to sales.",
    features: ["Okta single sign-on (coming soon)", "Admin and seat management (coming soon)", "Business translation settings (coming soon)", "Compliance review on request (coming soon)"],
    includes: ["desktop", "groupCalls", "sso", "businessTranslation", "admin"], invitesPerMonth: null, maxMembers: null },
];

export const planById = (id: string | null | undefined): Plan => PLANS.find((p) => p.id === id) ?? PLANS[0];

export const normalizePlan = (raw: unknown): PlanId => {
  const v = String(raw ?? "").toLowerCase();
  return v === "pro" || v === "teams" || v === "business" ? v : "free";
};

export const hasFeature = (plan: PlanId, feature: Feature): boolean => planById(plan).includes.includes(feature);
