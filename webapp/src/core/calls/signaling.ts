// Call signaling over the SAME Supabase tables and polling cadence as the iPhone app
// (SupabaseSignalingService.swift), so a browser and an iPhone can call each other:
//
//   calls          one row per call: initiated -> answered -> ended | rejected | missed
//   call_signals   offer / answer / iceCandidate / callEnd rows, read by the other side
//
// iOS polls (incoming calls every 1.5 s, the call row every 1 s, signals every 0.5 s).
// We poll the same way, and ALSO listen on Supabase Realtime for new calls so the browser
// rings sooner when Realtime is enabled for `calls` (harmless if it isn't).
import type { RealtimeChannel, SupabaseClient } from "@supabase/supabase-js";
import type { CallRow, CallStatus, SignalRow, SignalType, Unsubscribe } from "../types";
import { poll, uuid } from "../util";

const INCOMING_MAX_AGE_MS = 45_000;

type Row = Record<string, unknown>;

export const mapCall = (r: Row): CallRow => ({
  id: String(r.id),
  callerId: String(r.caller_id).toLowerCase(),
  calleeId: String(r.callee_id).toLowerCase(),
  isVideo: Boolean(r.is_video),
  status: (r.status as CallStatus) ?? "initiated",
  createdAt: String(r.created_at),
  participants: ((r.participants as string[]) ?? []).map((p) => p.toLowerCase()),
  answeredAt: (r.answered_at as string) ?? null,
  endedAt: (r.ended_at as string) ?? null,
});

const mapSignal = (r: Row): SignalRow => ({
  id: String(r.id), callId: String(r.call_id), type: r.type as SignalType, senderId: String(r.sender_id).toLowerCase(),
  sdp: (r.sdp as string) ?? null, candidate: (r.candidate as string) ?? null,
  sdpMLineIndex: (r.sdp_mline_index as number) ?? null, sdpMid: (r.sdp_mid as string) ?? null, timestamp: String(r.timestamp),
});

export class SignalingService {
  private announced = new Set<string>();

  private token: string | null = null;

  constructor(private supabase: SupabaseClient, private me: () => string | null, private server?: { url: string; anonKey: string }) {
    supabase.auth.onAuthStateChange((_e, session) => { this.token = session?.access_token ?? null; });
  }

  /** The window is closing: a request that outlives the page. A call nobody answered yet becomes missed, otherwise ended. */
  leaveNow(callId: string, unanswered: boolean) {
    if (!this.server || !this.token) return;
    void fetch(`${this.server.url}/rest/v1/calls?id=eq.${encodeURIComponent(callId)}&status=eq.${unanswered ? "initiated" : "answered"}`, {
      method: "PATCH", keepalive: true, body: JSON.stringify({ status: unanswered ? "missed" : "ended", ended_at: new Date().toISOString() }),
      headers: { apikey: this.server.anonKey, authorization: `Bearer ${this.token}`, "content-type": "application/json", prefer: "return=minimal" },
    }).catch(() => {});
  }


  async createCall(calleeId: string, isVideo: boolean): Promise<CallRow> {
    const me = this.me();
    if (!me) throw new Error("Please sign in again.");
    const row = {
      id: uuid().toUpperCase(), caller_id: me, callee_id: calleeId.toLowerCase(), is_video: isVideo,
      status: "initiated", created_at: new Date().toISOString(), participants: [me, calleeId.toLowerCase()],
    };
    const { error } = await this.supabase.from("calls").insert(row);
    if (error) throw error;
    return mapCall(row);
  }

  // async on purpose: a Supabase query only runs when it's awaited, so a plain `void update(…)` would do nothing.
  private async update(callId: string, fields: Row, onlyIfStatus?: CallStatus): Promise<void> {
    let q = this.supabase.from("calls").update(fields).eq("id", callId);
    if (onlyIfStatus) q = q.eq("status", onlyIfStatus);
    await q;
  }

  answer(callId: string, isVideo: boolean) { return this.update(callId, { status: "answered", answered_at: new Date().toISOString(), is_video: isVideo }); }
  end(callId: string) { return this.update(callId, { status: "ended", ended_at: new Date().toISOString() }); }
  /** The connection died without anyone hanging up: close the record, unless someone already did. */
  endIfOpen(callId: string) { return this.update(callId, { status: "ended", ended_at: new Date().toISOString() }, "answered"); }
  reject(callId: string) { return this.update(callId, { status: "rejected", rejected_at: new Date().toISOString() }); }
  /** Unanswered outgoing call: stops the other side ringing. */
  markMissed(callId: string) { return this.update(callId, { status: "missed", ended_at: new Date().toISOString() }, "initiated"); }

  async sendSdp(callId: string, type: "offer" | "answer", sdp: string) {
    const me = this.me();
    const { error } = await this.supabase.from("call_signals").insert({ id: uuid().toUpperCase(), call_id: callId, type, sender_id: me, sdp, timestamp: new Date().toISOString() });
    if (error) throw error;
  }

  async sendCandidate(callId: string, c: RTCIceCandidate) {
    const me = this.me();
    await this.supabase.from("call_signals").insert({
      id: uuid().toUpperCase(), call_id: callId, type: "iceCandidate", sender_id: me,
      candidate: c.candidate, sdp_mline_index: c.sdpMLineIndex ?? 0, sdp_mid: c.sdpMid ?? "", timestamp: new Date().toISOString(),
    });
  }

  async isBlocked(callerId: string): Promise<boolean> {
    const me = this.me();
    if (!me) return false;
    const ids = [...new Set([callerId, callerId.toLowerCase(), callerId.toUpperCase()])];
    const { data, error } = await this.supabase.from("blocks").select("blocked_id").eq("blocker_id", me).in("blocked_id", ids).limit(1);
    return !error && (data?.length ?? 0) > 0;
  }

  /** Rings for new calls to me. Each call is announced once. */
  watchIncoming(onCall: (call: CallRow) => void): Unsubscribe {
    const handle = async (call: CallRow) => {
      if (call.status !== "initiated" || this.announced.has(call.id)) return;
      if (Date.now() - new Date(call.createdAt).getTime() > INCOMING_MAX_AGE_MS) return;
      this.announced.add(call.id);
      if (await this.isBlocked(call.callerId)) { await this.reject(call.id); return; }
      onCall(call);
    };
    const stopPoll = poll(1500, async () => {
      const me = this.me();
      if (!me) return;
      const cutoff = new Date(Date.now() - INCOMING_MAX_AGE_MS).toISOString();
      const { data } = await this.supabase.from("calls").select("*").eq("callee_id", me).eq("status", "initiated")
        .gte("created_at", cutoff).order("created_at", { ascending: false }).limit(5);
      for (const r of data ?? []) await handle(mapCall(r));
    });
    let channel: RealtimeChannel | null = null;
    const me = this.me();
    if (me) {
      channel = this.supabase.channel(`incoming-calls-${me}`)
        .on("postgres_changes", { event: "INSERT", schema: "public", table: "calls", filter: `callee_id=eq.${me}` },
          (payload) => { void handle(mapCall(payload.new as Row)); })
        .subscribe();
    }
    return () => { stopPoll(); if (channel) void this.supabase.removeChannel(channel); };
  }

  watchCall(callId: string, onUpdate: (call: CallRow) => void): Unsubscribe {
    return poll(1000, async () => {
      const { data } = await this.supabase.from("calls").select("*").eq("id", callId).limit(1);
      if (data?.[0]) onUpdate(mapCall(data[0]));
    });
  }

  /** The other side's signals, each delivered once; offers/answers before ICE candidates. */
  watchSignals(callId: string, onSignal: (s: SignalRow) => void): Unsubscribe {
    const seen = new Set<string>();
    return poll(500, async () => {
      const me = this.me();
      const { data } = await this.supabase.from("call_signals").select("*").eq("call_id", callId).order("timestamp", { ascending: true }).limit(500);
      const fresh: SignalRow[] = [];
      for (const r of data ?? []) {
        const s = mapSignal(r);
        if (seen.has(s.id)) continue;
        seen.add(s.id);
        if (s.senderId !== me) fresh.push(s);
      }
      [...fresh.filter((s) => s.type !== "iceCandidate"), ...fresh.filter((s) => s.type === "iceCandidate")].forEach(onSignal);
    });
  }
}
