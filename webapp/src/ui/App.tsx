import { useEffect, useState } from "react";
import { useCore, useStore } from "./hooks";
import { AuthScreen } from "./AuthScreen";
import { NumberPicker } from "./NumberPicker";
import { Shell } from "./Shell";
import { CallOverlay } from "./CallOverlay";
import { Toasts } from "./components";
import { BrandMark } from "./icons";
import { loadLanguage } from "../i18n";

export function App() {
  const core = useCore();
  const session = useStore(core.auth.session);
  const prefs = useStore(core.prefs);
  const [langReady, setLangReady] = useState<string | null>(null);

  // Whole-UI language (and RTL for Arabic) follows Settings › My Language.
  useEffect(() => { void loadLanguage(prefs.language).then(() => setLangReady(prefs.language)); }, [prefs.language]);

  // Ask once (on a click) to show incoming-call notifications while the tab is in the background.
  useEffect(() => {
    if (session.status !== "ready" || !("Notification" in window) || Notification.permission !== "default") return;
    const ask = () => { void Notification.requestPermission(); window.removeEventListener("pointerdown", ask); };
    window.addEventListener("pointerdown", ask);
    return () => window.removeEventListener("pointerdown", ask);
  }, [session.status]);

  if (!langReady || session.status === "loading") {
    return <div className="splash"><BrandMark size={96} /><div className="splash-bar"><i /></div></div>;
  }
  return (
    <div key={langReady} className="app">
      {session.status === "signedOut" && <AuthScreen />}
      {session.status === "needsNumber" && <NumberPicker />}
      {session.status === "ready" && <Shell me={session.profile} />}
      <CallOverlay />
      <Toasts />
    </div>
  );
}
