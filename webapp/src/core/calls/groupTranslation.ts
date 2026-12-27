// Live translation for group calls (spec §5): speech-to-text once on my device, my ORIGINAL
// words go to every peer; each receiver translates into their own language. Subtitles are
// per speaker; only one translated voice plays at a time (the active speaker), never overlapping.
import type { Backend } from "../backend";
import { languageByCode } from "../languages";
import { Store } from "../util";
import type { GroupCallEngine } from "./groupEngine";
import type { SpeechToText } from "./liveTranslation";

export interface GroupLine { text: string; original: string; at: number }

export interface GroupTranslationState {
  active: boolean;
  muted: boolean;
  mySpeech: string;
  /** Latest line per speaker (user id), already in my language. */
  lines: Record<string, GroupLine>;
  /** Language each peer told us they speak. */
  peerLanguages: Record<string, string>;
  speaking: string | null;  // whose translated voice is playing
  speakAloud: boolean;
  error: string | null;
}

interface Packet { type: string; lang?: string; source?: string; original?: string; translated?: string; voice?: string; name?: string; seq?: number }
interface QueueItem { speaker: string; text: string; voice: string | null; at: number }

export class GroupTranslation {
  readonly state = new Store<GroupTranslationState>({ active: false, muted: false, mySpeech: "", lines: {}, peerLanguages: {}, speaking: null, speakAloud: true, error: null });
  private voices: Record<string, string> = {};
  private debounce: ReturnType<typeof setTimeout> | null = null;
  private clearTimers: Record<string, ReturnType<typeof setTimeout>> = {};
  private lastSent = "";
  private seq = 0;
  private ignoreUntil = 0;
  private queue: QueueItem[] = [];
  private playing = false;
  private player: HTMLAudioElement | null = null;

  constructor(
    private engine: GroupCallEngine,
    private backend: Pick<Backend, "translate" | "speak">,
    private stt: SpeechToText,
    private my: { language: () => string; locale: () => string; voice: () => string | null; name: () => string },
  ) {
    engine.events.on("data", ({ from, text }) => void this.handle(from, text));
    engine.events.on("channelOpen", (peer) => { if (this.state.get().active) engine.sendTo(peer, JSON.stringify(this.langPacket())); });
    engine.events.on("ended", () => this.stop());
  }

  private langPacket(): Packet { return { type: "lang", lang: this.my.language(), voice: this.my.voice() ?? undefined, name: this.my.name() }; }

  start() {
    if (this.state.get().active) return;
    this.state.set((s) => ({ ...s, active: true, error: this.stt.supported ? null : "This browser can't recognize speech; you'll still see everyone's translations." }));
    this.engine.broadcast(JSON.stringify(this.langPacket()));
    this.listen();
  }

  stop() {
    this.stt.stop();
    if (this.debounce) clearTimeout(this.debounce);
    this.queue = []; this.player?.pause(); this.playing = false;
    globalThis.speechSynthesis?.cancel();
    this.state.set((s) => ({ ...s, active: false, muted: false, mySpeech: "", lines: {}, speaking: null }));
  }

  setMuted(muted: boolean) {
    this.state.set((s) => ({ ...s, muted }));
    if (!this.state.get().active) return;
    if (muted) { this.stt.stop(); this.lastSent = ""; } else this.listen();
  }

  setSpeakAloud(on: boolean) { this.state.set((s) => ({ ...s, speakAloud: on })); if (!on) this.queue = []; }

  /** My language changed mid-call: tell everyone. */
  languageChanged() { if (this.state.get().active) { this.engine.broadcast(JSON.stringify(this.langPacket())); this.stt.stop(); this.listen(); } }

  private listen() {
    const s = this.state.get();
    if (!s.active || s.muted || !this.stt.supported) return;
    this.lastSent = "";
    this.stt.start(this.my.locale(), (text) => this.onPartial(text), (err) => {
      const now = this.state.get();
      if (now.active && !now.muted) setTimeout(() => this.listen(), err ? 1500 : 250);
    });
  }

  private onPartial(text: string) {
    if (this.state.get().muted || Date.now() < this.ignoreUntil) return;
    this.state.set((s) => ({ ...s, mySpeech: text }));
    if (this.debounce) clearTimeout(this.debounce);
    this.debounce = setTimeout(() => this.flush(), 700);
  }

  /** Sends only what's new since the last chunk, untranslated, to every peer. */
  flush() {
    const text = this.state.get().mySpeech.trim();
    if (!text || text === this.lastSent || this.state.get().muted) return;
    const chunk = text.startsWith(this.lastSent) ? text.slice(this.lastSent.length).trim() : text;
    this.lastSent = text;
    if (!chunk) return;
    const p: Packet = { type: "subtitle", source: this.my.language(), original: chunk, voice: this.my.voice() ?? undefined, seq: ++this.seq };
    this.engine.broadcast(JSON.stringify(p));
  }

  /** For tests: pretend the recognizer heard this. */
  simulateSpeech(text: string) { this.state.set((s) => ({ ...s, mySpeech: text })); this.flush(); }

  private async handle(from: string, raw: string) {
    let p: Packet;
    try { p = JSON.parse(raw); } catch { return; }
    if (p.type === "lang") {
      if (p.lang) this.state.set((s) => ({ ...s, peerLanguages: { ...s.peerLanguages, [from]: p.lang! } }));
      if (p.voice) this.voices[from] = p.voice;
      return;
    }
    if (p.type !== "subtitle" || !p.original) return;
    const mine = this.my.language();
    const source = p.source ?? this.state.get().peerLanguages[from] ?? null;
    let text = p.original;
    if (source?.slice(0, 2) !== mine) {
      try { text = (await this.backend.translate(p.original, source, mine)).translatedText || p.original; }
      catch { this.state.set((s) => ({ ...s, error: "Translation is unavailable right now." })); }
    }
    this.state.set((s) => ({ ...s, lines: { ...s.lines, [from]: { text, original: p.original!, at: Date.now() } } }));
    clearTimeout(this.clearTimers[from]);
    this.clearTimers[from] = setTimeout(() => this.state.set((s) => { const lines = { ...s.lines }; delete lines[from]; return { ...s, lines }; }), 6000);
    if (this.state.get().speakAloud && source?.slice(0, 2) !== mine) this.enqueue({ speaker: from, text, voice: p.voice ?? this.voices[from] ?? null, at: Date.now() });
  }

  /** Spec §5: only the active speaker is voiced; one at a time; max 3 queued; drop > 8 s old. */
  private enqueue(item: QueueItem) {
    this.queue = this.queue.filter((q) => q.speaker === item.speaker);
    this.queue.push(item);
    if (this.queue.length > 3) this.queue = this.queue.slice(-3);
    void this.playNext();
  }

  private async playNext() {
    if (this.playing) return;
    const now = Date.now();
    this.queue = this.queue.filter((q) => now - q.at <= 8000);
    const item = this.queue.shift();
    if (!item) { this.state.set((s) => ({ ...s, speaking: null })); return; }
    this.playing = true;
    this.state.set((s) => ({ ...s, speaking: item.speaker }));
    this.engine.setPeerVolume(item.speaker, 0.25);
    this.ignoreUntil = Date.now() + item.text.length * 80 + 800;
    try {
      await this.say(item);
    } finally {
      this.engine.setPeerVolume(item.speaker, 1);
      this.playing = false;
      void this.playNext();
    }
  }

  private async say(item: QueueItem) {
    const lang = languageByCode(this.my.language());
    if (item.voice && typeof Audio !== "undefined") {
      try {
        const blob = await this.backend.speak(item.text, item.voice, this.my.language());
        const url = URL.createObjectURL(blob);
        const a = new Audio(url);
        this.player = a;
        await new Promise<void>((resolve) => { a.onended = () => resolve(); a.onerror = () => resolve(); void a.play().catch(() => resolve()); });
        URL.revokeObjectURL(url);
        return;
      } catch { /* device voice */ }
    }
    const synth = globalThis.speechSynthesis;
    if (!synth) return;
    await new Promise<void>((resolve) => {
      const u = new SpeechSynthesisUtterance(item.text);
      u.lang = lang?.locale ?? "en-US";
      u.onend = () => resolve(); u.onerror = () => resolve();
      synth.speak(u);
      setTimeout(resolve, item.text.length * 90 + 1500); // never hang the queue
    });
  }
}
