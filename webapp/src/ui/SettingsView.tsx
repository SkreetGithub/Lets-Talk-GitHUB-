import { useEffect, useRef, useState } from "react";
import { effectiveVoiceId, languageByCode } from "../core";
import { useCore, useProfile, useStore } from "./hooks";
import { Icon } from "./icons";
import { Avatar, Modal, Spinner, errText, toast } from "./components";
import { LanguagePicker } from "./LanguagePicker";
import { NumberPicker } from "./NumberPicker";
import { MyQrModal } from "./ContactsView";
import { t } from "../i18n";
import { installPrompt } from "../pwa";
import { PlanPage } from "./PlansView";
import { tourOpen } from "./Tour";
import { tourStrings } from "../i18n/tour";
import { currentLanguage } from "../i18n";

const pages = [
  { id: "profile", icon: "users", label: "Profile" },
  { id: "plan", icon: "shield", label: "Plan" },
  { id: "language", icon: "globe", label: "Language & Translation" },
  { id: "voice", icon: "speaker", label: "Translated Voice" },
  { id: "privacy", icon: "shield", label: "Privacy & Safety" },
  { id: "account", icon: "settings", label: "Account" },
  { id: "help", icon: "globe", label: "Help" },
  { id: "about", icon: "captions", label: "About" },
];

function Menu({ page, onPage }: { page: string; onPage: (p: string) => void }) {
  const core = useCore();
  const me = useStore(core.auth.session);
  const profile = me.status === "ready" ? me.profile : null;
  return (
    <div className="pane">
      <header className="pane-head"><h1>{t("Settings")}</h1></header>
      {profile && (
        <button className="me-card" onClick={() => onPage("profile")}>
          <Avatar name={profile.name} photo={profile.photoUrl} size={52} />
          <span><strong>{profile.name}</strong><span className="muted">{profile.phone}</span></span>
        </button>
      )}
      <div className="list">
        {pages.map((p) => (
          <button key={p.id} className={"row settings-row" + (page === p.id ? " on" : "")} onClick={() => onPage(p.id)}>
            <span className="row-icon"><Icon name={p.icon} size={18} /></span>
            <span className="row-main"><strong>{t(p.label)}</strong></span>
          </button>
        ))}
      </div>
    </div>
  );
}

function Page({ page, onBack }: { page: string; onBack?: () => void }) {
  const title = t(pages.find((p) => p.id === page)?.label ?? "Settings");
  return (
    <section className="settings-page">
      <header className="page-head">
        {onBack && <button className="icon-btn" onClick={onBack} aria-label="Back"><Icon name="back" className="flip-rtl" /></button>}
        <h1>{title}</h1>
      </header>
      <div className="page-body">
        {page === "profile" && <ProfilePage />}
        {page === "plan" && <PlanPage />}
        {page === "language" && <LanguagePage />}
        {page === "voice" && <VoicePage />}
        {page === "privacy" && <PrivacyPage />}
        {page === "account" && <AccountPage />}
        {page === "help" && <HelpPage />}
        {page === "about" && <AboutPage />}
      </div>
    </section>
  );
}

export const SettingsPane = { Menu, Page };

function ProfilePage() {
  const core = useCore();
  const me = core.auth.profile!;
  const [name, setName] = useState(me.name);
  const [saving, setSaving] = useState(false);
  const [changing, setChanging] = useState(false);
  const [qr, setQr] = useState(false);
  const file = useRef<HTMLInputElement>(null);

  async function photo(f: File) {
    try { await core.auth.setProfilePhoto(await squareJpeg(f, 512)); toast(t("Profile Photo")); }
    catch (e) { toast(errText(e), "error"); }
  }

  return (
    <>
      <div className="profile-hero">
        <button className="avatar-edit" onClick={() => file.current?.click()} aria-label={t("Change Photo")}>
          <Avatar name={me.name} photo={me.photoUrl} size={104} />
          <span className="avatar-edit-badge"><Icon name="image" size={16} /></span>
        </button>
        <input ref={file} type="file" accept="image/*" hidden onChange={(e) => { const f = e.target.files?.[0]; if (f) void photo(f); }} />
      </div>
      <div className="card">
        <label className="field"><span>{t("Full Name")}</span><input value={name} onChange={(e) => setName(e.target.value)} /></label>
        <div className="kv"><span>{t("Email")}</span><strong>{me.email}</strong></div>
        <button className="btn primary" disabled={saving || !name.trim() || name === me.name} onClick={async () => {
          setSaving(true);
          try { await core.auth.updateProfile({ name: name.trim() }); toast(t("Save")); } catch (e) { toast(errText(e), "error"); }
          setSaving(false);
        }}>{saving ? <Spinner /> : t("Save")}</button>
      </div>
      <div className="card">
        <div className="kv"><span>{t("My Let Talk Number")}</span><strong>{me.phone}</strong></div>
        <div className="btn-row">
          <button className="btn ghost" onClick={() => setQr(true)}><Icon name="qr" size={16} /> {t("My QR Code")}</button>
          <button className="btn ghost" onClick={() => setChanging(true)}>{t("Change Number")}</button>
        </div>
      </div>
      {qr && <MyQrModal onClose={() => setQr(false)} />}
      {changing && <Modal title={t("Change Number")} onClose={() => setChanging(false)} wide><NumberPicker changing onDone={() => { setChanging(false); toast(t("Save")); }} /></Modal>}
    </>
  );
}

function Toggle({ label, hint, value, onChange }: { label: string; hint?: string; value: boolean; onChange: (v: boolean) => void }) {
  return (
    <label className="toggle-row">
      <span><strong>{label}</strong>{hint && <small>{hint}</small>}</span>
      <input type="checkbox" role="switch" checked={value} onChange={(e) => onChange(e.target.checked)} />
      <i className="switch" />
    </label>
  );
}

function LanguagePage() {
  const core = useCore();
  const prefs = useStore(core.prefs);
  const consent = useStore(core.translator.consent);
  return (
    <>
      <div className="card">
        <div className="field"><span>{t("My Language")}</span>
          <LanguagePicker value={prefs.language} onChange={(code) => void core.setPrefs({ language: code })} />
        </div>
        <p className="muted small">{t("Text in your language")} · {languageByCode(prefs.language)?.name}. The whole app, incoming messages and call subtitles switch to this language.</p>
      </div>
      <div className="card">
        <Toggle label={t("Auto-translate Messages")} value={prefs.autoTranslate} onChange={(v) => void core.setPrefs({ autoTranslate: v })} />
        <Toggle label={t("Translate Calls")} value={prefs.translateCalls} onChange={(v) => void core.setPrefs({ translateCalls: v })} />
        <Toggle label={t("Speak Translations in Calls")} value={prefs.speakTranslations} onChange={(v) => void core.setPrefs({ speakTranslations: v })} />
        <Toggle label={t("AI Translation")} hint="Allow sending text and speech to the translation provider." value={consent} onChange={(v) => void core.translator.giveConsent(v)} />
      </div>
      <BrowserSupport />
    </>
  );
}

function BrowserSupport() {
  const core = useCore();
  const live = useStore(core.live.state);
  return (
    <div className={"card note" + (live.sttSupported ? "" : " warn")}>
      <strong>{t("Live Translation")}</strong>
      <p className="small">{live.sttSupported
        ? "This browser can listen to you and translate your speech during calls."
        : "This browser can't recognize speech (Firefox, some Safari versions). You'll still see and hear the other person's translations. For translating your own speech, use Chrome or Edge."}</p>
    </div>
  );
}

function VoicePage() {
  const core = useCore();
  const session = useStore(core.auth.session);
  const prefs = useStore(core.prefs);
  const me = session.status === "ready" ? session.profile : null;
  const current = effectiveVoiceId(me);
  const [gender, setGender] = useState<"male" | "female">(current?.startsWith("female") ? "female" : me?.gender ?? "female");
  const [playing, setPlaying] = useState<string | null>(null);
  async function preview(id: string) {
    setPlaying(id);
    try {
      const blob = await core.backend.speak(t("Hello") + "! " + t("Your Voice, Their Language"), id, prefs.language);
      const a = new Audio(URL.createObjectURL(blob));
      a.onended = () => setPlaying(null);
      await a.play();
    } catch (e) { toast(errText(e), "error"); setPlaying(null); }
  }
  return (
    <>
      <p className="muted">{t("Choose how you sound")}. People hear your translated words in this voice, in their language.</p>
      <div className="seg wide">
        {(["female", "male"] as const).map((g) => <button key={g} className={gender === g ? "on" : ""} onClick={() => setGender(g)}>{g === "female" ? t("Female") : t("Male")}</button>)}
      </div>
      <div className="voice-grid">
        {Array.from({ length: 8 }, (_, i) => `${gender}-${i + 1}`).map((id) => (
          <div key={id} className={"voice" + (current === id ? " on" : "")}>
            <button className="voice-pick" onClick={async () => { try { await core.auth.setVoice(id); } catch (e) { toast(errText(e), "error"); } }}>
              <span className="voice-num">{id.split("-")[1]}</span>
              <span>{t("Voice")} {id.split("-")[1]}</span>
              {current === id && <Icon name="check" size={16} />}
            </button>
            <button className="icon-btn" onClick={() => void preview(id)} aria-label="Preview">{playing === id ? <Spinner size={14} /> : <Icon name="speaker" size={16} />}</button>
          </div>
        ))}
      </div>
    </>
  );
}

function PrivacyPage() {
  const core = useCore();
  const [ids, setIds] = useState<string[] | null>(null);
  useEffect(() => { core.data.refreshBlocks().then((s) => setIds([...s])).catch(() => setIds([])); }, [core]);
  return (
    <div className="card">
      <strong>{t("Blocked Users")}</strong>
      <p className="muted small">{t("Blocked people can't call you or message you. To report someone, open their chat or contact card and tap Report.")}</p>
      {ids === null ? <Spinner /> : ids.length === 0 ? <p className="muted">{t("No Blocked Users")}</p> : ids.map((id) => (
        <BlockedRow key={id} id={id} onUnblock={async () => { await core.data.unblock(id); setIds((l) => l?.filter((x) => x !== id) ?? null); }} />
      ))}
    </div>
  );
}

function BlockedRow({ id, onUnblock }: { id: string; onUnblock: () => void }) {
  const p = useProfile(id);
  return (
    <div className="row static">
      <Avatar name={p?.name ?? "?"} photo={p?.photoUrl} size={36} />
      <span className="row-main"><strong>{p?.name ?? t("Let Talk User")}</strong></span>
      <button className="btn ghost sm" onClick={onUnblock}>{t("Unblock")}</button>
    </div>
  );
}

function AccountPage() {
  const core = useCore();
  const [confirm, setConfirm] = useState(false);
  const [typed, setTyped] = useState("");
  const [busy, setBusy] = useState(false);
  return (
    <>
      <div className="card">
        <button className="btn ghost block" onClick={() => void core.auth.signOut()}><Icon name="logout" size={16} /> {t("Sign Out")}</button>
      </div>
      <div className="card danger-zone">
        <strong>{t("Delete Account")}</strong>
        <p className="muted small">Deletes your profile, messages, calls, contacts and photos, and your sign-in. {t("This action cannot be undone.")}</p>
        <button className="btn danger" onClick={() => setConfirm(true)}>{t("Delete Account")}</button>
      </div>
      {confirm && (
        <Modal title={t("Delete Account")} onClose={() => setConfirm(false)}>
          <p>{t("This action cannot be undone.")} Type <strong>DELETE</strong> to confirm.</p>
          <input className="input" value={typed} onChange={(e) => setTyped(e.target.value)} />
          <button className="btn danger block" disabled={typed !== "DELETE" || busy} onClick={async () => {
            setBusy(true);
            try { await core.auth.deleteAccount(); } catch (e) { toast(errText(e), "error"); setBusy(false); }
          }}>{busy ? <Spinner /> : t("Delete Account")}</button>
        </Modal>
      )}
    </>
  );
}

function HelpPage() {
  const s = tourStrings(currentLanguage());
  return (
    <div className="card">
      <p className="muted small">{s.steps.chats[1]}</p>
      <button className="btn primary" onClick={() => tourOpen.set(true)}>{s.showMe}</button>
      <a className="kv-btn" href="https://lettalkapp.com/support/" target="_blank" rel="noreferrer">{t("Help & Support")}</a>
    </div>
  );
}

function AboutPage() {
  const prompt = useStore(installPrompt);
  return (
    <div className="card">
      <div className="kv"><span>{t("Version")}</span><strong>Web 0.1.0</strong></div>
      {prompt && <button className="btn primary" onClick={() => void prompt.prompt()}>Install Let Talk on this computer</button>}
      <a className="kv-btn" href="https://lettalkapp.com/support/" target="_blank" rel="noreferrer">{t("Help & Support")}</a>
      <a className="kv-btn" href="https://lettalkapp.com/privacy/" target="_blank" rel="noreferrer">{t("Privacy Policy")}</a>
      <a className="kv-btn" href="https://lettalkapp.com/terms/" target="_blank" rel="noreferrer">{t("Terms of Service")}</a>
    </div>
  );
}

/** Center-crops an image to a square JPEG (like the iPhone app's squareAvatar). */
async function squareJpeg(file: File, side: number): Promise<Blob> {
  const bmp = await createImageBitmap(file);
  const s = Math.min(bmp.width, bmp.height);
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = side;
  canvas.getContext("2d")!.drawImage(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s, 0, 0, side, side);
  return new Promise((res, rej) => canvas.toBlob((b) => (b ? res(b) : rej(new Error("encode"))), "image/jpeg", 0.85));
}
