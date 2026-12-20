// Calls the existing Supabase Edge Functions with the signed-in user's JWT, exactly like the
// iPhone app's BackendClient.swift. No third-party keys ever reach the browser.
import type { SupabaseClient } from "@supabase/supabase-js";

export class BackendError extends Error {
  constructor(message: string, readonly status?: number) { super(message); }
}

export interface IceServersResponse { iceServers: RTCIceServer[]; ttl: number }
export interface VoiceSlot { id: string; gender: "male" | "female"; voice: string; pitch: number; rate: number }

export class Backend {
  constructor(private supabase: SupabaseClient) {}

  async call<T>(fn: string, body: unknown = {}): Promise<T> {
    const { data: s } = await this.supabase.auth.getSession();
    if (!s.session) throw new BackendError("Please sign in again.", 401);
    const { data, error } = await this.supabase.functions.invoke(fn, { body: body as Record<string, unknown> });
    if (error) {
      const status = (error as { context?: { status?: number } }).context?.status;
      throw new BackendError(`The server returned an error${status ? ` (${status})` : ""}.`, status);
    }
    return data as T;
  }

  translate(text: string, source: string | null, target: string, provider?: "google" | "openai") {
    return this.call<{ translatedText: string; detectedLanguage: string | null }>("translate", {
      text, source: source ?? undefined, target, provider,
    });
  }

  detectLanguage(text: string) {
    return this.call<{ language: string | null; confidence: number }>("detect-language", { text });
  }

  /** MP3 bytes of `text` spoken in `language` with voice slot `voiceId` ("female-3"). */
  async speak(text: string, voiceId: string, language: string): Promise<Blob> {
    const r = await this.call<{ audio: string }>("speak", { action: "speak", voice_id: voiceId, text, language });
    if (!r.audio) throw new BackendError("No audio returned.");
    const bin = atob(r.audio);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return new Blob([bytes], { type: "audio/mpeg" });
  }

  voices(language: string) {
    return this.call<{ language: string; voices: VoiceSlot[] }>("speak", { action: "voices", language });
  }

  turnCredentials() {
    return this.call<IceServersResponse>("turn-credentials", {});
  }

  sendMessagePush(messageId: string) {
    return this.call<{ sent?: boolean }>("send-message-push", { message_id: messageId });
  }

  /** Rings the callee's iPhone even if Let Talk is closed (PushKit). Best effort. */
  sendVoipPush(calleeId: string, callerName: string, callId: string, video: boolean) {
    return this.call<{ sent?: boolean }>("send-voip-push", { callee_id: calleeId, caller_name: callerName, call_id: callId, video });
  }

  matchContacts(hashes: string[]) {
    return this.call<{ matches: { hash: string; user_id: string; name: string | null }[] }>("match-contacts", { hashes });
  }

  deleteAccount() {
    return this.call<{ deleted?: boolean }>("delete-account", {});
  }
}
