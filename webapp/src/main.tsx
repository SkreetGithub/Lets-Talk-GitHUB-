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
  supabaseUrl: env.VITE_SUPABASE_URL || "https://tbjsaubpwyloyjpiibbr.supabase.co",
  supabaseAnonKey: env.VITE_SUPABASE_ANON_KEY || "missing-anon-key",
  authRedirectUrl: env.VITE_AUTH_REDIRECT_URL || location.origin + "/",
  storage: browserStorage,
});

async function boot() {
  await core.init();
  if (mock) (await import("./mock")).applyMock(core, params.get("mock") ?? "");
  setupPwa();
  createRoot(document.getElementById("root")!).render(
    <StrictMode>
      <CoreContext.Provider value={core}><App /></CoreContext.Provider>
    </StrictMode>,
  );
}
void boot();
