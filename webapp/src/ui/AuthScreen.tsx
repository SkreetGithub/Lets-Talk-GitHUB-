import { useState, type FormEvent } from "react";
import { useCore, useStore } from "./hooks";
import { BrandMark, Icon } from "./icons";
import { Spinner, toast, errText } from "./components";
import { LanguagePicker } from "./LanguagePicker";
import { t } from "../i18n";

type Mode = "signin" | "signup" | "reset" | "sso";

export function AuthScreen() {
  const core = useCore();
  const prefs = useStore(core.prefs);
  const [mode, setMode] = useState<Mode>("signin");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [confirm, setConfirm] = useState("");
  const [name, setName] = useState("");
  const [gender, setGender] = useState<"male" | "female" | null>(null);
  const [showPw, setShowPw] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const ssoOnly = Boolean(core.config.enterprise?.ssoOnly);
  const [ssoDomain, setSsoDomain] = useState(core.config.enterprise?.ssoDomain ?? "");
  const effectiveMode: Mode = ssoOnly ? "sso" : mode;

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(""); setNotice("");
    if (mode === "signup" && password !== confirm) { setError(t("Passwords don't match.")); return; }
    if (mode === "signup" && password.length < 8) { setError(t("Use at least 8 characters for your password.")); return; }
    setBusy(true);
    try {
      if (effectiveMode === "sso") {
        const domain = (ssoDomain.includes("@") ? ssoDomain.split("@")[1] : ssoDomain).trim().toLowerCase();
        await core.auth.signInWithSSO({ domain });
      } else if (mode === "signin") await core.auth.signIn(email, password);
      else if (mode === "signup") {
        const signedIn = await core.auth.signUp(email, password, name, gender);
        if (!signedIn) setNotice(t("Check your email to confirm your account, then sign in."));
      } else {
        await core.auth.resetPassword(email);
        setNotice(t("If that email has an account, a reset link is on its way."));
      }
    } catch (err) {
      setError(errText(err));
    } finally {
      setBusy(false);
    }
  }

  async function google() {
    try { await core.auth.signInWithGoogle(); } catch (err) { toast(errText(err), "error"); }
  }

  return (
    <div className="auth">
      <section className="auth-hero" aria-hidden="true">
        <div className="auth-hero-inner">
          <BrandMark size={88} />
          <h1>{t("Two languages. One conversation.")}</h1>
          <p>{t("Connect. Translate. Communicate.")}</p>
          <div className="hero-bubbles">
            <div className="bubble-demo in"><span>¿Cómo estuvo tu día?</span><small>How was your day?</small></div>
            <div className="bubble-demo out"><span>Amazing — the call translated everything!</span><small>¡Increíble, la llamada lo tradujo todo!</small></div>
          </div>
        </div>
      </section>

      <section className="auth-panel">
        <div className="auth-top">
          <div className="auth-brand"><BrandMark size={36} /><strong>{t("Let Talk")}</strong></div>
          <LanguagePicker value={prefs.language} onChange={(code) => void core.setPrefs({ language: code })} compact />
        </div>

        {effectiveMode === "sso" ? (
          <form className="auth-form" onSubmit={submit}>
            <span className="soon-chip">Business</span>
            <h2>{t("Sign in with your company")}</h2>
            <p className="muted">{t("Use your work email. You'll continue to your company's sign-in page.")}</p>
            <label className="field">
              <span>{t("Work email or company domain")}</span>
              <input value={ssoDomain} onChange={(e) => setSsoDomain(e.target.value)} required placeholder="you@company.com" autoComplete="email" />
            </label>
            {error && <p className="form-error" role="alert">{error}</p>}
            <button className="btn primary block" disabled={busy}>{busy ? <Spinner /> : t("Continue with SSO")}</button>
            {!ssoOnly && <div className="auth-links"><button type="button" className="link" onClick={() => setMode("signin")}>{t("Already have an account? Sign In")}</button></div>}
            <p className="legal">{t("Company sign-in is part of Let Talk Business (custom pricing).")} {t("Your company's admin sets it up.")}</p>
          </form>
        ) : (
        <form className="auth-form" onSubmit={submit}>
          <h2>{mode === "signin" ? t("Welcome back!") : mode === "signup" ? t("Create your account") : t("Reset Password")}</h2>

          {!ssoOnly && mode !== "reset" && (
            <>
              <button type="button" className="btn google" onClick={google}>
                <GoogleG /> {mode === "signin" ? t("Sign in with Google") : t("Sign up with Google")}
              </button>
              {core.config.appleSignIn && (
                <button type="button" className="btn apple" onClick={() => core.auth.signInWithApple().catch((err) => toast(errText(err), "error"))}>
                  <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M16.4 12.7c0-2.300 1.900-3.400 2-3.500-1.100-1.600-2.800-1.800-3.400-1.800-1.400-.1-2.800.9-3.500.9s-1.800-.8-3-.8c-1.500 0-2.900.9-3.700 2.300-1.600 2.700-.4 6.800 1.100 9 .8 1.100 1.700 2.300 2.800 2.200 1.100 0 1.600-.7 2.900-.7s1.800.7 3 .7 2-1.100 2.800-2.100c.9-1.200 1.200-2.400 1.300-2.500-.1 0-2.300-.9-2.300-3.700zM14.200 6c.6-.8 1-1.800.9-2.900-.9 0-2 .6-2.700 1.400-.6.700-1.100 1.800-.9 2.800 1 .1 2-.5 2.700-1.300z" /></svg>
                  {mode === "signin" ? t("Sign in with Apple") : t("Sign up with Apple")}
                </button>
              )}
              <div className="divider"><span>{t("or")}</span></div>
            </>
          )}

          {mode === "signup" && (
            <label className="field">
              <span>{t("Full Name")}</span>
              <input value={name} onChange={(e) => setName(e.target.value)} required autoComplete="name" placeholder={t("John Doe")} />
            </label>
          )}
          <label className="field">
            <span>{t("Email")}</span>
            <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required autoComplete="email" placeholder="you@example.com" />
          </label>
          {mode !== "reset" && (
            <label className="field">
              <span>{t("Password")}</span>
              <div className="pw">
                <input type={showPw ? "text" : "password"} value={password} onChange={(e) => setPassword(e.target.value)} required
                  autoComplete={mode === "signin" ? "current-password" : "new-password"} />
                <button type="button" className="pw-toggle" onClick={() => setShowPw((v) => !v)}>{showPw ? t("Hide password") : t("Show password")}</button>
              </div>
            </label>
          )}
          {mode === "signup" && (
            <>
              <label className="field">
                <span>{t("Confirm Password")}</span>
                <input type={showPw ? "text" : "password"} value={confirm} onChange={(e) => setConfirm(e.target.value)} required autoComplete="new-password" />
              </label>
              <fieldset className="field">
                <span>{t("Your translated voice")}</span>
                <div className="seg">
                  {(["female", "male"] as const).map((g) => (
                    <button type="button" key={g} className={gender === g ? "on" : ""} onClick={() => setGender(g)}>
                      {g === "female" ? t("Female") : t("Male")}
                    </button>
                  ))}
                </div>
              </fieldset>
            </>
          )}

          {error && <p className="form-error" role="alert">{error}</p>}
          {notice && <p className="form-notice">{notice}</p>}

          <button className="btn primary block" disabled={busy}>
            {busy ? <Spinner /> : mode === "signin" ? t("Sign In") : mode === "signup" ? t("Create Account") : t("Send Reset Email")}
          </button>

          <div className="auth-links">
            {mode === "signin" && <button type="button" className="link" onClick={() => setMode("reset")}>{t("Forgot password?")}</button>}
            {mode === "signin" && <button type="button" className="link" data-testid="to-signup" onClick={() => setMode("signup")}>{t("Don't have an account? Sign Up")}</button>}
            {mode !== "signin" && <button type="button" className="link" onClick={() => setMode("signin")}>{t("Already have an account? Sign In")}</button>}
            {mode === "signin" && <button type="button" className="link subtle-link" onClick={() => setMode("sso")}>{t("Sign in with your company")} (SSO)</button>}
          </div>

          <p className="legal">
            {t("By continuing you agree to our")}{" "}
            <a href="https://lettalkapp.com/terms/" target="_blank" rel="noreferrer">{t("Terms of Service")}</a> ·{" "}
            <a href="https://lettalkapp.com/privacy/" target="_blank" rel="noreferrer">{t("Privacy Policy")}</a>
          </p>
        </form>
        )}
        <p className="auth-foot"><Icon name="shield" size={14} /> {t("Calls and video run right in your browser, encrypted by WebRTC.")}</p>
      </section>
    </div>
  );
}

function GoogleG() {
  return (
    <svg width="18" height="18" viewBox="0 0 48 48" aria-hidden="true">
      <path fill="#FFC107" d="M43.6 20.5H42V20H24v8h11.3C33.7 32.7 29.2 36 24 36c-6.6 0-12-5.4-12-12s5.4-12 12-12c3.1 0 5.8 1.2 7.9 3.1l5.7-5.7C34 6.1 29.3 4 24 4 12.9 4 4 12.9 4 24s8.9 20 20 20 20-8.9 20-20c0-1.3-.1-2.4-.4-3.5z" />
      <path fill="#FF3D00" d="M6.3 14.7l6.6 4.8C14.7 15.1 19 12 24 12c3.1 0 5.8 1.2 7.9 3.1l5.7-5.7C34 6.1 29.3 4 24 4 16.3 4 9.7 8.3 6.3 14.7z" />
      <path fill="#4CAF50" d="M24 44c5.2 0 9.9-2 13.4-5.2l-6.2-5.2C29.2 35.1 26.7 36 24 36c-5.2 0-9.6-3.3-11.3-7.9l-6.5 5C9.5 39.6 16.2 44 24 44z" />
      <path fill="#1976D2" d="M43.6 20.5H42V20H24v8h11.3c-.8 2.2-2.2 4.2-4.1 5.6l6.2 5.2C37 39.2 44 34 44 24c0-1.3-.1-2.4-.4-3.5z" />
    </svg>
  );
}
