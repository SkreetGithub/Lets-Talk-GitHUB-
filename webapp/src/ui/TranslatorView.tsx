import { useEffect, useRef, useState } from "react";
import { LANGUAGES, WebSpeechToText, browserStorage, decodeEntities, effectiveVoiceId, languageByCode } from "../core";
import { useCore, useStore } from "./hooks";
import { Icon } from "./icons";
import { ConsentGate, Modal, Spinner, errText, toast } from "./components";
import { t } from "../i18n";

/** The languages the iPhone's Translator tab offers (UnifiedTranslationService.allLanguages). */
export const TRANSLATOR_LANGUAGES: [string, string][] = [
  ["en", "English"], ["es", "Spanish"], ["fr", "French"], ["de", "German"], ["it", "Italian"], ["pt", "Portuguese"], ["ru", "Russian"],
  ["ja", "Japanese"], ["ko", "Korean"], ["zh", "Chinese"], ["ar", "Arabic"], ["hi", "Hindi"], ["nl", "Dutch"], ["sv", "Swedish"],
  ["no", "Norwegian"], ["da", "Danish"], ["fi", "Finnish"], ["pl", "Polish"], ["tr", "Turkish"], ["th", "Thai"], ["vi", "Vietnamese"],
  ["id", "Indonesian"], ["ms", "Malay"], ["tl", "Filipino"], ["he", "Hebrew"], ["uk", "Ukrainian"], ["cs", "Czech"], ["hu", "Hungarian"],
  ["ro", "Romanian"], ["bg", "Bulgarian"], ["hr", "Croatian"], ["sk", "Slovak"], ["sl", "Slovenian"], ["et", "Estonian"], ["lv", "Latvian"],
  ["lt", "Lithuanian"], ["el", "Greek"], ["is", "Icelandic"], ["ga", "Irish"], ["cy", "Welsh"], ["mt", "Maltese"], ["eu", "Basque"],
  ["ca", "Catalan"], ["gl", "Galician"],
];

interface Saved { id: string; from: string; to: string; source: string; text: string; fav: boolean }
interface SavedState { from: string; to: string; items: Saved[] }
const KEY = "lettalk.translator.v1";
const MAX_CHARS = 5000; // the translate function refuses more

/** Language name in the reader's own language, from the browser. */
function langName(code: string, ui: string): string {
  try { return new Intl.DisplayNames([ui], { type: "language" }).of(code) ?? code; } catch { return TRANSLATOR_LANGUAGES.find((l) => l[0] === code)?.[1] ?? code; }
}

export function TranslatorView() {
  const core = useCore();
  const prefs = useStore(core.prefs);
  const consent = useStore(core.translator.consent);
  const [saved, setSaved] = useState<SavedState>({ from: "auto", to: prefs.language === "en" ? "es" : prefs.language, items: [] });
  const [source, setSource] = useState("");
  const [result, setResult] = useState<Saved | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [listening, setListening] = useState(false);
  const [speaking, setSpeaking] = useState(false);
  const [history, setHistory] = useState(false);
  const stt = useRef(new WebSpeechToText());
  const player = useRef<HTMLAudioElement | null>(null);
  const run = useRef(0);
  const key = `${KEY}.${core.auth.userId}`; // two people sharing a computer don't see each other's history

  useEffect(() => {
    void Promise.resolve(browserStorage.getItem(key)).then((raw) => { try { if (raw) setSaved(JSON.parse(raw)); } catch { /* start fresh */ } });
    return () => { stt.current.stop(); player.current?.pause(); };
  }, [key]);

  const keep = (next: SavedState) => { setSaved(next); void browserStorage.setItem(key, JSON.stringify(next)); };

  async function translate(text = source) {
    const clean = text.trim();
    if (!clean || !consent) return;
    const mine = ++run.current;
    stt.current.stop(); setListening(false);
    setBusy(true); setError("");
    try {
      const r = await core.backend.translate(clean, saved.from === "auto" ? null : saved.from, saved.to);
      if (mine !== run.current) return;
      const item: Saved = { id: crypto.randomUUID(), from: saved.from === "auto" ? r.detectedLanguage ?? "auto" : saved.from, to: saved.to, source: clean, text: decodeEntities(r.translatedText), fav: false };
      setResult(item);
      const favs = saved.items.filter((i) => i.fav);
      keep({ ...saved, items: [item, ...saved.items.filter((i) => !i.fav && !(i.source === clean && i.to === item.to)).slice(0, 49), ...favs] });
    } catch (e) { if (mine === run.current) setError(errText(e)); }
    if (mine === run.current) setBusy(false);
  }

  function swap() {
    const from = saved.from === "auto" ? (result?.from && result.from !== "auto" ? result.from : prefs.language) : saved.from;
    keep({ ...saved, from: saved.to, to: from });
    if (result) { setSource(result.text); setResult(null); }
  }

  function listen() {
    if (listening) { stt.current.stop(); setListening(false); return; }
    setError(""); setListening(true);
    const code = saved.from === "auto" ? prefs.language : saved.from;
    stt.current.start(languageByCode(code)?.locale ?? code, setSource, (err) => {
      setListening(false);
      if (err === "not-allowed") setError(t("Allow microphone access in your browser to speak."));
    });
  }

  async function speak(item: Saved) {
    setSpeaking(true);
    try {
      // The Let Talk voices cover the 12 app languages; other languages use the computer's own voice.
      if (!LANGUAGES.some((l) => l.code === item.to)) throw new Error("no Let Talk voice");
      const url = URL.createObjectURL(await core.backend.speak(item.text.slice(0, 800), effectiveVoiceId(core.auth.profile) ?? "female-1", item.to));
      player.current?.pause();
      const a = player.current = new Audio(url);
      a.onended = () => { URL.revokeObjectURL(url); setSpeaking(false); };
      await a.play();
    } catch {
      const u = new SpeechSynthesisUtterance(item.text);
      u.lang = item.to; u.onend = u.onerror = () => setSpeaking(false);
      if (globalThis.speechSynthesis) speechSynthesis.speak(u); else setSpeaking(false);
    }
  }

  function toggleFav(item: Saved) {
    const next = { ...item, fav: !item.fav };
    if (result?.id === item.id) setResult(next);
    keep({ ...saved, items: saved.items.map((i) => (i.id === item.id ? next : i)) });
  }

  const options = TRANSLATOR_LANGUAGES.map(([c]) => <option key={c} value={c}>{langName(c, prefs.language)}</option>);

  return (
    <section className="settings-page translator">
      <header className="page-head">
        <h1>{t("Translator")}</h1>
        <button className="btn ghost sm" onClick={() => setHistory(true)}>{t("History")}</button>
      </header>
      <div className="page-body wide">
        <ConsentGate always />
        <div className="tr-langs">
          <label className="field"><span>{t("Translate From")}</span>
            <select value={saved.from} onChange={(e) => keep({ ...saved, from: e.target.value })}><option value="auto">{t("Auto Detect")}</option>{options}</select>
          </label>
          <button className="icon-btn" onClick={swap} aria-label={t("Swap Languages")} title={t("Swap Languages")}><Icon name="swap" /></button>
          <label className="field"><span>{t("Translate To")}</span>
            <select value={saved.to} onChange={(e) => { keep({ ...saved, to: e.target.value }); setResult(null); }}>{options}</select>
          </label>
        </div>
        <div className="tr-cards">
          <div className="card tr-card">
            <textarea dir="auto" maxLength={MAX_CHARS} value={source} placeholder={listening ? t("Listening…") : t("Type or paste text to translate...")} aria-label={t("Type or paste text to translate...")}
              onChange={(e) => setSource(e.target.value)} onKeyDown={(e) => { if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) { e.preventDefault(); void translate(); } }} />
            <div className="tr-actions">
              {stt.current.supported && <button className={"icon-btn" + (listening ? " accent" : "")} onClick={listen} aria-label={t("Speak")} title={t("Speak")}><Icon name="mic" /></button>}
              {source && <button className="icon-btn" onClick={() => { setSource(""); setResult(null); setError(""); }} aria-label={t("Clear")} title={t("Clear")}><Icon name="close" /></button>}
              <button className="btn primary" onClick={() => void translate()} disabled={busy || !source.trim() || !consent}>{busy ? <Spinner /> : t("Translate")}</button>
            </div>
          </div>
          <div className="card tr-card" aria-live="polite">
            {error ? <p className="form-error" role="alert">{error}</p> : result ? <p className="tr-text" dir="auto">{result.text}</p> : <p className="muted">{t("Your translation appears here.")}</p>}
            {result && !error && (
              <div className="tr-actions">
                <button className="icon-btn" onClick={() => void speak(result)} aria-label={t("Listen")} title={t("Listen")}>{speaking ? <Spinner /> : <Icon name="speaker" />}</button>
                <button className="icon-btn" onClick={() => void navigator.clipboard.writeText(result.text).then(() => toast(t("Copied")), () => toast(t("Couldn't copy."), "error"))} aria-label={t("Copy")} title={t("Copy")}><Icon name="copy" /></button>
                <button className="icon-btn" onClick={() => toggleFav(result)} aria-pressed={result.fav} aria-label={t("Favorites")} title={t("Favorites")}><Icon name="heart" fill={result.fav ? "currentColor" : "none"} className={result.fav ? "fav" : ""} /></button>
              </div>
            )}
          </div>
        </div>
      </div>
      {history && (
        <Modal title={t("Translation History")} onClose={() => setHistory(false)}>
          {saved.items.length === 0 ? <p className="muted">{t("Your translations will appear here.")}</p> : (
            <>
              <div className="list compact">
                {[...saved.items].sort((a, b) => Number(b.fav) - Number(a.fav)).map((i) => (
                  <div key={i.id} className="row static">
                    <button className="row-main tr-hist" onClick={() => { setSource(i.source); setResult(i); setError(""); keep({ ...saved, to: i.to }); setHistory(false); }}>
                      <span className="row-sub" dir="auto">{i.source}</span><strong dir="auto">{i.text}</strong>
                    </button>
                    <button className="icon-btn" onClick={() => toggleFav(i)} aria-pressed={i.fav} aria-label={t("Favorites")}><Icon name="heart" fill={i.fav ? "currentColor" : "none"} className={i.fav ? "fav" : ""} /></button>
                  </div>
                ))}
              </div>
              <button className="btn ghost block" onClick={() => keep({ ...saved, items: [] })}>{t("Clear History")}</button>
            </>
          )}
        </Modal>
      )}
    </section>
  );
}
