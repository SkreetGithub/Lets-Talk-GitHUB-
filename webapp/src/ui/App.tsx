import { useEffect, useState } from "react";
import { useCore, useOnline, useStore } from "./hooks";
import { AuthScreen } from "./AuthScreen";
import { NumberPicker } from "./NumberPicker";
import { Shell } from "./Shell";
import { Paywall } from "./PlansView";
import { CallOverlay } from "./CallOverlay";
import { GroupCallOverlay } from "./GroupCall";
import { Tour, tourOpen, hasSeenTour } from "./Tour";
import { Toasts, Modal, Spinner, errText, toast } from "./components";
import { t } from "../i18n";
import { updateReady } from "../pwa";
import { BrandMark } from "./icons";
import { loadLanguage } from "../i18n";

export function App() {
  const core = useCore();
  const session = useStore(core.auth.session);
  const prefs = useStore(core.prefs);
  const online = useOnline();
  const call = useStore(core.calls.state).status, group = useStore(core.group.state).status;
  const inCall = call !== "idle" || group !== "idle";
  const update = useStore(updateReady) && online && !inCall; // never in the middle of a call
  const [langReady, setLangReady] = useState<string | null>(null);

  // Whole-UI language (and RTL for Arabic) follows Settings › My Language.
  useEffect(() => { void loadLanguage(prefs.language).catch(() => {}).then(() => setLangReady(prefs.language)); }, [prefs.language]);

  // Light / dark: follow the computer unless Settings › Appearance says otherwise.
  useEffect(() => {
    if (prefs.theme === "system") delete document.documentElement.dataset.theme;
    else document.documentElement.dataset.theme = prefs.theme;
  }, [prefs.theme]);

  // Ask once (on a click) to show incoming-call notifications while the tab is in the background.
  useEffect(() => {
    if (session.status !== "ready" || !("Notification" in window) || Notification.permission !== "default") return;
    const ask = () => { void Notification.requestPermission(); window.removeEventListener("pointerdown", ask); };
    window.addEventListener("pointerdown", ask);
    return () => window.removeEventListener("pointerdown", ask);
  }, [session.status]);

  // First sign-in: show the tour once per user on this device (demo mode only with ?tour).
  useEffect(() => {
    if (session.status !== "ready") return;
    const demo = new URLSearchParams(location.search).has("mock");
    const force = new URLSearchParams(location.search).has("tour");
    if (force || (!demo && !hasSeenTour(session.profile.id))) setTimeout(() => tourOpen.set(true), 600);
  }, [session.status]); // eslint-disable-line react-hooks/exhaustive-deps

  if (!langReady || session.status === "loading") {
    return <div className="splash"><BrandMark size={96} /><div className="splash-bar"><i /></div></div>;
  }
  return (
    <div key={langReady} className={"app" + (online && !update ? "" : " with-bar")}>
      {!online && <div className="offline-bar" role="status">{t("You're offline")}</div>}
      {update && (
        <div className="update-bar" role="status" data-testid="update-bar">
          <span>{t("A new version of Let Talk is ready.")}</span>
          <button onClick={() => location.reload()}>{t("Update")}</button>
        </div>
      )}
      {session.status === "signedOut" && <AuthScreen />}
      {session.status === "unreachable" && (
        <div className="unreachable" role="alert">
          <BrandMark size={72} />
          <h1>{t("Connection Error")}</h1>
          <p className="muted">{t("Please check your connection and try again.")}</p>
          <button className="btn primary" onClick={() => void core.auth.refresh()}>{t("Try Again")}</button>
          <button className="link" onClick={() => void core.auth.signOut()}>{t("Sign Out")}</button>
        </div>
      )}
      {session.status === "needsNumber" && <NumberPicker />}
      {session.status === "ready" && (core.lockedFeature()
        ? <Paywall feature={core.lockedFeature()!} />
        : <Shell me={session.profile} />)}
      {session.status === "ready" && <Tour />}
      <NewPasswordModal />
      <CallOverlay />
      {core.groupCallsEnabled && <GroupCallOverlay />}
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
