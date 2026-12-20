// Let Talk core: all app logic, no UI framework. The PWA, the future Chrome extension side
// panel and the enterprise (SSO) build all create one of these and render on top of it.
import { createClient, type SupabaseClient } from "@supabase/supabase-js";
import { AuthService, effectiveVoiceId } from "./auth";
import { Backend } from "./backend";
import { DataService } from "./data";
import { MessageTranslator } from "./translation";
import { SignalingService } from "./calls/signaling";
import { CallEngine } from "./calls/callEngine";
import { LiveTranslationSession, type SpeechToText } from "./calls/liveTranslation";
import { detectBrowserLanguage } from "./languages";
import type { CoreConfig } from "./platform";
import { Store } from "./util";
import { hasFeature, type Feature, type PlanId } from "./plans";

export * from "./types";
export * from "./platform";
export * from "./languages";
export { effectiveVoiceId, STATE_AREA_CODES, numberErrorMessage } from "./auth";
export type { SessionState } from "./auth";
export type { CallState, CallStatus } from "./calls/callEngine";
export type { LiveTranslationState, SpeechToText } from "./calls/liveTranslation";
export { NotOnLetTalkError } from "./data";
export { Store } from "./util";
export * from "./plans";

export interface Preferences {
  /** App + translation language ("Settings › Language"). Drives UI strings, RTL and translation target. */
  language: string;
  autoTranslate: boolean;
  translateCalls: boolean;
  speakTranslations: boolean;
}

const PREFS_KEY = "lettalk.prefs.v1";

export class LetTalkCore {
  readonly supabase: SupabaseClient;
  readonly backend: Backend;
  readonly auth: AuthService;
  readonly data: DataService;
  readonly translator: MessageTranslator;
  readonly signaling: SignalingService;
  readonly calls: CallEngine;
  readonly live: LiveTranslationSession;
  readonly prefs: Store<Preferences>;

  constructor(readonly config: CoreConfig, opts: { speechToText?: SpeechToText } = {}) {
    this.supabase = createClient(config.supabaseUrl, config.supabaseAnonKey, {
      auth: { storage: config.storage, persistSession: true, autoRefreshToken: true, detectSessionInUrl: true, flowType: "pkce", storageKey: "lettalk-auth" },
    });
    this.backend = new Backend(this.supabase);
    this.auth = new AuthService(this.supabase, this.backend, config);
    this.data = new DataService(this.supabase, this.auth, this.backend);
    this.translator = new MessageTranslator(this.backend, config.storage);
    this.signaling = new SignalingService(this.supabase, () => this.auth.userId);
    this.calls = new CallEngine(this.signaling, this.backend, () => this.auth.profile?.name ?? "Let Talk");
    this.live = new LiveTranslationSession(this.calls, this.backend, () => effectiveVoiceId(this.auth.profile), opts.speechToText);
    this.prefs = new Store<Preferences>({ language: detectBrowserLanguage(), autoTranslate: true, translateCalls: true, speakTranslations: true });

    // Ring for incoming calls whenever someone is signed in with a number.
    this.auth.session.subscribe(() => {
      const s = this.auth.session.get();
      if (s.status === "ready") {
        this.calls.listenForIncoming();
        void this.auth.syncLanguage(this.prefs.get().language);
        void this.data.refreshBlocks().catch(() => {});
      } else this.calls.stopListening();
    });
    // Start live translation when a call connects (if enabled and consented).
    this.calls.state.subscribe(() => {
      const st = this.calls.state.get().status;
      const p = this.prefs.get();
      if (st === "connected" && p.translateCalls && this.translator.consent.get() && !this.live.state.get().active) {
        this.live.setMyLanguage(p.language);
        this.live.setSpeakAloud(p.speakTranslations);
        this.live.start();
      }
    });
  }

  async init() {
    try {
      const raw = await this.config.storage.getItem(PREFS_KEY);
      if (raw) this.prefs.set((p) => ({ ...p, ...JSON.parse(raw) }));
    } catch { /* defaults */ }
    await this.translator.load();
  }

  async setPrefs(patch: Partial<Preferences>) {
    this.prefs.set((p) => ({ ...p, ...patch }));
    await this.config.storage.setItem(PREFS_KEY, JSON.stringify(this.prefs.get()));
    if (patch.language) {
      void this.auth.syncLanguage(patch.language);
      this.live.setMyLanguage(patch.language);
    }
    if (patch.speakTranslations !== undefined) this.live.setSpeakAloud(patch.speakTranslations);
  }

  /** The signed-in user's plan ("free" until profiles.plan exists and is set by billing). */
  get plan(): PlanId { return this.auth.profile?.plan ?? "free"; }

  /** True when the plan includes `feature`. */
  can(feature: Feature): boolean { return hasFeature(this.plan, feature); }

  /** Business mode = the enterprise build (company SSO). It is part of the Business plan. */
  get businessMode(): boolean { return Boolean(this.config.enterprise?.ssoOnly || this.config.enterprise?.ssoDomain || this.config.enterprise?.ssoProviderId); }

  /** What the UI must lock right now, or null. Desktop needs Pro; business mode needs Business. */
  lockedFeature(): Feature | null {
    if (!this.config.plans?.enforce) return null;
    if (this.businessMode && !this.can("sso")) return "sso";
    if (!this.can("desktop")) return "desktop";
    return null;
  }

  /** Mute the call AND live translation together (iOS behaviour). */
  setMuted(muted: boolean) {
    this.calls.setMuted(muted);
    this.live.setMuted(muted);
  }
}

export function createLetTalkCore(config: CoreConfig, opts?: { speechToText?: SpeechToText }) {
  return new LetTalkCore(config, opts);
}
