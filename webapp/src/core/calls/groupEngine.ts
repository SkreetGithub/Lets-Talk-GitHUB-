// Group calls, up to 4 people, mesh WebRTC — implements docs/GROUP_CALLS_SPEC.md.
// Separate from the 1-on-1 CallEngine; shares nothing with it except TURN credentials.
import { Emitter, Store } from "../util";
import type { Unsubscribe } from "../types";
import type { GroupMember, GroupRoster, GroupSignal, GroupSignalingApi } from "./groupSignaling";

export const GROUP_MAX = 4;
const RING_MS = 45_000;
const CONNECT_GIVE_UP_MS = 20_000;
/** An invite nobody answered stops counting after this (the ring is 45 s, plus a little for slow phones). */
const UNANSWERED_MS = 50_000;
/** Someone whose connection died and never came back (computer crashed, battery empty) is treated as gone. */
const GONE_MS = 15_000;
/** The list of people can be a moment older than a new connection, so it can't end one younger than this. */
const LIST_LAG_MS = 4_000;
/** A connection I offered that hasn't come up by then is started anew (a message may have been lost), at most twice. */
const START_ANEW_MS = 10_000;

/** The number in "o=- 4611731400430051336 2 IN IP4 ...": stays the same for the life of one connection. */
const sdpSession = (sdp: string) => /^o=\S+ (\S+)/m.exec(sdp)?.[1] ?? null;

export type GroupStatus = "idle" | "incoming" | "joining" | "active" | "ended";
export type LinkStatus = "connecting" | "connected" | "reconnecting" | "failed";

export interface GroupPeerView {
  userId: string;
  status: LinkStatus;
  stream: MediaStream | null;
  videoOn: boolean;
  /** They told us their microphone is off. */
  muted?: boolean;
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
  /** The camera was refused or missing, so this person joined by voice. */
  cameraUnavailable: boolean;
  activeSpeaker: string | null;
  error: string | null;
}

export const GROUP_IDLE: GroupState = {
  status: "idle", callId: null, kind: "video", hostId: null, members: [], peers: {}, localStream: null,
  muted: false, cameraOn: false, audioOnly: false, autoAudioOnly: false, cameraUnavailable: false, activeSpeaker: null, error: null,
};

interface Link {
  peerId: string;
  pc: RTCPeerConnection;
  channel: RTCDataChannel | null;
  iOffered: boolean;
  makingOffer: boolean;
  hasRemote: boolean;
  /** Which connection of theirs this one belongs to. */
  remoteSession: string | null;
  /** My network details wait here until the offer or answer they belong to is on the server. */
  outbox: RTCIceCandidate[];
  sdpSent: boolean;
  pending: RTCIceCandidateInit[];
  restarts: number;
  disconnectTimer: ReturnType<typeof setTimeout> | null;
  stream: MediaStream;
  audio: HTMLAudioElement | null;
  wasConnected: boolean;
  goneTimer: ReturnType<typeof setTimeout> | null;
  createdAt: number;
}

type Events = { data: { from: string; text: string }; channelOpen: string; peerConnected: string; ended: void };

export interface GroupEngineDeps {
  signaling: GroupSignalingApi;
  me: () => string | null;
  myLanguage: () => string;
  iceServers: () => Promise<RTCIceServer[]>;
  /** True while a 1-on-1 call is ringing or active (incoming group invites wait then). */
  otherCallBusy: () => boolean;
  /** Settings › Allow Incoming Calls. */
  allowIncoming?: () => Promise<boolean>;
  /** The microphone, camera and speaker picked in Settings. */
  media?: () => { micId: string; cameraId: string; speakerId: string };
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
  /** Goes up whenever a call starts or ends, so work left over from an earlier call can tell it's stale. */
  private attempt = 0;
  /** When each unanswered invite was first seen here (user id + invite time). */
  private waiting = new Map<string, number>();
  /** People whose connection died for good; not called back unless they reconnect or are added again. */
  private goneFor = new Set<string>();
  /** People who said "bye", with the time they had joined: an older list still shows them for a moment. */
  private saidBye = new Map<string, string | null>();
  /** Network details that arrived before the offer they belong to. */
  private early = new Map<string, RTCIceCandidateInit[]>();
  /** Messages from one person are handled one after the other. */
  private lines = new Map<string, Promise<void>>();
  /** People I'm still trying to reach: since when, and how often I started anew. */
  private trying = new Map<string, { since: number; anew: number }>();

  constructor(private deps: GroupEngineDeps) {}

  get busy() { const st = this.state.get().status; return st !== "idle" && st !== "ended"; }
  private get me() { return this.deps.me() ?? ""; }
  private gum(c: MediaStreamConstraints) { return (this.deps.getUserMedia ?? ((x) => navigator.mediaDevices.getUserMedia(x)))(c); }

  listenForInvites() {
    this.incomingSub?.();
    this.incomingSub = this.deps.signaling.watchIncoming((r) => void this.onInvite(r));
  }
  stopListening() { this.incomingSub?.(); this.incomingSub = null; }

  // MARK: start / join

  /** Returns the call id, or "" when it didn't start (the reason is in state.error).
   *  New group call from Contacts, or "Add person" (fromCallId = the 1-on-1 calls.id). */
  async start(invitees: string[], video: boolean, fromCallId: string | null = null, muted = false): Promise<string> {
    if (this.busy) throw new Error("You're already in a call.");
    if (invitees.length < 1 || invitees.length > GROUP_MAX - 1) throw new Error(`Pick 1 to ${GROUP_MAX - 1} people.`);
    const attempt = ++this.attempt;
    this.state.set({ ...GROUP_IDLE, status: "joining", kind: video ? "video" : "audio", cameraOn: video, hostId: this.me, muted });
    try {
      if (!(await this.prepareMedia(video, attempt))) return "";
      const callId = await this.deps.signaling.createCall(invitees, video ? "video" : "audio", fromCallId, this.deps.myLanguage());
      if (attempt !== this.attempt) { void this.deps.signaling.setState(callId, "left").catch(() => {}); return ""; }
      void this.deps.signaling.ring(callId).catch(() => {});
      await this.enter(callId, false, attempt);
      return callId;
    } catch (e) {
      if (attempt !== this.attempt) return "";
      const id = this.state.get().callId;
      if (id) void this.deps.signaling.setState(id, "left").catch(() => {});
      this.finish(errorText(e));
      return "";
    }
  }

  private async onInvite(r: GroupRoster) {
    if (this.busy || this.deps.otherCallBusy()) return;
    if (this.deps.allowIncoming && !(await this.deps.allowIncoming())) { await this.deps.signaling.setState(r.callId, "declined").catch(() => {}); return; }
    if (this.busy || this.deps.otherCallBusy()) return;
    this.attempt++;
    this.state.set({ ...GROUP_IDLE, status: "incoming", callId: r.callId, kind: r.kind, hostId: r.hostId, members: r.members, cameraOn: r.kind === "video" });
    void this.deps.signaling.setState(r.callId, "ringing").catch(() => {});
    this.subs.push(this.deps.signaling.watchRoster(r.callId, (roster) => {
      if (this.state.get().status !== "incoming") return;
      this.state.set((s) => ({ ...s, members: roster.members }));
      // Over, or answered / turned down on this person's other phone or computer.
      const mine = roster.members.find((m) => m.userId === this.me)?.state;
      if (roster.endedAt || (mine && mine !== "invited" && mine !== "ringing")) { this.finish(null); return; }
      // Everyone hung up before I answered: don't ring for an empty call.
      if (!roster.members.some((m) => m.state === "joined")) { void this.deps.signaling.setState(r.callId, "missed").catch(() => {}); this.finish(null); }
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
  async joinExisting(callId: string, video: boolean, muted = false) {
    this.clearRing();
    this.subs.splice(0).forEach((u) => u());
    const attempt = ++this.attempt;
    this.state.set((s) => ({ ...(s.status === "incoming" ? s : GROUP_IDLE), status: "joining", callId, cameraOn: video, muted }));
    try {
      if (!(await this.prepareMedia(video, attempt))) return;
      await this.deps.signaling.setState(callId, "joined", this.deps.myLanguage());
      await this.enter(callId, true, attempt);
    } catch (e) {
      if (attempt !== this.attempt) return;
      void this.deps.signaling.setState(callId, "declined").catch(() => {}); // don't leave the others waiting for me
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
    this.goneFor.delete(userId);
    void this.deps.signaling.ring(id).catch(() => {});
  }

  async leave(reason: string | null = null) {
    const id = this.state.get().callId;
    this.attempt++;
    if (id) {
      for (const peerId of this.links.keys()) void this.deps.signaling.send({ callId: id, toId: peerId, type: "bye", sdp: null, candidate: null, sdpMLineIndex: null, sdpMid: null }).catch(() => {});
      await this.deps.signaling.setState(id, "left").catch(() => {});
    }
    this.finish(reason);
  }

  /** Spec §3: the newest joiner offers to everyone already joined. The creator never offers at start. */
  private async enter(callId: string, asNewcomer: boolean, attempt: number) {
    this.joinedAt = Date.now();
    this.waiting.clear(); this.goneFor.clear(); this.saidBye.clear(); this.early.clear(); this.lines.clear(); this.trying.clear();
    this.state.set((s) => ({ ...s, callId }));
    this.ice = await this.deps.iceServers();
    if (attempt !== this.attempt) return;
    this.subs.push(this.deps.signaling.watchSignals(callId, (sig) => this.queueSignal(sig)));
    const roster = await this.deps.signaling.roster(callId);
    if (attempt !== this.attempt) return; // hung up meanwhile
    this.state.set((s) => ({ ...s, status: "active", callId, hostId: roster?.hostId ?? s.hostId, kind: roster?.kind ?? s.kind, members: roster?.members ?? s.members }));
    if (asNewcomer && roster) {
      for (const m of roster.members) if (m.state === "joined" && m.userId !== this.me) void this.offerTo(m.userId);
    }
    this.subs.push(this.deps.signaling.watchRoster(callId, (r) => this.onRoster(r)));
    this.statsTimer = setInterval(() => void this.sampleStats(), 1000);
  }

  /** An invite that nobody picked up in time counts as missed here, so nobody waits for it forever. */
  private settle(m: GroupMember): GroupMember {
    if (m.state !== "invited" && m.state !== "ringing") return m;
    const key = m.userId + m.invitedAt, since = this.waiting.get(key) ?? Date.now();
    this.waiting.set(key, since); // this computer's own clock: the server's may differ
    return Date.now() - since > UNANSWERED_MS ? { ...m, state: "missed" } : m;
  }

  private onRoster(latest: GroupRoster) {
    if (this.state.get().status !== "active") return;
    const r = { ...latest, members: latest.members.map((m) => this.settle(m)) };
    this.state.set((s) => ({ ...s, members: r.members }));
    if (r.endedAt) { this.finish(!this.metAnyone && r.members.some((m) => m.state === "declined") ? "Call declined" : null); return; }
    const joined = new Set(r.members.filter((m) => m.state === "joined").map((m) => m.userId));
    for (const [peerId, link] of [...this.links]) if (!joined.has(peerId) && Date.now() - link.createdAt > LIST_LAG_MS) this.dropLink(peerId);
    // Someone joined before me but their link never formed (lost signal): offer after a grace period.
    // Both times are the server's; this computer's clock may be wrong.
    const mine = r.members.find((m) => m.userId === this.me)?.joinedAt;
    for (const m of r.members) {
      if (this.saidBye.has(m.userId) && this.saidBye.get(m.userId) === m.joinedAt) continue;
      if (m.state !== "joined" || m.userId === this.me || this.links.has(m.userId) || this.goneFor.has(m.userId)) continue;
      const gap = mine && m.joinedAt ? new Date(mine).getTime() - new Date(m.joinedAt).getTime() : -1;
      const theyFirst = gap > 0 || (gap === 0 && this.me < m.userId);
      if (theyFirst && Date.now() - this.joinedAt > 3000) void this.offerTo(m.userId);
    }
    const others = r.members.filter((m) => m.userId !== this.me && ["joined", "invited", "ringing"].includes(m.state) && !this.goneFor.has(m.userId));
    if (!others.length && !this.links.size && Date.now() - this.joinedAt > 5000) void this.leave(this.metAnyone ? null : r.members.some((m) => m.state === "missed") ? "No answer" : r.members.some((m) => m.state === "declined") ? "Call declined" : null);
  }

  private get metAnyone() { return this.met; }
  private met = false;

  // MARK: peer links

  private makeLink(peerId: string, iOffered: boolean): Link {
    const pc = new RTCPeerConnection({ iceServers: this.ice, bundlePolicy: "max-bundle", rtcpMuxPolicy: "require" });
    const stream = new MediaStream();
    const audio = typeof Audio !== "undefined" ? new Audio() : null;
    if (audio) { audio.autoplay = true; audio.srcObject = stream; }
    const out = audio as (HTMLAudioElement & { setSinkId?(id: string): Promise<void> }) | null, speaker = this.deps.media?.().speakerId;
    if (speaker && out?.setSinkId) void out.setSinkId(speaker).catch(() => {}); // unplugged: keep the default
    const link: Link = { peerId, pc, channel: null, iOffered, makingOffer: false, hasRemote: false, remoteSession: null, outbox: [], sdpSent: false, pending: this.early.get(peerId) ?? [], restarts: 0, disconnectTimer: null, stream, audio, wasConnected: false, goneTimer: null, createdAt: Date.now() };
    this.goneFor.delete(peerId); this.saidBye.delete(peerId); this.early.delete(peerId);
    this.links.set(peerId, link);
    const trying = this.trying.get(peerId) ?? { since: Date.now(), anew: 0 };
    this.trying.set(peerId, trying);
    this.setPeer(peerId, { status: "connecting", stream, videoOn: false, muted: false, level: 0 });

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
      if (!e.candidate?.candidate) return;
      if (link.sdpSent) this.sendCandidate(link, e.candidate); else link.outbox.push(e.candidate);
    };
    pc.ondatachannel = (e) => this.attachChannel(link, e.channel);
    pc.oniceconnectionstatechange = () => this.onIce(link);
    setTimeout(() => {
      const st = link.pc.iceConnectionState;
      if (this.links.get(peerId) === link && st !== "connected" && st !== "completed") this.setPeer(peerId, { status: "failed" });
    }, Math.max(500, trying.since + CONNECT_GIVE_UP_MS - Date.now()));
    if (iOffered && trying.anew < 2) setTimeout(() => {
      const there = this.state.get().members.find((m) => m.userId === peerId)?.state === "joined";
      if (this.links.get(peerId) !== link || link.wasConnected || !link.iOffered || !there) return;
      this.dropLink(peerId);
      this.trying.set(peerId, { since: trying.since, anew: trying.anew + 1 });
      void this.offerTo(peerId);
    }, START_ANEW_MS);
    return link;
  }

  private sendCandidate(link: Link, c: RTCIceCandidate) {
    const id = this.state.get().callId;
    if (id && this.links.get(link.peerId) === link) void this.deps.signaling.send({ callId: id, toId: link.peerId, type: "iceCandidate", sdp: null, candidate: c.candidate, sdpMLineIndex: c.sdpMLineIndex ?? 0, sdpMid: c.sdpMid ?? "" }).catch(() => {});
  }

  /** Sends my offer or answer, then the network details that waited for it. */
  private async sendSdp(link: Link, callId: string, type: "offer" | "answer", sdp: string) {
    await this.deps.signaling.send({ callId, toId: link.peerId, type, sdp, candidate: null, sdpMLineIndex: null, sdpMid: null });
    link.sdpSent = true;
    for (const c of link.outbox.splice(0)) this.sendCandidate(link, c);
  }

  private async offerTo(peerId: string, iceRestart = false) {
    const id = this.state.get().callId;
    if (!id) return;
    let link = this.links.get(peerId);
    if (link?.hasRemote && !iceRestart) return; // their offer got here first
    if (!link) {
      link = this.makeLink(peerId, true);
      this.attachChannel(link, link.pc.createDataChannel("group", { ordered: true }));
    }
    try {
      link.makingOffer = true; link.sdpSent = false;
      let offer: RTCSessionDescriptionInit;
      try {
        offer = await link.pc.createOffer({ iceRestart, offerToReceiveAudio: true, offerToReceiveVideo: true });
        await link.pc.setLocalDescription(offer);
      } finally { link.makingOffer = false; }
      await this.sendSdp(link, id, "offer", offer.sdp ?? "");
    } catch {
      if (this.links.get(peerId) === link && !link.hasRemote) this.setPeer(peerId, { status: "failed" });
    }
  }

  private queueSignal(sig: GroupSignal) {
    const attempt = this.attempt, before = this.lines.get(sig.fromId) ?? Promise.resolve();
    this.lines.set(sig.fromId, before.then(() => (attempt === this.attempt ? this.onSignal(sig) : undefined)).catch(() => {}));
  }

  private async onSignal(sig: GroupSignal) {
    if (sig.toId !== this.me) return;
    const callId = this.state.get().callId;
    if (!callId || sig.callId !== callId) return;
    if (sig.type === "bye") {
      this.saidBye.set(sig.fromId, this.state.get().members.find((m) => m.userId === sig.fromId)?.joinedAt ?? null);
      this.early.delete(sig.fromId); this.trying.delete(sig.fromId); this.dropLink(sig.fromId); return;
    }
    let link = this.links.get(sig.fromId);
    try {
      if (sig.type === "offer" && sig.sdp) {
        // My own offer is being written: wait that moment, or the two get mixed up in one connection.
        while (link?.makingOffer && this.links.get(sig.fromId) === link) await new Promise((r) => setTimeout(r, 20));
        if (this.state.get().callId !== callId || !this.busy) return;
        link = this.links.get(sig.fromId);
        // They started anew (page reloaded, or gave up on the old connection): so do I.
        if (link?.hasRemote && link.remoteSession !== sdpSession(sig.sdp)) { this.dropLink(sig.fromId); link = undefined; }
        if (!link) link = this.makeLink(sig.fromId, false);
        const collision = link.pc.signalingState !== "stable";
        const polite = this.me > sig.fromId; // spec §3: the larger user id is polite
        if (collision && !polite) return;      // impolite side ignores the colliding offer
        if (collision) { await link.pc.setLocalDescription({ type: "rollback" }); link.iOffered = false; }
        link.sdpSent = false; link.outbox = []; // what waited belonged to my own offer
        await link.pc.setRemoteDescription({ type: "offer", sdp: sig.sdp });
        await this.flush(link, sig.sdp);
        await this.attachTracksToOffer(link);
        const answer = await link.pc.createAnswer();
        await link.pc.setLocalDescription(answer);
        await this.sendSdp(link, callId, "answer", answer.sdp ?? "");
      } else if (sig.type === "answer" && sig.sdp && link?.pc.signalingState === "have-local-offer") {
        await link.pc.setRemoteDescription({ type: "answer", sdp: sig.sdp });
        await this.flush(link, sig.sdp);
      } else if (sig.type === "iceCandidate" && sig.candidate) {
        const c: RTCIceCandidateInit = { candidate: sig.candidate, sdpMLineIndex: sig.sdpMLineIndex ?? 0, sdpMid: sig.sdpMid || null };
        // No connection yet (or no longer): keep it for their offer instead of showing someone who may have left.
        if (!link) { this.early.set(sig.fromId, [...(this.early.get(sig.fromId) ?? []), c]); return; }
        if (link.hasRemote) await link.pc.addIceCandidate(c).catch(() => {});
        else link.pending.push(c);
      }
    } catch {
      if (link && this.links.get(sig.fromId) === link) this.setPeer(sig.fromId, { status: "failed" });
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

  private async flush(link: Link, sdp: string) {
    link.hasRemote = true; link.remoteSession = sdpSession(sdp);
    for (const c of link.pending.splice(0)) await link.pc.addIceCandidate(c).catch(() => {});
  }

  private onIce(link: Link) {
    const st = link.pc.iceConnectionState;
    if (st === "connected" || st === "completed") {
      if (link.disconnectTimer) clearTimeout(link.disconnectTimer);
      if (link.goneTimer) clearTimeout(link.goneTimer);
      link.goneTimer = null; link.restarts = 0; link.wasConnected = true; this.met = true; this.trying.delete(link.peerId);
      this.setPeer(link.peerId, { status: "connected" });
      this.events.emit("peerConnected", link.peerId);
      this.applyQuality();
    } else if (st === "disconnected") {
      this.setPeer(link.peerId, { status: "reconnecting" });
      if (link.disconnectTimer) clearTimeout(link.disconnectTimer);
      link.disconnectTimer = setTimeout(() => this.restart(link), 5000);
      this.watchGone(link);
    } else if (st === "failed") {
      this.watchGone(link);
      this.restart(link);
    }
  }

  /** A connection that worked, broke and stays broken: take the frozen picture away. */
  private watchGone(link: Link) {
    if (!link.wasConnected || link.goneTimer) return;
    link.goneTimer = setTimeout(() => {
      if (this.links.get(link.peerId) !== link) return;
      this.goneFor.add(link.peerId);
      this.dropLink(link.peerId);
    }, GONE_MS);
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
    if (link.goneTimer) clearTimeout(link.goneTimer);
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
      const prev: GroupPeerView = s.peers[peerId] ?? { userId: peerId, status: "connecting", stream: null, videoOn: false, muted: false, level: 0 };
      return { ...s, peers: { ...s.peers, [peerId]: { ...prev, ...patch } } };
    });
  }

  // MARK: data channel (spec §5)

  private attachChannel(link: Link, ch: RTCDataChannel) {
    link.channel = ch;
    ch.onopen = () => {
      this.sendTo(link.peerId, JSON.stringify({ type: "video", on: this.videoSending() ? "1" : "0" }));
      this.sendTo(link.peerId, this.mutePacket());
      this.events.emit("channelOpen", link.peerId);
    };
    ch.onmessage = (e) => {
      const text = typeof e.data === "string" ? e.data : new TextDecoder().decode(e.data as ArrayBuffer);
      try {
        const p = JSON.parse(text);
        if (p?.type === "video") { this.setPeer(link.peerId, { videoOn: p.on === "1" }); return; }
        if (p?.type === "mute") { this.setPeer(link.peerId, { muted: p.on === "1" }); return; }
      } catch { return; }
      this.events.emit("data", { from: link.peerId, text });
    };
    if (ch.readyState === "open") ch.onopen?.(new Event("open"));
  }

  /** Lets the others show who is muted. Same message as Android; apps that don't know it ignore it. */
  private mutePacket() { return JSON.stringify({ type: "mute", on: this.state.get().muted ? "1" : "0" }); }

  sendTo(peerId: string, text: string) {
    const ch = this.links.get(peerId)?.channel;
    if (ch?.readyState === "open") ch.send(text);
  }

  broadcast(text: string) { for (const id of this.links.keys()) this.sendTo(id, text); }

  /** Ducks one speaker's real voice while their translation plays (spec §5). */
  setPeerVolume(peerId: string, v: number) { const a = this.links.get(peerId)?.audio; if (a) a.volume = Math.max(0, Math.min(1, v)); }

  // MARK: media

  /** False when the person hung up while the browser was still asking. */
  private async prepareMedia(video: boolean, attempt: number): Promise<boolean> {
    if (!this.deps.getUserMedia && !navigator.mediaDevices?.getUserMedia) throw new Error("This browser can't make calls. Use Chrome, Edge or Safari.");
    const micId = this.deps.media?.().micId;
    const audio = { echoCancellation: true, noiseSuppression: true, autoGainControl: true, ...(micId ? { deviceId: { ideal: micId } } : {}) };
    let stream: MediaStream;
    try {
      stream = await this.gum({ audio, video: video ? { ...this.camera(), frameRate: { ideal: 15, max: 30 } } : false });
    } catch (e) {
      if (!video || attempt !== this.attempt) throw e;
      stream = await this.gum({ audio, video: false }); // camera refused or missing: join by voice
      this.state.set((s) => ({ ...s, cameraUnavailable: true }));
    }
    if (attempt !== this.attempt) { stream.getTracks().forEach((t) => t.stop()); return false; }
    this.audioTrack = stream.getAudioTracks()[0] ?? null;
    this.videoTrack = stream.getVideoTracks()[0] ?? null;
    if (this.audioTrack) this.audioTrack.enabled = !this.state.get().muted; // muted before being added: still muted
    this.state.set((s) => ({ ...s, localStream: stream, cameraOn: video && !!this.videoTrack }));
    return true;
  }

  private camera(): MediaTrackConstraints {
    const id = this.deps.media?.().cameraId;
    return { width: { ideal: 640 }, height: { ideal: 360 }, ...(id ? { deviceId: { ideal: id } } : {}) };
  }

  setMuted(muted: boolean) {
    if (this.audioTrack) this.audioTrack.enabled = !muted;
    this.state.set((s) => ({ ...s, muted }));
    this.broadcast(this.mutePacket());
  }

  async setCamera(on: boolean) {
    if (on && (!this.videoTrack || this.videoTrack.readyState === "ended")) {
      let cam: MediaStream;
      try { cam = await this.gum({ video: this.camera() }); } catch { this.state.set((s) => ({ ...s, cameraUnavailable: true })); return; }
      if (!this.busy) { cam.getTracks().forEach((t) => t.stop()); return; } // the call ended while the browser was asking
      this.videoTrack = cam.getVideoTracks()[0];
      this.state.get().localStream?.addTrack(this.videoTrack);
    }
    if (!on && this.videoTrack) {
      this.videoTrack.stop();
      this.state.get().localStream?.removeTrack(this.videoTrack);
      this.videoTrack = null;
    }
    this.state.set((s) => ({ ...s, cameraOn: on, cameraUnavailable: false, localStream: s.localStream ? new MediaStream(s.localStream.getTracks()) : null }));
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
    this.attempt++;
    this.met = false;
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
    const ended = this.attempt;
    setTimeout(() => { if (this.attempt === ended && this.state.get().status === "ended") this.state.set(GROUP_IDLE); }, error ? 3500 : 1500);
  }
}

/** What the database says when it refuses, in words. Null when it's something else. */
export function groupErrorText(msg: string): string | null {
  if (/GROUP_FULL/.test(msg)) return "Group calls can have up to 4 people.";
  if (/GROUP_ENDED|not in this call|not invited/.test(msg)) return "That call has ended.";
  if (/GROUP_NO_INVITEES|GROUP_BLOCKED/.test(msg)) return "This person can't be added to a call.";
  return null;
}

function errorText(e: unknown): string {
  const name = (e as { name?: string })?.name;
  const msg = String((e as { message?: string })?.message ?? e);
  if (name === "NotAllowedError") return "Allow microphone (and camera) access in your browser to call.";
  if (name === "NotFoundError") return "No microphone or camera was found.";
  const known = groupErrorText(msg);
  if (known) return known;
  return msg && !/^(TypeError|undefined)/.test(msg) ? msg : "The group call couldn't be started.";
}
