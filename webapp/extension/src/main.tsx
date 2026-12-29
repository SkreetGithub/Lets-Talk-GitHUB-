// Let Talk in Chrome's side panel. The same app as the website (webapp/src), started with the extension's own parts.
import { StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { createLetTalkCore } from "../../src/core";
import { CoreContext, useStore } from "../../src/ui/hooks";
import { App } from "../../src/ui/App";
import { toast } from "../../src/ui/components";
import { installed } from "../../src/pwa";
import "../../src/styles.css";
import "./panel.css";
import { askInTab, closeIfPanelIsOpen, extensionStorage, inSidePanel, openPermissionPage, permission, showUnreadOnIcon, signInAddress } from "./host";
import { text } from "./strings";

const env = import.meta.env;
const address = new URLSearchParams(location.search);
const core = createLetTalkCore({
  supabaseUrl: env.VITE_SUPABASE_URL || "https://tbjsaubpwyloyjpiibbr.supabase.co",
  supabaseAnonKey: env.VITE_SUPABASE_ANON_KEY || "missing-anon-key",
  authRedirectUrl: signInAddress(),
  storage: extensionStorage,
  openAuthUrl: async (url) => { await chrome.tabs.create({ url }); }, // a side panel can't go to another site
  plans: { enforce: env.VITE_ENFORCE_PLANS === "1" },
  groupCalls: env.VITE_GROUP_CALLS === "1",
});

/** Above the app until calls can work: the microphone question, and the honest limit of a side panel. */
function MicBar() {
  const lang = useStore(core.prefs).language, session = useStore(core.auth.session).status;
  const [state, setState] = useState<PermissionState | null>(null);
  useEffect(() => {
    let p: PermissionStatus | null = null;
    const read = () => setState(p?.state ?? null);
    void permission("microphone").then((x) => { p = x; read(); p?.addEventListener("change", read); });
    return () => p?.removeEventListener("change", read);
  }, []);
  if (session !== "ready" || !state || state === "granted") return null;
  return (
    <div className="mic-bar" role="status" data-testid="mic-bar">
      <span>{text(lang, "need")} {text(lang, "open")}</span>
      <button onClick={() => void openPermissionPage(false)}>{text(lang, "allow")}</button>
    </div>
  );
}

async function boot() {
  installed.set(true); // Settings › About: there's nothing left to install
  const panel = await inSidePanel();
  if (panel) askInTab();
  showUnreadOnIcon();
  await core.init();
  createRoot(document.getElementById("root")!).render(
    <StrictMode><CoreContext.Provider value={core}><MicBar /><App /></CoreContext.Provider></StrictMode>,
  );
  if (address.has("code") || address.has("error")) {
    await core.supabase.auth.initialize(); // it reads the code from the address, sometimes a moment later: clear it only after that
    history.replaceState(null, "", "/panel.html");
    const problem = address.get("error_description");
    if (problem) toast(problem, "error");
    else if (!panel) {
      // Signed in, and no new password left to choose: the panel can take over.
      let timer: ReturnType<typeof setTimeout> | undefined;
      const look = () => {
        clearTimeout(timer);
        const st = core.auth.session.get().status;
        if ((st === "ready" || st === "needsNumber") && !core.auth.passwordRecovery.get()) timer = setTimeout(() => void closeIfPanelIsOpen(), 1000);
      };
      core.auth.session.subscribe(look); core.auth.passwordRecovery.subscribe(look); look();
    }
  }
}
void boot();
