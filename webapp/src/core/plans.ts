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
  price: string;        // display price
  period: string;
  perUser: boolean;
  blurb: string;
  features: string[];
  includes: Feature[];
}

export const PLANS: Plan[] = [
  { id: "free", name: "Phone", price: "$4.99", period: "/month after a 7-day free trial · or $29.99/year", perUser: false,
    blurb: "The Let Talk iPhone app.", features: ["Translated calls and messages", "Your Let Talk number", "12 languages"], includes: [] },
  { id: "pro", name: "Pro", price: "$9.99", period: "/month", perUser: false,
    blurb: "Let Talk on your computer.", features: ["Everything in the phone app", "Desktop app for Mac and Windows", "Calls, video and live translation from your computer"], includes: ["desktop"] },
  { id: "teams", name: "Teams", price: "$14.99", period: "/month per user", perUser: true,
    blurb: "For small teams that talk together.", features: ["Everything in Pro", "Group calls (coming soon)", "Shared team contacts (coming soon)"], includes: ["desktop", "groupCalls"] },
  { id: "business", name: "Business", price: "$49.99", period: "/month per user", perUser: true,
    blurb: "For companies.", features: ["Everything in Teams", "Okta single sign-on (coming soon)", "Business translation (coming soon)", "Admin console (coming soon)"], includes: ["desktop", "groupCalls", "sso", "businessTranslation", "admin"] },
];

export const planById = (id: string | null | undefined): Plan => PLANS.find((p) => p.id === id) ?? PLANS[0];

export const normalizePlan = (raw: unknown): PlanId => {
  const v = String(raw ?? "").toLowerCase();
  return v === "pro" || v === "teams" || v === "business" ? v : "free";
};

export const hasFeature = (plan: PlanId, feature: Feature): boolean => planById(plan).includes.includes(feature);
