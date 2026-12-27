import { useEffect, useState, type ReactNode } from "react";
import { useMediaUrl, useCore, useStore } from "./hooks";
import { Icon } from "./icons";
import { t, currentLanguage } from "../i18n";
import { Store, groupErrorText } from "../core";

const hues = [38, 265, 205, 15, 150, 320];

export function Avatar({ name, photo, size = 44, online }: { name: string; photo?: string | null; size?: number; online?: boolean }) {
  const url = useMediaUrl(photo ?? null);
  const initials = name.trim().split(/\s+/).slice(0, 2).map((w) => w[0]?.toUpperCase() ?? "").join("") || "?";
  const hue = hues[[...name].reduce((a, c) => a + c.charCodeAt(0), 0) % hues.length];
  return (
    <span className="avatar" style={{ width: size, height: size, fontSize: size * 0.38, ["--h" as string]: hue }}>
      {url ? <img src={url} alt="" /> : initials}
      {online && <i className="avatar-dot" />}
    </span>
  );
}

/** A phone number (or email): always left to right, also inside Arabic text. */
export const Num = ({ children }: { children: ReactNode }) => <bdi dir="ltr">{children}</bdi>;

export function Spinner({ size = 18 }: { size?: number }) {
  return <span className="spinner" style={{ width: size, height: size }} aria-label="Loading" />;
}

export function Modal({ title, onClose, children, wide }: { title: string; onClose: () => void; children: ReactNode; wide?: boolean }) {
  useEffect(() => {
    const k = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    window.addEventListener("keydown", k);
    return () => window.removeEventListener("keydown", k);
  }, [onClose]);
  return (
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className={"modal" + (wide ? " modal-wide" : "")} role="dialog" aria-modal="true" aria-label={title}>
        <header className="modal-head">
          <h2>{title}</h2>
          <button className="icon-btn" onClick={onClose} aria-label={t("Close")}><Icon name="close" /></button>
        </header>
        <div className="modal-body">{children}</div>
      </div>
    </div>
  );
}

export function Empty({ icon, title, text, action }: { icon: string; title: string; text?: string; action?: ReactNode }) {
  return (
    <div className="empty">
      <span className="empty-icon"><Icon name={icon} size={28} /></span>
      <h3>{title}</h3>
      {text && <p>{text}</p>}
      {action}
    </div>
  );
}

// MARK: toasts

export const toasts = new Store<{ id: number; text: string; tone: "info" | "error" }[]>([]);
let toastId = 0;
export function toast(text: string, tone: "info" | "error" = "info") {
  const id = ++toastId;
  toasts.set((l) => [...l, { id, text, tone }]);
  setTimeout(() => toasts.set((l) => l.filter((x) => x.id !== id)), 4200);
}
export const errText = (e: unknown) => {
  const m = (e as { message?: string })?.message;
  // What browsers say when there's no internet ("Failed to fetch" and friends) means nothing to people.
  if (m && /failed to fetch|networkerror|load failed|network request failed|failed to send a request/i.test(m)) return t("Please check your connection and try again.");
  if (m && /invalid login credentials/i.test(m)) return t("That email and password don't match. Check them and try again.");
  if (m && /already registered|already exists/i.test(m)) return t("There's already an account with that email. Sign in instead.");
  const oldApp = m?.match(/^(.*) needs the latest Let Talk to join group calls\.$/);
  if (oldApp) return t("{0} needs the latest Let Talk to join group calls.", oldApp[1]);
  const group = m && groupErrorText(m);
  if (group) return t(group);
  const notHere = m?.match(/^(.*) isn't on Let Talk yet\.$/);
  if (notHere) return t("{0} isn't on Let Talk yet.", notHere[1]);
  if (m?.startsWith("The server returned an error")) return t("The server returned an error. Please try again.");
  return m ? t(m) : t("Unknown error occurred");
};

export function Toasts() {
  const list = useStore(toasts);
  return (
    <div className="toasts" role="status" aria-live="polite">
      {list.map((x) => <div key={x.id} className={"toast toast-" + x.tone}>{x.text}</div>)}
    </div>
  );
}

/** "Before we translate": text goes to Google/OpenAI only after the user agrees (iOS AIConsent). */
export function ConsentGate({ always }: { always?: boolean }) {
  const core = useCore();
  const consent = useStore(core.translator.consent);
  const [dismissed, setDismissed] = useState(false);
  if (consent || (dismissed && !always)) return null;
  return (
    <div className="consent">
      <Icon name="globe" size={22} />
      <div>
        <strong>{t("Before we translate")}</strong>
        <p>{t("Let Talk sends message text and call speech to our translation provider (Google Translate or OpenAI) to translate it. Nothing is used for advertising.")}</p>
      </div>
      <div className="consent-actions">
        <button className="btn ghost sm" onClick={() => { setDismissed(true); void core.translator.giveConsent(false); }}>{t("Not now")}</button>
        <button className="btn primary sm" onClick={() => void core.translator.giveConsent(true)}>{t("I Agree")}</button>
      </div>
    </div>
  );
}

/** BCP-47 locale of the app language, for dates and times. */
export const appLocale = () => (currentLanguage() === "zh" ? "zh-Hans" : currentLanguage());

export const clockTime = (iso: string) => new Date(iso).toLocaleTimeString(appLocale(), { hour: "numeric", minute: "2-digit" });

export function formatTime(iso: string): string {
  const d = new Date(iso);
  const now = new Date();
  if (d.toDateString() === now.toDateString()) return clockTime(iso);
  const y = new Date(now); y.setDate(now.getDate() - 1);
  if (d.toDateString() === y.toDateString()) {
    const word = new Intl.RelativeTimeFormat(appLocale(), { numeric: "auto" }).format(-1, "day");
    return word.charAt(0).toLocaleUpperCase(appLocale()) + word.slice(1);
  }
  return d.toLocaleDateString(appLocale(), { month: "short", day: "numeric" });
}
