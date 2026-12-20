// Group calls, up to 4 people, mesh WebRTC — implements docs/GROUP_CALLS_SPEC.md.
// Separate from the 1-on-1 CallEngine; shares nothing with it except TURN credentials.
import { Emitter, Store } from "../util";
import type { Unsubscribe } from "../types";
import type { GroupMember, GroupRoster, GroupSignal, GroupSignalingApi } from "./groupSignaling";

export const GROUP_MAX = 4;
const RING_MS = 45_000;
const CONNECT_GIVE_UP_MS = 20_000;

export type GroupStatus = "idle" | "incoming" | "joining" | "active" | "ended";
export type LinkStatus = "connecting" | "connected" | "reconnecting" | "failed";

export interface GroupPeerView {
  userId: string;
  status: LinkStatus;
  stream: MediaStream | null;
  videoOn: boolean;
  level: number;
}

export interface GroupState {
  status: GroupStatus;
  callId: string | null;
  kind: "audio" | "video";
  hostId: string | null;
  members: GroupMember[];
  peers: Record<string, GroupPeerView>;
  localStream: MediaStream | null;
  muted: boolean;
  cameraOn: boolean;
  audioOnly: boolean;
  autoAudioOnly: boolean;
  activeSpeaker: string | null;
  error: string | null;
}

export const GROUP_IDLE: GroupState = {
  status: "idle", callId: null, kind: "video", hostId: null, members: [], peers: {}, localStream: null,
  muted: false, cameraOn: false, audioOnly: false, autoAudioOnly: false, activeSpeaker: null, error: null,
};

interface Link {
  peerId: string;
  pc: RTCPeerConnection;
  channel: RTCDataChannel | null;
  iOffered: boolean;
  makingOffer: boolean;
  hasRemote: boolean;
  pending: RTCIceCandidateInit[];
  restarts: number;
  disconnectTimer: ReturnType<typeof setTimeout> | null;
  stream: MediaStream;
  audio: HTMLAudioElement | null;
}

type Events = { data: { from: string; text: string }; channelOpen: string; peerConnected: string; ended: void };

export interface GroupEngineDeps {
  signaling: GroupSignalingApi;
  me: () => string | null;
  myLanguage: () => string;
  iceServers: () => Promise<RTCIceServer[]>;
  /** True while a 1-on-1 call is ringing or active (incoming group invites wait then). */
  otherCallBusy: () => boolean;
  /** Optional: get local media (tests inject fake streams). */
  getUserMedia?: (c: MediaStreamConstraints) => Promise<MediaStream>;
}

export class GroupCallEngine {
  readonly state = new Store<GroupState>(GROUP_IDLE);
  readonly events = new Emitter<Events>();

  private links = new Map<string, Link>();
  private subs: Unsubscribe[] = [];
  private incomingSub: Unsubscribe | null = null;
  private ringTimer: ReturnType<typeof setTimeout> | null = null;
  private statsTimer: ReturnType<typeof setInterval> | null = null;
  private ice: RTCIceServer[] = [];
  private audioTrack: MediaStreamTrack | null = null;
  private videoTrack: MediaStreamTrack | null = null;
  private lowSince = 0;
  private goodSince = 0;
  private joinedAt = 0;

  constructor(private deps: GroupEngineDeps) {}

  get busy() { const st = this.state.get().status; return st !== "idle" && st !== "ended"; }
  private get me() { return this.deps.me() ?? ""; }
  private gum(c: MediaStreamConstraints) { return (this.deps.getUserMedia ?? ((x) => navigator.mediaDevices.getUserMedia(x)))(c); }

  listenForInvites() {
    this.incomingSub?.();
    this.incomingSub = this.deps.signaling.watchIncoming((r) => this.onInvite(r));
  }
  stopListening() { this.incomingSub?.(); this.incomingSub = null; }

  // MARK: start / join

  /** New group call from Contacts, or "Add person" (fromCallId = the 1-on-1 calls.id). */
  async start(invitees: string[], video: boolean, fromCallId: string | null = null): Promise<string> {
    if (this.busy) throw new Error("You're already in a group call.");
    if (invitees.length < 1 || invitees.length > GROUP_MAX - 1) throw new Error(`Pick 1 to ${GROUP_MAX - 1} people.`);
    this.state.set({ ...GROUP_IDLE, status: "joining", kind: video ? "video" : "audio", cameraOn: video, hostId: this.me });
    try {
      await this.prepareMedia(video);
      const callId = await this.deps.signaling.createCall(invitees, video ? "video" : "audio", fromCallId, this.deps.myLanguage());
      void this.deps.signaling.ring(callId).catch(() => {});
      await this.enter(callId, false);
      return callId;
    } catch (e) {
      this.finish(errorText(e));
      throw e;
    }
  }

  private onInvite(r: GroupRoster) {
    if (this.busy || this.deps.otherCallBusy()) return;
    this.state.set({ ...GROUP_IDLE, status: "incoming", callId: r.callId, kind: r.kind, hostId: r.hostId, members: r.members, cameraOn: r.kind === "video" });
    void this.deps.signaling.setState(r.callId, "ringing").catch(() => {});
    this.subs.push(this.deps.signaling.watchRoster(r.callId, (roster) => {
      if (this.state.get().status !== "incoming") return;
      this.state.set((s) => ({ ...s, members: roster.members }));
      if (roster.endedAt) this.finish(null);
    }));
    this.ringTimer = setTimeout(() => {
      if (this.state.get().status === "incoming") { void this.deps.signaling.setState(r.callId, "missed").catch(() => {}); this.finish(null); }
    }, RING_MS);
  }

  async accept(video: boolean) {
    const s = this.state.get();
    if (s.status !== "incoming" || !s.callId) return;
    await this.joinExisting(s.callId, video);
  }

  /** Join without ringing: after accepting, or when the 1-on-1 peer sends {"type":"group"} (spec §6). */
  async joinExisting(callId: string, video: boolean) {
    this.clearRing();
    this.subs.splice(0).forEach((u) => u());
    this.state.set((s) => ({ ...(s.status === "incoming" ? s : GROUP_IDLE), status: "joining", callId, cameraOn: video }));
    try {
      await this.prepareMedia(video);
      await this.deps.signaling.setState(callId, "joined", this.deps.myLanguage());
      await this.enter(callId, true);
    } catch (e) {
      this.finish(errorText(e));
    }
  }

  async decline() {
    const id = this.state.get().callId;
    if (id) await this.deps.signaling.setState(id, "declined").catch(() => {});
    this.finish(null);
  }

  async invite(userId: string) {
    const id = this.state.get().callId;
    if (!id) return;
    await this.deps.signaling.invite(id, userId);
    void this.deps.signaling.ring(id).catch(() => {});
  }

  async leave() {
    const id = this.state.get().callId;
    if (id) {
      for (const peerId of this.links.keys()) void this.deps.signaling.send({ callId: id, toId: peerId, type: "bye", sdp: null, candidate: null, sdpMLineIndex: null, sdpMid: null });
      await this.deps.signaling.setState(id, "left").catch(() => {});
    }
    this.finish(null);
  }

  /** Spec §3: the newest joiner offers to everyone already joined. The creator never offers at start. */
  private async enter(callId: string, asNewcomer: boolean) {
    this.joinedAt = Date.now();
    this.ice = await this.deps.iceServers();
    this.subs.push(this.deps.signaling.watchSignals(callId, (sig) => void this.onSignal(sig)));
    const roster = await this.deps.signaling.roster(callId);
    this.state.set((s) => ({ ...s, status: "active", callId, hostId: roster?.hostId ?? s.hostId, kind: roster?.kind ?? s.kind, members: roster?.members ?? s.members }));
    if (asNewcomer && roster) {
      for (const m of roster.members) if (m.state === "joined" && m.userId !== this.me) void this.offerTo(m.userId);
    }
    this.subs.push(this.deps.signaling.watchRoster(callId, (r) => this.onRoster(r)));
    this.statsTimer = setInterval(() => void this.sampleStats(), 1000);
  }

  private onRoster(r: GroupRoster) {
    if (this.state.get().status !== "active") return;
    this.state.set((s) => ({ ...s, members: r.members }));
    if (r.endedAt) { this.finish(null); return; }
    const joined = new Set(r.members.filter((m) => m.state === "joined").map((m) => m.userId));
    for (const peerId of [...this.links.keys()]) if (!joined.has(peerId)) this.dropLink(peerId);
    // Someone joined before me but their link never formed (lost signal): offer after a grace period.
    for (const m of r.members) {
      if (m.state !== "joined" || m.userId === this.me || this.links.has(m.userId)) continue;
      const theyFirst = m.joinedAt ? new Date(m.joinedAt).getTime() < this.joinedAt : false;
      if (theyFirst && Date.now() - this.joinedAt > 3000) void this.offerTo(m.userId);
    }
    const others = r.members.filter((m) => m.userId !== this.me && ["joined", "invited", "ringing"].includes(m.state));
    if (!others.length && Date.now() - this.joinedAt > 5000) void this.leave();
  }

  // MARK: peer links

  private makeLink(peerId: string, iOffered: boolean): Link {
    const pc = new RTCPeerConnection({ iceServers: this.ice, bundlePolicy: "max-bundle", rtcpMuxPolicy: "require" });
    const stream = new MediaStream();
    const audio = typeof Audio !== "undefined" ? new Audio() : null;
    if (audio) { audio.autoplay = true; audio.srcObject = stream; }
    const link: Link = { peerId, pc, channel: null, iOffered, makingOffer: false, hasRemote: false, pending: [], restarts: 0, disconnectTimer: null, stream, audio };
    this.links.set(peerId, link);
    this.setPeer(peerId, { status: "connecting", stream, videoOn: false, level: 0 });

    if (iOffered) {
      // Audio m-line first, then an always-present video m-line (spec §3), like 1-on-1.
      const local = this.state.get().localStream!;
      if (this.audioTrack) pc.addTrack(this.audioTrack, local);
      const v = this.videoSending() ? this.videoTrack : null;
      if (v) pc.addTrack(v, local); else pc.addTransceiver("video", { direction: "sendrecv", streams: [local] });
    }

    pc.ontrack = (e) => {
      if (!stream.getTracks().includes(e.track)) stream.addTrack(e.track);
      if (e.track.kind === "audio") void audio?.play().catch(() => {});
      this.setPeer(peerId, { stream: new MediaStream(stream.getTracks()) });
    };
    pc.onicecandidate = (e) => {
      const id = this.state.get().callId;
      if (id && e.candidate?.candidate) void this.deps.signaling.send({ callId: id, toId: peerId, type: "iceCandidate", sdp: null, candidate: e.candidate.candidate, sdpMLineIndex: e.candidate.sdpMLineIndex ?? 0, sdpMid: e.candidate.sdpMid ?? "" });
    };
    pc.ondatachannel = (e) => this.attachChannel(link, e.channel);
    pc.oniceconnectionstatechange = () => this.onIce(link);
    setTimeout(() => {
      const st = link.pc.iceConnectionState;
      if (this.links.get(peerId) === link && st !== "connected" && st !== "completed") this.setPeer(peerId, { status: "failed" });
    }, CONNECT_GIVE_UP_MS);
    return link;
  }

  private async offerTo(peerId: string, iceRestart = false) {
    const id = this.state.get().callId;
    if (!id) return;
    let link = this.links.get(peerId);
    if (!link) {
      link = this.makeLink(peerId, true);
      this.attachChannel(link, link.pc.createDataChannel("group", { ordered: true }));
    }
    try {
      link.makingOffer = true;
      const offer = await link.pc.createOffer({ iceRestart, offerToReceiveAudio: true, offerToReceiveVideo: true });
      await link.pc.setLocalDescription(offer);
      await this.deps.signaling.send({ callId: id, toId: peerId, type: "offer", sdp: offer.sdp ?? "", candidate: null, sdpMLineIndex: null, sdpMid: null });
    } catch {
      this.setPeer(peerId, { status: "failed" });
    } finally {
      link.makingOffer = false;
    }
  }

  private async onSignal(sig: GroupSignal) {
    if (sig.toId !== this.me) return;
    const callId = this.state.get().callId;
    if (!callId || sig.callId !== callId) return;
    if (sig.type === "bye") { this.dropLink(sig.fromId); return; }
    let link = this.links.get(sig.fromId);
    try {
      if (sig.type === "offer" && sig.sdp) {
        if (!link) link = this.makeLink(sig.fromId, false);
        const collision = link.makingOffer || link.pc.signalingState !== "stable";
        const polite = this.me > sig.fromId; // spec §3: the larger user id is polite
        if (collision && !polite) return;      // impolite side ignores the colliding offer
        if (collision) { await link.pc.setLocalDescription({ type: "rollback" }); link.iOffered = false; }
        await link.pc.setRemoteDescription({ type: "offer", sdp: sig.sdp });
        await this.flush(link);
        await this.attachTracksToOffer(link);
        const answer = await link.pc.createAnswer();
        await link.pc.setLocalDescription(answer);
        await this.deps.signaling.send({ callId, toId: sig.fromId, type: "answer", sdp: answer.sdp ?? "", candidate: null, sdpMLineIndex: null, sdpMid: null });
      } else if (sig.type === "answer" && sig.sdp && link?.pc.signalingState === "have-local-offer") {
        await link.pc.setRemoteDescription({ type: "answer", sdp: sig.sdp });
        await this.flush(link);
      } else if (sig.type === "iceCandidate" && sig.candidate) {
        const c: RTCIceCandidateInit = { candidate: sig.candidate, sdpMLineIndex: sig.sdpMLineIndex ?? 0, sdpMid: sig.sdpMid || null };
        if (!link) link = this.makeLink(sig.fromId, false);
        if (link.hasRemote) await link.pc.addIceCandidate(c).catch(() => {});
        else link.pending.push(c);
      }
    } catch {
      this.setPeer(sig.fromId, { status: "failed" });
    }
  }

  /** Answering side: put my tracks on the transceivers the offer created. */
  private async attachTracksToOffer(link: Link) {
    const local = this.state.get().localStream;
    for (const t of link.pc.getTransceivers()) {
      const kind = t.receiver.track?.kind;
      if ((kind !== "audio" && kind !== "video") || t.sender.track) continue;
      t.direction = "sendrecv";
      await t.sender.replaceTrack(kind === "audio" ? this.audioTrack : (this.videoSending() ? this.videoTrack : null));
      if (local && "setStreams" in t.sender) (t.sender as RTCRtpSender & { setStreams(...s: MediaStream[]): void }).setStreams(local);
    }
  }

  private async flush(link: Link) {
    link.hasRemote = true;
    for (const c of link.pending.splice(0)) await link.pc.addIceCandidate(c).catch(() => {});
  }

  private onIce(link: Link) {
    const st = link.pc.iceConnectionState;
    if (st === "connected" || st === "completed") {
      if (link.disconnectTimer) clearTimeout(link.disconnectTimer);
      link.restarts = 0;
      this.setPeer(link.peerId, { status: "connected" });
      this.events.emit("peerConnected", link.peerId);
      this.applyQuality();
    } else if (st === "disconnected") {
      this.setPeer(link.peerId, { status: "reconnecting" });
      if (link.disconnectTimer) clearTimeout(link.disconnectTimer);
      link.disconnectTimer = setTimeout(() => this.restart(link), 5000);
    } else if (st === "failed") {
      this.restart(link);
    }
  }

  /** Spec §3: the side that offered the link restarts ICE, at most twice. */
  private restart(link: Link) {
    if (this.links.get(link.peerId) !== link) return;
    if (link.restarts >= 2) { this.setPeer(link.peerId, { status: "failed" }); return; }
    link.restarts++;
    this.setPeer(link.peerId, { status: "reconnecting" });
    if (link.iOffered) void this.offerTo(link.peerId, true);
  }

  private dropLink(peerId: string) {
    const link = this.links.get(peerId);
    if (!link) return;
    this.links.delete(peerId);
    if (link.disconnectTimer) clearTimeout(link.disconnectTimer);
    link.channel?.close();
    link.pc.close();
    if (link.audio) link.audio.srcObject = null;
    this.state.set((s) => {
      const peers = { ...s.peers };
      delete peers[peerId];
      return { ...s, peers, activeSpeaker: s.activeSpeaker === peerId ? null : s.activeSpeaker };
    });
    this.applyQuality();
  }

  private setPeer(peerId: string, patch: Partial<GroupPeerView>) {
    this.state.set((s) => {
      const prev: GroupPeerView = s.peers[peerId] ?? { userId: peerId, status: "connecting", stream: null, videoOn: false, level: 0 };
      return { ...s, peers: { ...s.peers, [peerId]: { ...prev, ...patch } } };
    });
  }

  // MARK: data channel (spec §5)

  private attachChannel(link: Link, ch: RTCDataChannel) {
    link.channel = ch;
    ch.onopen = () => {
      this.sendTo(link.peerId, JSON.stringify({ type: "video", on: this.videoSending() ? "1" : "0" }));
      this.events.emit("channelOpen", link.peerId);
    };
    ch.onmessage = (e) => {
      const text = typeof e.data === "string" ? e.data : new TextDecoder().decode(e.data as ArrayBuffer);
      try {
        const p = JSON.parse(text);
        if (p?.type === "video") { this.setPeer(link.peerId, { videoOn: p.on === "1" }); return; }
      } catch { return; }
      this.events.emit("data", { from: link.peerId, text });
    };
    if (ch.readyState === "open") ch.onopen?.(new Event("open"));
  }

  sendTo(peerId: string, text: string) {
    const ch = this.links.get(peerId)?.channel;
    if (ch?.readyState === "open") ch.send(text);
  }

  broadcast(text: string) { for (const id of this.links.keys()) this.sendTo(id, text); }

  /** Ducks one speaker's real voice while their translation plays (spec §5). */
  setPeerVolume(peerId: string, v: number) { const a = this.links.get(peerId)?.audio; if (a) a.volume = Math.max(0, Math.min(1, v)); }

  // MARK: media

  private async prepareMedia(video: boolean) {
    const stream = await this.gum({
      audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
      video: video ? { width: { ideal: 640 }, height: { ideal: 360 }, frameRate: { ideal: 15, max: 30 } } : false,
    });
    this.audioTrack = stream.getAudioTracks()[0] ?? null;
    this.videoTrack = stream.getVideoTracks()[0] ?? null;
    this.state.set((s) => ({ ...s, localStream: stream, cameraOn: video && !!this.videoTrack }));
  }

  setMuted(muted: boolean) {
    if (this.audioTrack) this.audioTrack.enabled = !muted;
    this.state.set((s) => ({ ...s, muted }));
  }

  async setCamera(on: boolean) {
    if (on && (!this.videoTrack || this.videoTrack.readyState === "ended")) {
      const cam = await this.gum({ video: { width: { ideal: 640 }, height: { ideal: 360 } } });
      this.videoTrack = cam.getVideoTracks()[0];
      this.state.get().localStream?.addTrack(this.videoTrack);
    }
    if (!on && this.videoTrack) {
      this.videoTrack.stop();
      this.state.get().localStream?.removeTrack(this.videoTrack);
      this.videoTrack = null;
    }
    this.state.set((s) => ({ ...s, cameraOn: on, localStream: s.localStream ? new MediaStream(s.localStream.getTracks()) : null }));
    await this.pushVideoTrack();
  }

  /** Manual "Audio only" (spec §7). */
  async setAudioOnly(on: boolean) {
    this.state.set((s) => ({ ...s, audioOnly: on, autoAudioOnly: false }));
    await this.pushVideoTrack();
  }

  private videoSending() { const s = this.state.get(); return s.cameraOn && !s.audioOnly && !s.autoAudioOnly && !!this.videoTrack; }

  private async pushVideoTrack() {
    const track = this.videoSending() ? this.videoTrack : null;
    for (const link of this.links.values()) {
      const sender = link.pc.getTransceivers().find((t) => t.receiver.track?.kind === "video")?.sender;
      await sender?.replaceTrack(track).catch(() => {});
    }
    this.broadcast(JSON.stringify({ type: "video", on: track ? "1" : "0" }));
    this.applyQuality();
  }

  /** Spec §7: 2 people → 720p30 1.5 Mbps; 3–4 → 360p15 500 kbps. Audio priority high. */
  applyQuality() {
    const small = this.links.size + 1 >= 3;
    for (const link of this.links.values()) {
      for (const sender of link.pc.getSenders()) {
        const kind = sender.track?.kind;
        if (!kind) continue;
        const p = sender.getParameters();
        if (!p.encodings?.length) continue;
        const enc = p.encodings[0] as RTCRtpEncodingParameters & { priority?: RTCPriorityType; networkPriority?: RTCPriorityType };
        if (kind === "audio") { enc.priority = "high"; enc.networkPriority = "high"; }
        else {
          enc.priority = "low"; enc.networkPriority = "low";
          enc.maxBitrate = small ? 500_000 : 1_500_000;
          enc.maxFramerate = small ? 15 : 30;
          const h = sender.track?.getSettings().height ?? 360;
          enc.scaleResolutionDownBy = Math.max(1, h / (small ? 360 : 720));
        }
        void sender.setParameters(p).catch(() => {});
      }
    }
  }

  /** Current send limits, for tests and diagnostics. */
  async videoLimits(): Promise<{ maxBitrate?: number; maxFramerate?: number }[]> {
    const out: { maxBitrate?: number; maxFramerate?: number }[] = [];
    for (const link of this.links.values()) for (const s of link.pc.getSenders()) {
      if (s.track?.kind === "video") { const e = s.getParameters().encodings?.[0]; out.push({ maxBitrate: e?.maxBitrate, maxFramerate: e?.maxFramerate }); }
    }
    return out;
  }

  /** Speaker highlight + automatic audio-only fallback. */
  private async sampleStats() {
    let best: { id: string; level: number } | null = null;
    let outgoing = Infinity;
    for (const link of [...this.links.values()]) {
      try {
        const report = await link.pc.getStats();
        let level = 0;
        report.forEach((st: Record<string, unknown>) => {
          if (st.type === "inbound-rtp" && st.kind === "audio" && typeof st.audioLevel === "number") level = Math.max(level, st.audioLevel);
          if (st.type === "candidate-pair" && st.nominated && typeof st.availableOutgoingBitrate === "number") outgoing = Math.min(outgoing, st.availableOutgoingBitrate);
        });
        if (this.links.get(link.peerId) !== link) continue;
        this.setPeer(link.peerId, { level });
        if (level > 0.04 && (!best || level > best.level)) best = { id: link.peerId, level };
      } catch { /* closed */ }
    }
    if (best) this.state.set((s) => ({ ...s, activeSpeaker: best!.id }));
    const now = Date.now();
    if (outgoing < 300_000) { this.goodSince = 0; this.lowSince ||= now; }
    else if (outgoing >= 800_000 && outgoing !== Infinity) { this.lowSince = 0; this.goodSince ||= now; }
    const s = this.state.get();
    if (!s.autoAudioOnly && this.lowSince && now - this.lowSince > 10_000 && this.videoSending()) {
      this.state.set((x) => ({ ...x, autoAudioOnly: true }));
      await this.pushVideoTrack();
    } else if (s.autoAudioOnly && this.goodSince && now - this.goodSince > 30_000) {
      this.state.set((x) => ({ ...x, autoAudioOnly: false }));
      await this.pushVideoTrack();
    }
  }

  // MARK: teardown

  private clearRing() { if (this.ringTimer) clearTimeout(this.ringTimer); this.ringTimer = null; }

  private finish(error: string | null) {
    this.clearRing();
    if (this.statsTimer) clearInterval(this.statsTimer);
    this.statsTimer = null;
    this.subs.splice(0).forEach((u) => u());
    for (const id of [...this.links.keys()]) this.dropLink(id);
    this.state.get().localStream?.getTracks().forEach((t) => t.stop());
    this.audioTrack = null; this.videoTrack = null;
    this.lowSince = 0; this.goodSince = 0;
    this.state.set((s) => ({ ...s, status: "ended", error, localStream: null, peers: {} }));
    this.events.emit("ended", undefined);
    setTimeout(() => { if (this.state.get().status === "ended") this.state.set(GROUP_IDLE); }, 1500);
  }
}

function errorText(e: unknown): string {
  const name = (e as { name?: string })?.name;
  const msg = String((e as { message?: string })?.message ?? e);
  if (name === "NotAllowedError") return "Allow microphone (and camera) access in your browser to call.";
  if (/GROUP_FULL/.test(msg)) return "Group calls can have up to 4 people.";
  if (/GROUP_ENDED/.test(msg)) return "That call has ended.";
  if (/GROUP_NO_INVITEES/.test(msg)) return "Those people can't be added to a call.";
  return msg || "The group call couldn't be started.";
}
