import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { createLetTalkCore, browserStorage } from "./core";
import { CoreContext } from "./ui/hooks";
import { App } from "./ui/App";
import { setupPwa } from "./pwa";
import "./styles.css";

const env = import.meta.env;
const params = new URLSearchParams(location.search);
const mock = env.VITE_MOCK === "1" || params.has("mock");

const core = createLetTalkCore({
  // Demo data never talks to the real server, not even by accident.
  supabaseUrl: mock ? "http://localhost:1" : env.VITE_SUPABASE_URL || "https://tbjsaubpwyloyjpiibbr.supabase.co",
  supabaseAnonKey: env.VITE_SUPABASE_ANON_KEY || "missing-anon-key",
  authRedirectUrl: env.VITE_AUTH_REDIRECT_URL || location.origin + "/",
  storage: browserStorage,
  // Business build: set VITE_SSO_DOMAIN (and VITE_SSO_ONLY=1) to show company sign-in (Okta via Supabase SAML).
  enterprise: env.VITE_SSO_DOMAIN || env.VITE_SSO_ONLY === "1"
    ? { ssoDomain: env.VITE_SSO_DOMAIN || undefined, ssoOnly: env.VITE_SSO_ONLY === "1" } : undefined,
  appleSignIn: env.VITE_APPLE_SIGNIN === "1",
  // Lock desktop behind Pro only once billing is live.
  plans: { enforce: env.VITE_ENFORCE_PLANS === "1" },
  // Group calls need server-changes/NOT_APPLIED_09_group_calls.sql; off until it's applied.
  groupCalls: env.VITE_GROUP_CALLS === "1" || (mock && ((params.get("mock") ?? "").startsWith("group") || params.has("groupcalls"))),
});

async function boot() {
  setupPwa(); // before anything that waits for the network
  await core.init();
  if (mock) (await import("./mock")).applyMock(core, params.get("mock") ?? "");
  createRoot(document.getElementById("root")!).render(
    <StrictMode>
      <CoreContext.Provider value={core}><App /></CoreContext.Provider>
    </StrictMode>,
  );
}
void boot();
