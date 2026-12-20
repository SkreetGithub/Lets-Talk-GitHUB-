// Live call translation, wire-compatible with LiveTranslation.swift:
//
//   my speech -> speech-to-text -> `translate` function -> data channel packet -> other side
//   shows the subtitle and speaks it with `speak` in THEIR language, in MY chosen voice.
//
// Packets (JSON text on the "subtitles" data channel; absent fields are omitted):
//   { "type": "lang", "lang": "es", "voice": "female-3" }
//   { "type": "subtitle", "lang": "<target>", "source": "es", "original": "...", "translated": "...", "voice": "female-3" }
//
// Speech-to-text is pluggable (SpeechToText). The default uses the Web Speech API, which
// exists in Chrome and Edge (and Safari 14.1+ with caveats) but NOT Firefox. A server-side
// provider can be plugged in later without touching the rest (see ARCHITECTURE.md).
import type { Backend } from "../backend";
import { languageByCode, LANGUAGES, type LetTalkLanguage } from "../languages";
import { Store } from "../util";
import type { CallEngine } from "./callEngine";

export interface SpeechToText {
  readonly supported: boolean;
  /** Calls onText with the cumulative transcript of the current session; onEnd when it stops. */
  start(locale: string, onText: (text: string) => void, onEnd: (error?: string) => void): void;
  stop(): void;
}

type SR = {
  lang: string; continuous: boolean; interimResults: boolean; maxAlternatives: number;
  onresult: ((e: { results: ArrayLike<ArrayLike<{ transcript: string }> & { isFinal: boolean }> }) => void) | null;
  onerror: ((e: { error: string }) => void) | null;
  onend: (() => void) | null;
  start(): void; stop(): void; abort(): void;
};

export class WebSpeechToText implements SpeechToText {
  private rec: SR | null = null;
  private Ctor = (globalThis as unknown as { SpeechRecognition?: new () => SR; webkitSpeechRecognition?: new () => SR }).SpeechRecognition
    ?? (globalThis as unknown as { webkitSpeechRecognition?: new () => SR }).webkitSpeechRecognition;
  get supported() { return Boolean(this.Ctor); }

  start(locale: string, onText: (t: string) => void, onEnd: (error?: string) => void) {
    if (!this.Ctor) { onEnd("unsupported"); return; }
    this.stop();
    const rec = new this.Ctor();
    rec.lang = locale; rec.continuous = true; rec.interimResults = true; rec.maxAlternatives = 1;
    let error: string | undefined;
    rec.onresult = (e) => {
      let text = "";
      for (let i = 0; i < e.results.length; i++) text += e.results[i][0].transcript;
      onText(text.trim());
    };
    rec.onerror = (e) => { error = e.error; };
    rec.onend = () => { if (this.rec === rec) this.rec = null; onEnd(error); };
    this.rec = rec;
    try { rec.start(); } catch { onEnd("start-failed"); }
  }

  stop() {
    const r = this.rec;
    this.rec = null;
    if (r) { r.onend = null; try { r.abort(); } catch { /* already stopped */ } }
  }
}

interface Packet { type: string; lang?: string; source?: string; original?: string; translated?: string; voice?: string }

export interface LiveTranslationState {
  active: boolean;
  myLanguage: LetTalkLanguage;
  peerLanguage: LetTalkLanguage | null;
  subtitle: string;
  mySpeech: string;
  speakAloud: boolean;
  muted: boolean;
  error: string | null;
  sttSupported: boolean;
}

export class LiveTranslationSession {
  readonly state: Store<LiveTranslationState>;
  private debounce: ReturnType<typeof setTimeout> | null = null;
  private clearTimer: ReturnType<typeof setTimeout> | null = null;
  private unduckTimer: ReturnType<typeof setTimeout> | null = null;
  private lastSent = "";
  private ignoreUntil = 0;
  private peerVoice: string | null = null;
  private failures = 0;
  private player: HTMLAudioElement | null = null;

  constructor(
    private engine: CallEngine,
    private backend: Backend,
    private myVoice: () => string | null,
    private stt: SpeechToText = new WebSpeechToText(),
  ) {
    this.state = new Store<LiveTranslationState>({
      active: false, myLanguage: LANGUAGES[0], peerLanguage: null, subtitle: "", mySpeech: "",
      speakAloud: true, muted: false, error: null, sttSupported: stt.supported,
    });
    engine.events.on("data", (text) => this.handleIncoming(text));
    engine.events.on("channelOpen", () => { if (this.state.get().active) this.sendLang(); });
    engine.events.on("ended", () => this.stop());
  }

  setMyLanguage(code: string) {
    const lang = languageByCode(code) ?? LANGUAGES[0];
    this.state.set((s) => ({ ...s, myLanguage: lang }));
    if (this.state.get().active) { this.stt.stop(); this.sendLang(); this.listen(); }
  }

  setSpeakAloud(on: boolean) { this.state.set((s) => ({ ...s, speakAloud: on })); }

  start() {
    if (this.state.get().active) return;
    this.lastSent = ""; this.failures = 0;
    this.state.set((s) => ({ ...s, active: true, error: s.sttSupported ? null : "This browser can't recognize speech. Use Chrome or Edge to send translations; you'll still receive them." }));
    this.sendLang();
    this.listen();
  }

  stop() {
    if (this.debounce) clearTimeout(this.debounce);
    this.stt.stop();
    this.player?.pause();
    globalThis.speechSynthesis?.cancel();
    this.engine.setRemoteVolume(1);
    this.peerVoice = null; this.lastSent = "";
    this.state.set((s) => ({ ...s, active: false, subtitle: "", mySpeech: "", peerLanguage: null, muted: false }));
  }

  /** Muting the call also stops recognition, so nothing I say is translated or sent. */
  setMuted(muted: boolean) {
    this.state.set((s) => ({ ...s, muted }));
    if (!this.state.get().active) return;
    if (muted) { if (this.debounce) clearTimeout(this.debounce); this.stt.stop(); this.lastSent = ""; this.state.set((s) => ({ ...s, mySpeech: "" })); }
    else { this.lastSent = ""; this.listen(); }
  }

  // MARK: me -> peer

  private sendLang() {
    this.send({ type: "lang", lang: this.state.get().myLanguage.code, voice: this.myVoice() ?? undefined });
  }

  private listen() {
    const s = this.state.get();
    if (!s.active || s.muted || !this.stt.supported) return;
    this.lastSent = "";
    this.stt.start(s.myLanguage.locale, (text) => this.onPartial(text), (err) => {
      const now = this.state.get();
      if (!now.active || now.muted) return;
      if (err === "not-allowed" || err === "service-not-allowed") {
        if (++this.failures >= 3) { this.state.set((p) => ({ ...p, error: "Live translation needs microphone access." })); return; }
      }
      // Recognition stops after silence or ~1 min in Chrome: restart while the call is on.
      setTimeout(() => this.listen(), err ? 1500 : 250);
    });
  }

  private onPartial(text: string) {
    if (this.state.get().muted || Date.now() < this.ignoreUntil) return; // don't re-translate our own TTS
    this.failures = 0;
    this.state.set((s) => ({ ...s, mySpeech: text }));
    if (this.debounce) clearTimeout(this.debounce);
    this.debounce = setTimeout(() => void this.flush(), 700); // ~0.7 s of stable text
  }

  private async flush() {
    const s = this.state.get();
    const text = s.mySpeech.trim();
    if (s.muted || !text || text === this.lastSent) return;
    const chunk = text.startsWith(this.lastSent) ? text.slice(this.lastSent.length).trim() : text;
    this.lastSent = text;
    if (!chunk) return;
    const target = s.peerLanguage?.code ?? (s.myLanguage.code === "en" ? "es" : "en");
    try {
      const r = await this.backend.translate(chunk, s.myLanguage.code, target);
      const now = this.state.get();
      if (!now.active || now.muted) return;
      this.send({ type: "subtitle", lang: target, source: s.myLanguage.code, original: chunk, translated: r.translatedText, voice: this.myVoice() ?? undefined });
    } catch {
      this.state.set((p) => ({ ...p, error: "Translation is unavailable right now." }));
    }
  }

  private send(p: Packet) { this.engine.sendData(JSON.stringify(p)); }

  // MARK: peer -> me

  handleIncoming(text: string) {
    let p: Packet;
    try { p = JSON.parse(text); } catch { return; }
    if (p.type === "lang") {
      const lang = languageByCode(p.lang);
      if (lang) this.state.set((s) => ({ ...s, peerLanguage: lang }));
      if (p.voice) this.peerVoice = p.voice;
    } else if (p.type === "subtitle" && p.translated) {
      const translated = p.translated;
      this.state.set((s) => ({ ...s, subtitle: translated, peerLanguage: languageByCode(p.source) ?? s.peerLanguage }));
      if (this.clearTimer) clearTimeout(this.clearTimer);
      this.clearTimer = setTimeout(() => this.state.set((s) => ({ ...s, subtitle: "" })), 6000);
      if (this.state.get().speakAloud) void this.speak(translated, p.voice ?? this.peerVoice);
    }
  }

  /** Their words, in MY language, in THEIR chosen voice (Google WaveNet via `speak`). */
  private async speak(text: string, voiceId: string | null) {
    const estimate = text.length * 80 + 800;
    this.ignoreUntil = Date.now() + estimate;
    this.duck(estimate);
    const lang = this.state.get().myLanguage;
    if (voiceId && typeof Audio !== "undefined") {
      try {
        const blob = await this.backend.speak(text, voiceId, lang.code);
        const url = URL.createObjectURL(blob);
        this.player?.pause();
        const a = new Audio(url);
        this.player = a;
        a.onloadedmetadata = () => {
          const ms = (a.duration || 0) * 1000;
          this.ignoreUntil = Math.max(this.ignoreUntil, Date.now() + ms + 500);
          this.duck(ms + 300);
        };
        a.onended = () => URL.revokeObjectURL(url);
        await a.play();
        return;
      } catch { /* fall back to the browser voice */ }
    }
    const synth = globalThis.speechSynthesis;
    if (!synth) return;
    const u = new SpeechSynthesisUtterance(text);
    u.lang = lang.locale;
    synth.speak(u);
  }

  /** Turns the other person's real voice down while their translation plays. */
  private duck(ms: number) {
    this.engine.setRemoteVolume(0.25);
    if (this.unduckTimer) clearTimeout(this.unduckTimer);
    this.unduckTimer = setTimeout(() => this.engine.setRemoteVolume(1), Math.max(500, ms));
  }
}
