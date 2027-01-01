// Group-call signaling (docs/GROUP_CALLS_SPEC.md on feat/group-calls-spec).
// New tables only: group_calls, group_call_participants, group_call_signals, group_call_devices.
// Nothing here reads or writes the 1-on-1 `calls` / `call_signals` tables.
import type { SupabaseClient } from "@supabase/supabase-js";
import type { KeyValueStore } from "../platform";
import type { Unsubscribe } from "../types";
import { poll, uuid } from "../util";

const pause = (ms: number) => new Promise((r) => setTimeout(r, ms));

export type GroupMemberState = "invited" | "ringing" | "joined" | "declined" | "left" | "missed";
export type GroupSignalType = "offer" | "answer" | "iceCandidate" | "bye";

export interface GroupMember {
  userId: string;
  state: GroupMemberState;
  language: string | null;
  invitedAt: string;
  joinedAt: string | null;
}

export interface GroupRoster {
  callId: string;
  hostId: string;
  kind: "audio" | "video";
  endedAt: string | null;
  members: GroupMember[];
}

export interface GroupSignal {
  id: string;
  callId: string;
  fromId: string;
  toId: string;
  type: GroupSignalType;
  sdp: string | null;
  candidate: string | null;
  sdpMLineIndex: number | null;
  sdpMid: string | null;
}

/** What the group engine needs. Supabase in the app; an in-memory fake in dev/loopback. */
export interface GroupSignalingApi {
  createCall(invitees: string[], kind: "audio" | "video", fromCallId: string | null, language: string): Promise<string>;
  invite(callId: string, userId: string): Promise<void>;
  setState(callId: string, state: Exclude<GroupMemberState, "invited">, language?: string): Promise<"active" | "ended">;
  supported(userIds: string[]): Promise<string[]>;
  roster(callId: string): Promise<GroupRoster | null>;
  watchIncoming(onInvite: (roster: GroupRoster) => void): Unsubscribe;
  watchRoster(callId: string, onRoster: (r: GroupRoster) => void): Unsubscribe;
  send(s: Omit<GroupSignal, "id" | "fromId">): Promise<void>;
  watchSignals(callId: string, onSignal: (s: GroupSignal) => void): Unsubscribe;
  /** Best-effort ring of invitees whose apps are closed (needs the send-group-call-push function). */
  ring(callId: string): Promise<void>;
}

type Row = Record<string, unknown>;
const INVITE_MAX_AGE_MS = 45_000;
/** Each look at the messages goes back a little further than the last one seen: two can be saved in a different order. Server times. */
const SIGNAL_OVERLAP_MS = 10_000;
const SIGNALS_AT_ONCE = 500;
const DEVICE_KEY = "lettalk.deviceId.v1";

const mapMember = (r: Row): GroupMember => ({
  userId: String(r.user_id).toLowerCase(), state: r.state as GroupMemberState, language: (r.language as string) ?? null,
  invitedAt: String(r.invited_at), joinedAt: (r.joined_at as string) ?? null,
});

export class SupabaseGroupSignaling implements GroupSignalingApi {
  private announced = new Set<string>();
  /** Messages from the last time I was in a call, by call id: must not be replayed when I'm added back. */
  private old = new Map<string, { ids: string[]; last: string | null }>();
  private token: string | null = null;
  private serverJudgesInvites = true;
  constructor(private supabase: SupabaseClient, private me: () => string | null, private kv: KeyValueStore, private server?: { url: string; anonKey: string }) {
    supabase.auth.onAuthStateChange((_e, session) => { this.token = session?.access_token ?? null; });
  }

  /** The window is closing: say so in one last request that outlives the page. */
  leaveNow(callId: string) {
    if (!this.server || !this.token) return;
    void fetch(`${this.server.url}/rest/v1/rpc/set_group_call_state`, {
      method: "POST", keepalive: true, body: JSON.stringify({ p_call_id: callId, p_state: "left", p_language: null }),
      headers: { apikey: this.server.anonKey, authorization: `Bearer ${this.token}`, "content-type": "application/json" },
    }).catch(() => {});
  }

  /** Marks this install as group-capable (spec §1). Web has no push token. */
  async registerDevice(appVersion: string) {
    const me = this.me();
    if (!me) return;
    // One id per person on this computer: the row belongs to whoever made it, so the next person needs their own.
    const key = `${DEVICE_KEY}.${me}`;
    let id = await this.kv.getItem(key);
    if (!id) { id = uuid(); await this.kv.setItem(key, id); }
    await this.supabase.from("group_call_devices").upsert({ device_id: id, user_id: me, platform: "web", app_version: appVersion, updated_at: new Date().toISOString() });
  }

  /** Signing out here: stop group calls from being offered to this computer. */
  async unregisterDevice() {
    const me = this.me(), id = me && (await this.kv.getItem(`${DEVICE_KEY}.${me}`));
    if (id) await this.supabase.from("group_call_devices").delete().eq("device_id", id);
  }

  async createCall(invitees: string[], kind: "audio" | "video", fromCallId: string | null, language: string) {
    const { data, error } = await this.supabase.rpc("create_group_call", { p_invitees: invitees, p_kind: kind, p_from_call_id: fromCallId, p_language: language });
    if (error) throw error;
    return String(data);
  }

  async invite(callId: string, userId: string) {
    const { error } = await this.supabase.rpc("invite_to_group_call", { p_call_id: callId, p_user_id: userId });
    if (error) throw error;
  }

  async setState(callId: string, state: Exclude<GroupMemberState, "invited">, language?: string) {
    if (state === "joined") {
      this.old.set(callId, await this.oldSignals(callId));
    }
    const { data, error } = await this.supabase.rpc("set_group_call_state", { p_call_id: callId, p_state: state, p_language: language ?? null });
    if (error) throw error;
    return data === "ended" ? "ended" : "active";
  }

  /** What was said before I came in. Without this list old offers would run again, so a dropped request is asked again. */
  private async oldSignals(callId: string) {
    for (let i = 0; ; i++) {
      const { data, error } = await this.supabase.from("group_call_signals").select("id, created_at").eq("call_id", callId).eq("to_id", this.me()).order("created_at", { ascending: false }).limit(SIGNALS_AT_ONCE);
      if (!error) return { ids: (data ?? []).map((r) => String(r.id)), last: data?.[0] ? String(data[0].created_at) : null };
      if (i === 2) throw error;
      await pause(400 * (i + 1));
    }
  }

  async supported(userIds: string[]) {
    const { data, error } = await this.supabase.rpc("group_calls_supported", { p_user_ids: userIds });
    if (error) return [];
    return ((data as string[]) ?? []).map((x) => x.toLowerCase());
  }

  async roster(callId: string): Promise<GroupRoster | null> {
    const [{ data: call }, { data: members }] = await Promise.all([
      this.supabase.from("group_calls").select("*").eq("id", callId).limit(1),
      this.supabase.from("group_call_participants").select("*").eq("call_id", callId),
    ]);
    const c = call?.[0] as Row | undefined;
    if (!c) return null;
    return { callId, hostId: String(c.host_id).toLowerCase(), kind: (c.kind as "audio" | "video") ?? "video", endedAt: (c.ended_at as string) ?? null, members: (members ?? []).map(mapMember) };
  }

  /** My invites that still ring. The server decides what is too old, because this computer's clock may be wrong. */
  private async freshInvites(me: string): Promise<{ call_id: string; invited_at: string }[]> {
    if (this.serverJudgesInvites) {
      const { data, error } = await this.supabase.rpc("my_group_call_invites");
      if (!error) return data ?? [];
      if (error.code !== "PGRST202") return []; // no internet for a moment: the next round asks again
      this.serverJudgesInvites = false;         // server file 09g isn't there: go by this computer's clock
    }
    const cutoff = new Date(Date.now() - INVITE_MAX_AGE_MS).toISOString();
    const { data } = await this.supabase.from("group_call_participants").select("call_id, invited_at")
      .eq("user_id", me).eq("state", "invited").gte("invited_at", cutoff).limit(5);
    return data ?? [];
  }

  watchIncoming(onInvite: (r: GroupRoster) => void): Unsubscribe {
    return poll(1500, async () => {
      const me = this.me();
      if (!me) return;
      for (const r of await this.freshInvites(me)) {
        const id = String(r.call_id);
        const invite = id + r.invited_at; // being added back to the same call is a new invite
        if (this.announced.has(invite)) continue;
        this.announced.add(invite);
        const roster = await this.roster(id);
        if (roster && !roster.endedAt) onInvite(roster);
      }
    });
  }

  watchRoster(callId: string, onRoster: (r: GroupRoster) => void): Unsubscribe {
    return poll(1500, async () => { const r = await this.roster(callId); if (r) onRoster(r); });
  }

  /** A dropped request must not cost the connection: up to 3 tries. */
  async send(s: Omit<GroupSignal, "id" | "fromId">) {
    const me = this.me();
    const row = {
      id: uuid().toUpperCase(), call_id: s.callId, from_id: me, to_id: s.toId, type: s.type, sdp: s.sdp,
      candidate: s.candidate, sdp_mline_index: s.sdpMLineIndex, sdp_mid: s.sdpMid, // no created_at: the server writes its own time, this computer's clock may be wrong
    };
    for (let i = 0; ; i++) {
      const { error, status } = await this.supabase.from("group_call_signals").insert(row);
      if (!error || error.code === "23505") return; // already there: only the reply was lost
      if (i === 2 || (status >= 400 && status < 500)) throw error; // refused: asking again doesn't help
      await pause(500 * (i + 1));
    }
  }

  watchSignals(callId: string, onSignal: (s: GroupSignal) => void): Unsubscribe {
    const old = this.old.get(callId), seen = new Set<string>(old?.ids);
    /** Server time up to which I have everything. Moves with the newest message and with time passing between two looks that
     *  worked (measured, not read off this computer's clock), so nothing said while I was offline is skipped. */
    let upTo = old?.last ? new Date(old.last).getTime() : 0, looked = 0;
    return poll(500, async () => {
      const me = this.me();
      let q = this.supabase.from("group_call_signals").select("*").eq("call_id", callId).eq("to_id", me);
      if (upTo) q = q.gte("created_at", new Date(upTo - SIGNAL_OVERLAP_MS).toISOString());
      const start = performance.now();
      const { data: newestFirst, error } = await q.order("created_at", { ascending: false }).limit(SIGNALS_AT_ONCE);
      if (error) return;
      const data = (newestFirst ?? []).reverse();
      if (upTo && looked) upTo += start - looked;
      if (data.length) upTo = Math.max(upTo, new Date(data[data.length - 1].created_at).getTime());
      looked = start;
      const fresh: GroupSignal[] = [];
      for (const r of data) {
        if (seen.has(String(r.id))) continue;
        seen.add(String(r.id));
        fresh.push({ id: String(r.id), callId, fromId: String(r.from_id).toLowerCase(), toId: String(r.to_id).toLowerCase(), type: r.type as GroupSignalType,
          sdp: r.sdp ?? null, candidate: r.candidate ?? null, sdpMLineIndex: r.sdp_mline_index ?? null, sdpMid: r.sdp_mid ?? null });
      }
      // Several offers from one person at once: they started anew while I wasn't reached, so only the newest still counts.
      const offers = new Map(fresh.filter((s) => s.type === "offer").map((s) => [s.fromId, s.id]));
      [...fresh.filter((s) => s.type !== "iceCandidate" && (s.type !== "offer" || offers.get(s.fromId) === s.id)), ...fresh.filter((s) => s.type === "iceCandidate")].forEach(onSignal);
    });
  }

  async ring(callId: string) {
    // Edge Function not deployed yet (spec §4); failure is fine — in-app polling still rings.
    await this.supabase.functions.invoke("send-group-call-push", { body: { call_id: callId } }).catch(() => {});
  }
}
