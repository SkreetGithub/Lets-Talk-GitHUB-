// Translates incoming chat messages into MY language on display, like MessageTranslation.swift.
// The database keeps only the sender's original text plus metadata.lang; each reader translates.
import type { Backend } from "./backend";
import type { KeyValueStore } from "./platform";
import type { Message } from "./types";
import { Store } from "./util";

export interface TranslationEntry { language: string; text: string | null; source: string | null }

const CACHE_KEY = "lettalk.msgTranslations.v1";
const CONSENT_KEY = "lettalk.aiConsent.v1";
const MAX = 3000;

export class MessageTranslator {
  /** message id -> translation into `language`. text null = already in my language. */
  readonly entries = new Store<Record<string, TranslationEntry>>({});
  /** The user agreed that text is sent to the translation provider (iOS AIConsent parity). */
  readonly consent = new Store<boolean>(false);
  private inFlight = new Set<string>();
  private loaded = false;

  constructor(private backend: Backend, private kv: KeyValueStore) {}

  async load() {
    if (this.loaded) return;
    this.loaded = true;
    try {
      const raw = await this.kv.getItem(CACHE_KEY);
      if (raw) this.entries.set(JSON.parse(raw));
      this.consent.set((await this.kv.getItem(CONSENT_KEY)) === "1");
    } catch { /* fresh cache */ }
  }

  async giveConsent(yes: boolean) {
    this.consent.set(yes);
    await this.kv.setItem(CONSENT_KEY, yes ? "1" : "0");
  }

  translationFor(m: Message, myLanguage: string): TranslationEntry | null {
    const e = this.entries.get()[m.id];
    return e && e.language === myLanguage ? e : null;
  }

  /** Translates incoming text messages not yet translated into `target`. Newest first. */
  async translateIncoming(messages: Message[], myUserId: string, target: string) {
    if (!this.consent.get()) return;
    const all = this.entries.get();
    const pending = messages.filter((m) => m.type === "text" && m.senderId !== myUserId && m.content.trim()
      && all[m.id]?.language !== target && !this.inFlight.has(m.id));
    if (!pending.length) return;
    const updates: Record<string, TranslationEntry> = {};
    const work: Message[] = [];
    for (const m of pending) {
      if (m.metadata.lang && m.metadata.lang.slice(0, 2) === target) updates[m.id] = { language: target, text: null, source: m.metadata.lang };
      else work.push(m);
    }
    if (Object.keys(updates).length) this.entries.set((e) => ({ ...e, ...updates }));
    for (const m of work.reverse()) {
      this.inFlight.add(m.id);
      try {
        const source = m.metadata.lang ?? null;
        const r = await this.backend.translate(m.content, source, target);
        const translated = (r.translatedText ?? "").trim();
        const detected = r.detectedLanguage ?? source;
        const same = !translated || translated === m.content.trim() || Boolean(detected && detected.startsWith(target));
        this.entries.set((e) => ({ ...e, [m.id]: { language: target, text: same ? null : decodeEntities(translated), source: detected } }));
      } catch { /* retried on next refresh */ }
      this.inFlight.delete(m.id);
    }
    this.save();
  }

  /** Chat list previews have no message id, so they're cached by text ("preview:<text>"), like iOS. */
  previewFor(text: string, target: string): string | null {
    const e = this.entries.get()["preview:" + text];
    return e && e.language === target ? e.text : null;
  }

  async translatePreview(text: string, target: string) {
    const key = "preview:" + text;
    const trimmed = text.trim();
    if (!this.consent.get() || !trimmed || this.entries.get()[key]?.language === target) return;
    // The chat list and a notification can ask for the same line at once: both wait for one answer.
    const running = this.previews.get(key + "→" + target);
    if (running) return running;
    const work = this.runPreview(key, text, trimmed, target).finally(() => this.previews.delete(key + "→" + target));
    this.previews.set(key + "→" + target, work);
    return work;
  }

  private previews = new Map<string, Promise<void>>();

  private async runPreview(key: string, text: string, trimmed: string, target: string): Promise<void> {
    try {
      const r = await this.backend.translate(text, null, target);
      const tr = decodeEntities((r.translatedText ?? "").trim());
      const same = !tr || tr === trimmed || Boolean(r.detectedLanguage?.startsWith(target));
      this.entries.set((e) => ({ ...e, [key]: { language: target, text: same ? null : tr, source: r.detectedLanguage } }));
      this.save();
    } catch { /* shown as sent */ }
  }

  /** One-off translation. */
  async translateText(text: string, target: string, source?: string | null) {
    return (await this.backend.translate(text, source ?? null, target)).translatedText;
  }

  private save() {
    let e = this.entries.get();
    const keys = Object.keys(e);
    if (keys.length > MAX) {
      e = { ...e };
      for (const k of keys.slice(0, keys.length - MAX)) delete e[k];
      this.entries.set(e);
    }
    void this.kv.setItem(CACHE_KEY, JSON.stringify(e));
  }
}

/** Google Translate returns HTML entities for ' & etc. even with format=text in some cases. */
export function decodeEntities(s: string): string {
  return s.replace(/&#(\d+);/g, (_, n) => String.fromCharCode(Number(n)))
    .replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&amp;/g, "&");
}
