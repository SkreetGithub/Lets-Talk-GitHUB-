// The settings the iPhone app and the desktop app share (profiles.settings, a JSON column).
//
// The iPhone reads this column with a strict decoder: if ANY field is missing it ignores the whole
// thing. So we always write a COMPLETE object, starting from what is already stored, and only
// change the fields the person touched here. Fields this app doesn't use are kept as they are.
import type { SupabaseClient } from "@supabase/supabase-js";
import { Store } from "./util";

export interface SharedSettings {
  notifications: { messages: boolean; calls: boolean };
  privacy: { showOnlineStatus: boolean; allowCalls: boolean };
}

type Json = Record<string, unknown>;

/** Same fields and defaults as AppSettings in SettingsManager.swift. */
export const iphoneDefaults = (language: string): Json => ({
  theme: "system", language, sourceLanguage: "auto", targetLanguage: "es",
  notifications: { messages: true, calls: true, translations: true, push: true },
  privacy: { showOnlineStatus: true, allowCalls: true, allowMessages: true, shareLocation: false },
  audio: { volume: 0.8, ringtone: "default", vibration: true, speakerMode: false },
  video: { quality: "high", autoStart: false, mirrorFrontCamera: true },
  translation: { autoTranslate: true, provider: "openAI", voiceEnabled: true, confidence: 0.8 },
  chatBubbles: { sentColor: "blue", receivedColor: "green", cornerRadius: 16, fontSize: 16 },
  callInterface: { background: "dark", buttonColor: "blue", textColor: "white", showWaveform: true },
});

const isObject = (v: unknown): v is Json => Boolean(v) && typeof v === "object" && !Array.isArray(v);

/** `base` with every value in `over` laid on top, one level of nesting at a time. */
export function deepMerge(base: Json, over: Json): Json {
  const out: Json = { ...base };
  for (const [k, v] of Object.entries(over)) {
    if (v === undefined) continue;
    out[k] = isObject(v) && isObject(out[k]) ? deepMerge(out[k] as Json, v) : v;
  }
  return out;
}

const DEFAULTS: SharedSettings = {
  notifications: { messages: true, calls: true },
  privacy: { showOnlineStatus: true, allowCalls: true },
};

function pick(raw: unknown): SharedSettings {
  const j = isObject(raw) ? raw : {};
  const n = isObject(j.notifications) ? j.notifications : {};
  const p = isObject(j.privacy) ? j.privacy : {};
  const on = (v: unknown) => v !== false; // missing = on, like the iPhone and the push functions
  return {
    notifications: { messages: on(n.messages), calls: on(n.calls) },
    privacy: { showOnlineStatus: on(p.showOnlineStatus), allowCalls: on(p.allowCalls) },
  };
}

export class SettingsService {
  readonly state = new Store<SharedSettings>(DEFAULTS);
  /** False until the saved settings were read once. Until then nobody is shown as online. */
  loaded = false;

  constructor(private supabase: SupabaseClient, private me: () => string | null, private language: () => string) {}

  reset() { this.loaded = false; this.state.set(DEFAULTS); }

  async load(): Promise<void> {
    const id = this.me();
    if (!id) return;
    const { data, error } = await this.supabase.from("profiles").select("settings").eq("id", id).limit(1);
    if (error) throw error;
    if (this.me() !== id) return;
    this.loaded = true;
    this.state.set(pick(data?.[0]?.settings));
  }

  /** Changes shared settings for this account, on every device. */
  async update(patch: { notifications?: Partial<SharedSettings["notifications"]>; privacy?: Partial<SharedSettings["privacy"]> }): Promise<void> {
    const id = this.me();
    if (!id) throw new Error("Please sign in again.");
    const { data, error } = await this.supabase.from("profiles").select("settings").eq("id", id).limit(1);
    if (error) throw error;
    const stored = isObject(data?.[0]?.settings) ? (data![0].settings as Json) : {};
    const next = deepMerge(deepMerge(iphoneDefaults(this.language()), stored), patch as Json);
    next.lastUpdated = new Date().toISOString().replace(/\.\d{3}Z$/, "Z");
    const res = await this.supabase.from("profiles").update({ settings: next }).eq("id", id);
    if (res.error) throw res.error;
    this.loaded = true;
    this.state.set(pick(next));
  }
}
