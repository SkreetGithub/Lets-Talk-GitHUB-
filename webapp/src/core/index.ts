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
import { detectBrowserLanguage, languageByCode } from "./languages";
import { SupabaseGroupSignaling } from "./calls/groupSignaling";
import { GroupCallEngine } from "./calls/groupEngine";
import { GroupTranslation } from "./calls/groupTranslation";
import { WebSpeechToText } from "./calls/liveTranslation";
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
export type { GroupState, GroupPeerView, GroupStatus } from "./calls/groupEngine";
export { GROUP_MAX } from "./calls/groupEngine";
export type { GroupTranslationState, GroupLine } from "./calls/groupTranslation";
export type { GroupMember } from "./calls/groupSignaling";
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
  readonly groupSignaling: SupabaseGroupSignaling;
  readonly group: GroupCallEngine;
  readonly groupLive: GroupTranslation;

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

    // Group calls (spec: docs/GROUP_CALLS_SPEC.md). Separate engine; the 1-on-1 engine only learns
    // that it shouldn't ring while a group call is on.
    this.groupSignaling = new SupabaseGroupSignaling(this.supabase, () => this.auth.userId, config.storage);
    this.group = new GroupCallEngine({
      signaling: this.groupSignaling,
      me: () => this.auth.userId,
      myLanguage: () => this.prefs.get().language,
      iceServers: () => this.calls.getIceServers(),
      otherCallBusy: () => this.calls.busy,
    });
    this.calls.externalBusy = () => this.group.busy;
    this.groupLive = new GroupTranslation(this.group, this.backend, opts.speechToText ?? new WebSpeechToText(), {
      language: () => this.prefs.get().language,
      locale: () => languageByCode(this.prefs.get().language)?.locale ?? "en-US",
      voice: () => effectiveVoiceId(this.auth.profile),
      name: () => this.auth.profile?.name ?? "",
    });
    // Spec §6: the 1-on-1 peer added someone; join the group call without ringing.
    this.calls.events.on("data", (text) => {
      if (!this.groupCallsEnabled) return;
      try {
        const p = JSON.parse(text);
        if (p?.type === "group" && typeof p.call_id === "string" && !this.group.busy) {
          this.pendingUpgradePeer = this.calls.state.get().otherUserId;
          void this.group.joinExisting(p.call_id, this.calls.state.get().cameraOn);
        }
      } catch { /* not ours */ }
    });
    // When the group link to my 1-on-1 partner connects, end the 1-on-1 call (both sides do this).
    this.group.events.on("peerConnected", (peer) => {
      if (peer && peer === this.pendingUpgradePeer && this.calls.busy) { this.pendingUpgradePeer = null; void this.calls.hangUp(); }
    });
    this.group.state.subscribe(() => {
      const g = this.group.state.get();
      const p = this.prefs.get();
      if (g.status === "active" && p.translateCalls && this.translator.consent.get() && !this.groupLive.state.get().active) {
        this.groupLive.setSpeakAloud(p.speakTranslations);
        this.groupLive.start();
      }
    });

    // Ring for incoming calls whenever someone is signed in with a number.
    this.auth.session.subscribe(() => {
      const s = this.auth.session.get();
      if (s.status === "ready") {
        this.calls.listenForIncoming();
        if (this.groupCallsEnabled) {
          this.group.listenForInvites();
          void this.groupSignaling.registerDevice("web-0.2.0").catch(() => {});
        }
        void this.auth.syncLanguage(this.prefs.get().language);
        void this.data.refreshBlocks().catch(() => {});
      } else { this.calls.stopListening(); this.group.stopListening(); }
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
    if (patch.speakTranslations !== undefined) { this.live.setSpeakAloud(patch.speakTranslations); this.groupLive.setSpeakAloud(patch.speakTranslations); }
    if (patch.language) this.groupLive.languageChanged();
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

  private pendingUpgradePeer: string | null = null;

  get groupCallsEnabled(): boolean { return Boolean(this.config.groupCalls); }

  /** Which of these users have a group-capable app (spec §6 gate for "Add person"). */
  groupSupported(userIds: string[]) { return this.groupSignaling.supported(userIds); }

  /**
   * "Add person" during a 1-on-1 call (spec §6): new group call with both of us + the new person;
   * tell my partner over the 1-on-1 channel; the 1-on-1 ends once our group link connects.
   * If my partner hasn't joined in 15 s, keep the 1-on-1 and leave the group call.
   */
  async addPersonToCall(userId: string): Promise<void> {
    const c = this.calls.state.get();
    if (!c.call || !c.otherUserId || c.status !== "connected") throw new Error("Add people once the call is connected.");
    const ok = await this.groupSupported([c.otherUserId, userId]);
    for (const id of [c.otherUserId, userId]) {
      if (!ok.includes(id.toLowerCase())) {
        const p = await this.data.profile(id);
        throw new Error(`${p?.name ?? "This person"} needs the latest Let Talk to join group calls.`);
      }
    }
    const partner = c.otherUserId;
    const callId = await this.group.start([partner, userId], c.cameraOn, c.call.id);
    this.pendingUpgradePeer = partner;
    this.calls.sendData(JSON.stringify({ type: "group", call_id: callId }));
    setTimeout(() => {
      const joined = this.group.state.get().members.some((m) => m.userId === partner && m.state === "joined");
      if (!joined && this.pendingUpgradePeer === partner) { this.pendingUpgradePeer = null; void this.group.leave(); }
    }, 15_000);
  }

  /** Mute the call AND live translation together (iOS behaviour). */
  setMuted(muted: boolean) {
    this.calls.setMuted(muted);
    this.live.setMuted(muted);
  }

  setGroupMuted(muted: boolean) {
    this.group.setMuted(muted);
    this.groupLive.setMuted(muted);
  }
}

export function createLetTalkCore(config: CoreConfig, opts?: { speechToText?: SpeechToText }) {
  return new LetTalkCore(config, opts);
}
