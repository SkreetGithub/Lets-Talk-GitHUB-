import { useEffect, useState } from "react";
import { useCore, useStore } from "./hooks";
import { AuthScreen } from "./AuthScreen";
import { NumberPicker } from "./NumberPicker";
import { Shell } from "./Shell";
import { Paywall } from "./PlansView";
import { CallOverlay } from "./CallOverlay";
import { Toasts, Modal, Spinner, errText, toast } from "./components";
import { t } from "../i18n";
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
      {session.status === "ready" && (core.lockedFeature()
        ? <Paywall feature={core.lockedFeature()!} />
        : <Shell me={session.profile} />)}
      <NewPasswordModal />
      <CallOverlay />
      <Toasts />
    </div>
  );
}

/** Shown after opening a password-reset email link. */
function NewPasswordModal() {
  const core = useCore();
  const open = useStore(core.auth.passwordRecovery);
  const [pw, setPw] = useState("");
  const [busy, setBusy] = useState(false);
  if (!open) return null;
  return (
    <Modal title={t("Reset Password")} onClose={() => core.auth.passwordRecovery.set(false)}>
      <label className="field"><span>{t("Password")}</span><input type="password" autoComplete="new-password" value={pw} onChange={(e) => setPw(e.target.value)} /></label>
      <button className="btn primary block" disabled={busy || pw.length < 8} onClick={async () => {
        setBusy(true);
        try { await core.auth.setNewPassword(pw); toast(t("Save")); } catch (e) { toast(errText(e), "error"); }
        setBusy(false);
      }}>{busy ? <Spinner /> : t("Save")}</button>
    </Modal>
  );
}
