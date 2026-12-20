// Sign in / sign up / profile, following AuthManager.swift.
//
// Session state flows:  loading -> signedOut | needsNumber | ready
// "needsNumber" = signed in, but no Let Talk number picked yet (profile.phone empty), the same
// gate the iPhone app uses before the main tabs.
import type { SupabaseClient, User as AuthUser } from "@supabase/supabase-js";
import type { CoreConfig } from "./platform";
import type { Profile } from "./types";
import { Store, digits } from "./util";
import type { Backend } from "./backend";
import areaCodes from "./areaCodes.json";
import { normalizePlan } from "./plans";

export type SessionState =
  | { status: "loading" }
  | { status: "signedOut" }
  | { status: "needsNumber"; profile: Profile }
  | { status: "ready"; profile: Profile };

type ProfileRow = Record<string, unknown> & { id: string };

export const mapProfile = (r: ProfileRow): Profile => ({
  id: String(r.id).toLowerCase(),
  email: (r.email as string) ?? "",
  name: (r.name as string) || "User",
  phone: (r.phone as string) ?? "",
  photoUrl: (r.photo_url as string) ?? null,
  gender: (r.gender as Profile["gender"]) ?? null,
  voiceId: (r.voice_id as string) ?? null,
  language: (r.language as string) ?? null,
  plan: normalizePlan(r.plan),
  isOnline: Boolean(r.is_online),
  lastSeen: (r.last_seen as string) ?? null,
});

/** Voice others hear for this user (voice_id, else the default slot for their gender). */
export const effectiveVoiceId = (p: Pick<Profile, "voiceId" | "gender"> | null | undefined): string | null =>
  p?.voiceId ?? (p?.gender ? `${p.gender}-1` : null);

export const STATE_AREA_CODES: Record<string, string[]> = areaCodes;

/** Friendly text for the server's number rules (supabase_migration_v9_number_rules.sql). */
export function numberErrorMessage(err: unknown): { text: string; taken: boolean } {
  const s = String((err as { message?: string })?.message ?? err) + JSON.stringify(err ?? {});
  if (/23505|profiles_number_unique|duplicate key/.test(s)) return { text: "Someone just took that number. Here are new ones to pick from.", taken: true };
  const m = s.match(/NUMBER_CHANGE_LIMIT:(\d{4}-\d{2}-\d{2})/);
  if (m) return { text: `You can change your number once a year. Your next change is available on ${m[1]}.`, taken: false };
  if (/NUMBER_CHANGE_LIMIT/.test(s)) return { text: "You can change your number once a year.", taken: false };
  return { text: "Couldn't save your number. Please try again.", taken: false };
}

export class AuthService {
  readonly session = new Store<SessionState>({ status: "loading" });
  /** True after the user opened a password-reset link: the UI should ask for a new password. */
  readonly passwordRecovery = new Store<boolean>(false);

  constructor(private supabase: SupabaseClient, private backend: Backend, private config: CoreConfig) {
    supabase.auth.onAuthStateChange((event, session) => {
      // Run outside the callback (supabase-js warns against awaiting inside it).
      setTimeout(() => {
        if (event === "PASSWORD_RECOVERY") this.passwordRecovery.set(true);
        if (!session) this.session.set({ status: "signedOut" });
        else if (event === "SIGNED_IN" || event === "INITIAL_SESSION" || event === "USER_UPDATED") void this.loadProfile(session.user);
      }, 0);
    });
  }

  get userId(): string | null {
    const s = this.session.get();
    return s.status === "ready" || s.status === "needsNumber" ? s.profile.id : null;
  }

  get profile(): Profile | null {
    const s = this.session.get();
    return s.status === "ready" || s.status === "needsNumber" ? s.profile : null;
  }

  // MARK: sign in / up

  async signIn(email: string, password: string) {
    const { error } = await this.supabase.auth.signInWithPassword({ email: email.trim(), password });
    if (error) throw error;
  }

  /** Returns true when signed in now, false when Supabase wants the email confirmed first. */
  async signUp(email: string, password: string, name: string, gender: "male" | "female" | null): Promise<boolean> {
    const data: Record<string, string> = { name: name.trim(), phone: "" };
    if (gender) data.gender = gender;
    const { data: res, error } = await this.supabase.auth.signUp({
      email: email.trim(), password, options: { data, emailRedirectTo: this.config.authRedirectUrl },
    });
    if (error) throw error;
    return Boolean(res.session);
  }

  async signInWithGoogle() {
    const external = Boolean(this.config.openAuthUrl);
    const { data, error } = await this.supabase.auth.signInWithOAuth({
      provider: "google",
      options: { redirectTo: this.config.authRedirectUrl, queryParams: { prompt: "select_account" }, skipBrowserRedirect: external },
    });
    if (error) throw error;
    if (external && data.url) await this.config.openAuthUrl!(data.url);
  }

  /**
   * ENTERPRISE SEAM: company single sign-on (Okta etc. via Supabase SAML SSO).
   * Works once the company's IdP is registered with `supabase sso add` (Supabase Pro plan).
   * Not shown in the consumer UI.
   */
  async signInWithSSO(opts: { domain?: string; providerId?: string } = {}) {
    const domain = opts.domain ?? this.config.enterprise?.ssoDomain;
    const providerId = opts.providerId ?? this.config.enterprise?.ssoProviderId;
    const params = providerId
      ? { providerId, options: { redirectTo: this.config.authRedirectUrl } }
      : { domain: domain ?? "", options: { redirectTo: this.config.authRedirectUrl } };
    const { data, error } = await this.supabase.auth.signInWithSSO(params);
    if (error) throw error;
    if (data?.url) {
      if (this.config.openAuthUrl) await this.config.openAuthUrl(data.url);
      else globalThis.location.assign(data.url);
    }
  }

  async resetPassword(email: string) {
    const { error } = await this.supabase.auth.resetPasswordForEmail(email.trim(), { redirectTo: this.config.authRedirectUrl });
    if (error) throw error;
  }

  async setNewPassword(password: string) {
    const { error } = await this.supabase.auth.updateUser({ password });
    if (error) throw error;
    this.passwordRecovery.set(false);
  }

  async signOut() {
    await this.supabase.auth.signOut();
    this.session.set({ status: "signedOut" });
  }

  // MARK: profile

  async refresh() {
    const { data } = await this.supabase.auth.getUser();
    if (data.user) await this.loadProfile(data.user);
  }

  /**
   * Loads my profile; creates it (insert-only, never overwriting) when the row doesn't exist yet,
   * from the auth metadata (name / full_name from Google). Same rules as AuthManager.fetchUserProfile.
   */
  private async loadProfile(user: AuthUser) {
    const id = user.id.toLowerCase();
    const { data, error } = await this.supabase.from("profiles").select("*").eq("id", id).limit(1);
    if (error) {
      // Transient: keep the user signed in with a minimal profile rather than bouncing to sign-in.
      const prev = this.profile;
      const p = prev ?? mapProfile({ id, email: user.email ?? "", name: "User", phone: "" });
      this.session.set(p.phone ? { status: "ready", profile: p } : { status: "needsNumber", profile: p });
      return;
    }
    let row = data?.[0] as ProfileRow | undefined;
    if (!row) {
      const meta = (user.user_metadata ?? {}) as Record<string, string>;
      const gender = meta.gender === "male" || meta.gender === "female" ? meta.gender : null;
      const newRow: ProfileRow = {
        id, email: user.email ?? "", name: meta.name || meta.full_name || "User", phone: meta.phone ?? "",
        created_at: new Date().toISOString(), last_seen: new Date().toISOString(), is_online: true,
        ...(gender ? { gender, voice_id: `${gender}-1` } : {}),
      };
      await this.supabase.from("profiles").upsert(newRow, { onConflict: "id", ignoreDuplicates: true });
      row = newRow;
    }
    const profile = mapProfile(row);
    this.session.set(profile.phone ? { status: "ready", profile } : { status: "needsNumber", profile });
  }

  private patchLocal(patch: Partial<Profile>) {
    const p = this.profile;
    if (!p) return;
    const profile = { ...p, ...patch };
    this.session.set(profile.phone ? { status: "ready", profile } : { status: "needsNumber", profile });
  }

  async updateProfile(fields: { name?: string }) {
    const id = this.userId;
    if (!id) throw new Error("Please sign in again.");
    const { error } = await this.supabase.from("profiles").update(fields).eq("id", id);
    if (error) throw error;
    this.patchLocal(fields);
  }

  /** Saves the translation voice others hear for me ("male-1" … "female-8"). */
  async setVoice(voiceId: string) {
    const id = this.userId;
    if (!id) throw new Error("Please sign in again.");
    const gender = voiceId.startsWith("female") ? "female" : "male";
    const { error } = await this.supabase.from("profiles").update({ gender, voice_id: voiceId }).eq("id", id);
    if (error) throw error;
    this.patchLocal({ gender, voiceId });
  }

  /** profiles.language: used to translate push notifications into my language. */
  async syncLanguage(code: string) {
    const id = this.userId;
    if (!id || this.profile?.language === code) return;
    await this.supabase.from("profiles").update({ language: code }).eq("id", id);
    this.patchLocal({ language: code });
  }

  async setOnline(isOnline: boolean) {
    const id = this.userId;
    if (!id) return;
    await this.supabase.from("profiles").update({ is_online: isOnline, last_seen: new Date().toISOString() }).eq("id", id);
  }

  /** Uploads a square JPEG to the private profile-photos bucket and saves the reference. */
  async setProfilePhoto(jpeg: Blob) {
    const id = this.userId;
    if (!id) throw new Error("Please sign in again.");
    const path = `${id}/${Math.floor(Date.now() / 1000)}.jpg`;
    const up = await this.supabase.storage.from("profile-photos").upload(path, jpeg, { contentType: "image/jpeg", upsert: false });
    if (up.error) throw up.error;
    const reference = `lettalk-media://profile-photos/${path}`;
    const { error } = await this.supabase.from("profiles").update({ photo_url: reference }).eq("id", id);
    if (error) throw error;
    this.patchLocal({ photoUrl: reference });
    // Remove older photos (best effort).
    const list = await this.supabase.storage.from("profile-photos").list(id);
    const old = (list.data ?? []).map((f) => `${id}/${f.name}`).filter((p) => p !== path);
    if (old.length) await this.supabase.storage.from("profile-photos").remove(old);
  }

  // MARK: Let Talk number

  /** Five free numbers in this area code, formatted "(AAA) EEE-LLLL" like the iPhone picker. */
  async numberOptions(areaCode: string): Promise<string[]> {
    const set = new Set<string>();
    while (set.size < 8) {
      const exchange = String(2 + Math.floor(Math.random() * 8)) + String(Math.floor(Math.random() * 100)).padStart(2, "0");
      const line = String(Math.floor(Math.random() * 10000)).padStart(4, "0");
      set.add(`(${areaCode}) ${exchange}-${line}`);
    }
    const candidates = [...set];
    const { data, error } = await this.supabase.rpc("numbers_available", { candidates });
    const free = error ? candidates : (data as string[]);
    return candidates.filter((c) => free.includes(c)).slice(0, 5).sort();
  }

  /** Saves my Let Talk number (first pick, or a change: the server allows one change a year). */
  async setNumber(number: string) {
    const id = this.userId;
    if (!id) throw new Error("Please sign in again.");
    if (digits(number).length < 10) throw new Error("Pick a full number.");
    const { error } = await this.supabase.from("profiles").update({ phone: number }).eq("id", id);
    if (error) throw error;
    this.patchLocal({ phone: number });
  }

  /** Server-side deletion (Edge Function delete-account): data, storage and the auth user. */
  async deleteAccount() {
    await this.backend.deleteAccount();
    await this.signOut();
  }
}
