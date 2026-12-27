// One call engine for the browser, mirroring WebRTCCallManager.swift so web <-> iPhone calls work:
//  - audio m-line first, then video; every call carries a video m-line (camera off on voice
//    calls) so either side can switch to video later WITHOUT renegotiation;
//  - the CALLER opens an ordered data channel labelled "subtitles";
//  - {"type":"video","on":"1"|"0"} over that channel says whether my camera is on;
//  - any other packet on the channel is live translation (see liveTranslation.ts);
//  - ring timeout 45 s; an unanswered outgoing call is marked "missed".
import type { Backend } from "../backend";
import type { CallRow, SignalRow, Unsubscribe } from "../types";
import { Emitter, Store } from "../util";
import type { SignalingService } from "./signaling";

export type CallStatus = "idle" | "incoming" | "calling" | "answering" | "connecting" | "connected" | "reconnecting" | "ended" | "failed";

export interface CallState {
  status: CallStatus;
  call: CallRow | null;
  otherUserId: string | null;
  direction: "outgoing" | "incoming" | null;
  cameraOn: boolean;
  remoteVideoOn: boolean;
  muted: boolean;
  localStream: MediaStream | null;
  remoteStream: MediaStream | null;
  connectedAt: number | null;
  error: string | null;
  /** Why an outgoing call ended before anyone talked. */
  outcome: "declined" | "noAnswer" | null;
  /** Something that went wrong without ending the call (camera refused, for example). */
  notice: "cameraOff" | null;
}

/** Which devices calls use on this computer ("" = the computer's default). */
export interface MediaChoice { micId: string; cameraId: string; speakerId: string; videoQuality: "low" | "medium" | "high" | "ultra" }

const HEIGHT = { low: 240, medium: 480, high: 720, ultra: 1080 };

const IDLE: CallState = {
  status: "idle", call: null, otherUserId: null, direction: null, cameraOn: false, remoteVideoOn: false,
  muted: false, localStream: null, remoteStream: null, connectedAt: null, error: null, outcome: null, notice: null,
};

const FALLBACK_STUN: RTCIceServer[] = [{ urls: ["stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"] }];
const RING_TIMEOUT_MS = 45_000;
/** A browser can wait for minutes before it calls a dead connection "failed". People shouldn't have to. */
const RECONNECT_MS = 20_000;

type Events = { data: string; channelOpen: void; ended: CallStatus };

export class CallEngine {
  readonly state = new Store<CallState>(IDLE);
  readonly events = new Emitter<Events>();
  /** Plays the other person's voice. Owned here so translation can duck it. */
  readonly remoteAudio: HTMLAudioElement | null = typeof Audio !== "undefined" ? new Audio() : null;

  private pc: RTCPeerConnection | null = null;
  private channel: RTCDataChannel | null = null;
  private audioTrack: MediaStreamTrack | null = null;
  private videoTrack: MediaStreamTrack | null = null;
  private pendingCandidates: RTCIceCandidateInit[] = [];
  private hasRemote = false;
  private subs: Unsubscribe[] = [];
  private ringTimer: ReturnType<typeof setTimeout> | null = null;
  private lostTimer: ReturnType<typeof setTimeout> | null = null;
  private iceCache: { servers: RTCIceServer[]; expires: number } | null = null;
  private handled = new Set<string>();
  private stopIncoming: Unsubscribe | null = null;

  /** Set by the core when group calls exist: a 1-on-1 invite doesn't ring during a group call. */
  externalBusy: () => boolean = () => false;
  /** Set by the core: Settings › Allow Incoming Calls. */
  allowIncoming: () => Promise<boolean> = async () => true;
  /** Set by the core: the microphone, camera and speaker picked in Settings. */
  media: () => MediaChoice = () => ({ micId: "", cameraId: "", speakerId: "", videoQuality: "high" });
  /** Goes up whenever a call starts or ends, so work left over from an earlier call can tell it's stale. */
  private attempt = 0;
  /** Public TURN/STUN list (shared with group calls). */
  getIceServers() { return this.iceServers(); }

  constructor(private signaling: SignalingService, private backend: Backend, private callerName: () => string) {
    if (this.remoteAudio) this.remoteAudio.autoplay = true;
  }

  get busy() { return !["idle", "ended", "failed"].includes(this.state.get().status); }

  /** Start ringing for incoming calls (while this tab/app is open). */
  listenForIncoming() {
    this.stopIncoming?.();
    this.stopIncoming = this.signaling.watchIncoming((call) => void this.onIncoming(call));
  }

  stopListening() { this.stopIncoming?.(); this.stopIncoming = null; }

  // MARK: outgoing

  async startCall(otherUserId: string, isVideo: boolean) {
    if (this.busy) throw new Error("You're already in a call.");
    const attempt = ++this.attempt;
    this.state.set({ ...IDLE, status: "calling", otherUserId, direction: "outgoing", cameraOn: isVideo, remoteVideoOn: isVideo });
    try {
      const [media, iceServers] = await Promise.all([this.getMedia(isVideo), this.iceServers()]);
      if (attempt !== this.attempt) { stopAll(media); return; } // hung up while the browser was asking for the microphone
      const call = await this.signaling.createCall(otherUserId, isVideo);
      if (attempt !== this.attempt) { stopAll(media); void this.signaling.markMissed(call.id); return; }
      this.keepTracks(media);
      this.state.set((s) => ({ ...s, call, localStream: media }));
      this.backend.sendVoipPush(otherUserId, this.callerName(), call.id, isVideo).catch(() => {});
      this.createPeer(call.id, iceServers);
      this.addLocalTracks(media);
      this.attachChannel(this.pc!.createDataChannel("subtitles", { ordered: true }));
      this.subs.push(this.signaling.watchSignals(call.id, (s) => void this.onSignal(s)));
      this.subs.push(this.signaling.watchCall(call.id, (c) => this.onCallUpdate(c)));
      const offer = await this.pc!.createOffer({ offerToReceiveAudio: true, offerToReceiveVideo: true });
      await this.pc!.setLocalDescription(offer);
      await this.signaling.sendSdp(call.id, "offer", offer.sdp ?? "");
      this.ringTimer = setTimeout(() => {
        if (this.state.get().status === "calling") { void this.signaling.markMissed(call.id); this.finish("ended", null, "noAnswer"); }
      }, RING_TIMEOUT_MS);
    } catch (e) {
      if (attempt !== this.attempt) return;
      const made = this.state.get().call;
      if (made) void this.signaling.markMissed(made.id); // stop the other side ringing
      this.finish("failed", errorText(e));
    }
  }

  // MARK: incoming

  private async onIncoming(call: CallRow) {
    if (this.busy || this.handled.has(call.id) || this.externalBusy()) return;
    this.handled.add(call.id);
    if (!(await this.allowIncoming())) { await this.signaling.reject(call.id); return; }
    if (this.busy) return;
    this.state.set({ ...IDLE, status: "incoming", call, otherUserId: call.callerId, direction: "incoming", cameraOn: call.isVideo, remoteVideoOn: call.isVideo });
    this.subs.push(this.signaling.watchCall(call.id, (c) => this.onCallUpdate(c)));
    this.ringTimer = setTimeout(() => { if (this.state.get().status === "incoming") { void this.signaling.markMissed(call.id); this.finish("ended"); } }, RING_TIMEOUT_MS);
  }

  async answer(withVideo: boolean) {
    const s = this.state.get();
    if (s.status !== "incoming" || !s.call) return;
    this.clearRing();
    const call = s.call;
    const attempt = ++this.attempt;
    this.state.set((p) => ({ ...p, status: "answering", cameraOn: withVideo }));
    try {
      const [media, iceServers] = await Promise.all([this.getMedia(withVideo), this.iceServers()]);
      if (attempt !== this.attempt) { stopAll(media); return; }
      this.keepTracks(media);
      this.state.set((p) => ({ ...p, localStream: media }));
      this.createPeer(call.id, iceServers);
      await this.signaling.answer(call.id, withVideo);
      this.subs.push(this.signaling.watchSignals(call.id, (sig) => void this.onSignal(sig)));
      this.state.set((p) => (p.status === "answering" ? { ...p, status: "connecting" } : p));
    } catch (e) {
      if (attempt !== this.attempt) return;
      void this.signaling.reject(call.id); // no microphone here: don't leave the caller ringing
      this.finish("failed", errorText(e));
    }
  }

  async decline() {
    const call = this.state.get().call;
    if (call) await this.signaling.reject(call.id);
    this.finish("ended");
  }

  async hangUp() {
    const s = this.state.get();
    if (!s.call) { this.finish("ended"); return; }
    await this.signaling.end(s.call.id);
    this.finish("ended");
  }

  /** The window is closing during a call. (While someone else's call only rings here, another device may still answer it.) */
  leaveNow() {
    const s = this.state.get();
    if (s.call && this.busy && s.status !== "incoming") this.signaling.leaveNow(s.call.id, s.status === "calling");
  }

  // MARK: media controls

  setMuted(muted: boolean) {
    if (this.audioTrack) this.audioTrack.enabled = !muted;
    this.state.set((s) => ({ ...s, muted }));
  }

  /** Voice <-> video mid-call: swaps the camera onto the existing video sender, no renegotiation. */
  async setCamera(on: boolean) {
    const sender = this.videoSender();
    if (on) {
      if (!this.videoTrack || this.videoTrack.readyState === "ended") {
        let cam: MediaStream;
        try { cam = await navigator.mediaDevices.getUserMedia({ video: this.videoConstraints() }); }
        catch { this.state.set((s) => ({ ...s, notice: "cameraOff" })); return; }
        if (!this.pc) { stopAll(cam); return; } // the call ended while the browser was asking
        this.videoTrack = cam.getVideoTracks()[0];
        const ls = this.state.get().localStream;
        ls?.addTrack(this.videoTrack);
      }
      this.videoTrack.enabled = true;
      await sender?.replaceTrack(this.videoTrack);
    } else if (this.videoTrack) {
      this.videoTrack.stop();
      this.state.get().localStream?.removeTrack(this.videoTrack);
      this.videoTrack = null;
      await sender?.replaceTrack(null);
    }
    this.state.set((s) => ({ ...s, cameraOn: on, notice: null, localStream: s.localStream ? new MediaStream(s.localStream.getTracks()) : null }));
    this.sendVideoState();
  }

  /** Other person's real voice volume (ducked to 0.25 while their translation plays). */
  setRemoteVolume(v: number) { if (this.remoteAudio) this.remoteAudio.volume = Math.max(0, Math.min(1, v)); }

  sendData(text: string): boolean {
    if (this.channel?.readyState !== "open") return false;
    this.channel.send(text);
    return true;
  }

  // MARK: internals

  private async getMedia(video: boolean): Promise<MediaStream> {
    if (!navigator.mediaDevices?.getUserMedia) throw new Error("This browser can't make calls. Use Chrome, Edge or Safari.");
    const { micId, speakerId } = this.media();
    const audio = { echoCancellation: true, noiseSuppression: true, autoGainControl: true, ...(micId ? { deviceId: { ideal: micId } } : {}) };
    let stream: MediaStream;
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio, video: video ? this.videoConstraints() : false });
    } catch (e) {
      if (!video) throw e;
      // No camera, or the camera was refused: the call still works with the microphone alone.
      stream = await navigator.mediaDevices.getUserMedia({ audio });
      this.state.set((s) => ({ ...s, cameraOn: false, notice: "cameraOff" }));
    }
    const out = this.remoteAudio as (HTMLAudioElement & { setSinkId?(id: string): Promise<void> }) | null;
    if (out?.setSinkId) await out.setSinkId(speakerId).catch(() => {}); // unplugged: keep the default
    return stream;
  }

  private keepTracks(stream: MediaStream) {
    this.audioTrack = stream.getAudioTracks()[0] ?? null;
    this.videoTrack = stream.getVideoTracks()[0] ?? null;
  }

  private videoConstraints(): MediaTrackConstraints {
    const { cameraId, videoQuality } = this.media();
    const h = HEIGHT[videoQuality] ?? 720;
    return { width: { ideal: Math.round((h * 16) / 9) }, height: { ideal: h }, ...(cameraId ? { deviceId: { ideal: cameraId } } : {}) };
  }

  private async iceServers(): Promise<RTCIceServer[]> {
    if (this.iceCache && this.iceCache.expires > Date.now()) return this.iceCache.servers;
    try {
      const r = await this.backend.turnCredentials();
      const servers = (r.iceServers ?? []).filter((s) => (Array.isArray(s.urls) ? s.urls.length : s.urls));
      if (!servers.length) return FALLBACK_STUN;
      this.iceCache = { servers, expires: Date.now() + Math.max(r.ttl - 600, 60) * 1000 };
      return servers;
    } catch {
      return FALLBACK_STUN; // STUN only still works on most home/office networks
    }
  }

  private createPeer(callId: string, iceServers: RTCIceServer[]) {
    const pc = new RTCPeerConnection({ iceServers, bundlePolicy: "max-bundle", rtcpMuxPolicy: "require" });
    this.pc = pc;
    const remote = new MediaStream();
    this.state.set((s) => ({ ...s, remoteStream: remote }));
    if (this.remoteAudio) this.remoteAudio.srcObject = remote;
    pc.ontrack = (e) => {
      if (!remote.getTracks().includes(e.track)) remote.addTrack(e.track);
      if (e.track.kind === "audio") void this.remoteAudio?.play().catch(() => {});
      this.state.set((s) => ({ ...s, remoteStream: new MediaStream(remote.getTracks()) }));
    };
    pc.onicecandidate = (e) => { if (e.candidate && e.candidate.candidate) void this.signaling.sendCandidate(callId, e.candidate); };
    pc.ondatachannel = (e) => this.attachChannel(e.channel);
    pc.oniceconnectionstatechange = () => {
      const st = pc.iceConnectionState;
      if (st === "connected" || st === "completed") {
        this.clearRing(); this.clearLost();
        this.state.set((s) => ({ ...s, status: "connected", connectedAt: s.connectedAt ?? Date.now() }));
      } else if (st === "disconnected") {
        this.state.set((s) => (s.status === "connected" ? { ...s, status: "reconnecting" } : s));
        this.clearLost();
        this.lostTimer = setTimeout(() => this.connectionLost(), RECONNECT_MS);
      } else if (st === "failed") {
        this.connectionLost();
      }
    };
  }

  /** Caller side: audio first, then a video m-line (with or without a camera track). */
  private addLocalTracks(stream: MediaStream) {
    const pc = this.pc!;
    if (this.audioTrack) pc.addTrack(this.audioTrack, stream);
    if (this.videoTrack) pc.addTrack(this.videoTrack, stream);
    else pc.addTransceiver("video", { direction: "sendrecv", streams: [stream] });
  }

  /** Callee side: attach my tracks to the transceivers the offer created, then answer. */
  private async attachToOffer() {
    const pc = this.pc!;
    const stream = this.state.get().localStream;
    for (const t of pc.getTransceivers()) {
      const kind = t.receiver.track?.kind;
      const track = kind === "audio" ? this.audioTrack : kind === "video" ? this.videoTrack : null;
      if (kind === "audio" || kind === "video") {
        t.direction = "sendrecv";
        await t.sender.replaceTrack(track);
        if (stream && "setStreams" in t.sender) (t.sender as RTCRtpSender & { setStreams(...s: MediaStream[]): void }).setStreams(stream);
      }
    }
  }

  private videoSender(): RTCRtpSender | undefined {
    return this.pc?.getTransceivers().find((t) => t.receiver.track?.kind === "video")?.sender;
  }

  private attachChannel(ch: RTCDataChannel) {
    this.channel = ch;
    ch.onopen = () => { this.sendVideoState(); this.events.emit("channelOpen", undefined); };
    ch.onmessage = (e) => {
      const text = typeof e.data === "string" ? e.data : new TextDecoder().decode(e.data as ArrayBuffer);
      if (this.handleVideoPacket(text)) return;
      this.events.emit("data", text);
    };
    if (ch.readyState === "open") ch.onopen?.(new Event("open"));
  }

  private sendVideoState() {
    this.sendData(JSON.stringify({ type: "video", on: this.state.get().cameraOn ? "1" : "0" }));
  }

  private handleVideoPacket(text: string): boolean {
    try {
      const p = JSON.parse(text);
      if (p?.type !== "video") return false;
      this.state.set((s) => ({ ...s, remoteVideoOn: p.on === "1" }));
      return true;
    } catch { return false; }
  }

  private async onSignal(sig: SignalRow) {
    const pc = this.pc;
    if (!pc) return;
    try {
      if (sig.type === "offer" && sig.sdp && !this.hasRemote) {
        await pc.setRemoteDescription({ type: "offer", sdp: sig.sdp });
        await this.flushCandidates();
        await this.attachToOffer();
        const answer = await pc.createAnswer();
        await pc.setLocalDescription(answer);
        await this.signaling.sendSdp(sig.callId, "answer", answer.sdp ?? "");
      } else if (sig.type === "answer" && sig.sdp && !this.hasRemote) {
        await pc.setRemoteDescription({ type: "answer", sdp: sig.sdp });
        await this.flushCandidates();
      } else if (sig.type === "iceCandidate" && sig.candidate) {
        const c: RTCIceCandidateInit = { candidate: sig.candidate, sdpMLineIndex: sig.sdpMLineIndex ?? 0, sdpMid: sig.sdpMid || null };
        if (this.hasRemote) await pc.addIceCandidate(c).catch(() => {});
        else this.pendingCandidates.push(c);
      } else if (sig.type === "callEnd") {
        this.finish("ended");
      }
    } catch (e) {
      this.finish("failed", errorText(e));
    }
  }

  private async flushCandidates() {
    this.hasRemote = true;
    const queued = this.pendingCandidates.splice(0);
    for (const c of queued) await this.pc?.addIceCandidate(c).catch(() => {});
  }

  private onCallUpdate(call: CallRow) {
    const s = this.state.get();
    if (s.call?.id !== call.id) return;
    if (["rejected", "ended", "missed"].includes(call.status)) {
      const unanswered = s.direction === "outgoing" && !s.connectedAt;
      if (this.busy) this.finish("ended", null, unanswered && call.status === "rejected" ? "declined" : unanswered && call.status === "missed" ? "noAnswer" : null);
    } else if (call.status === "answered" && s.status === "calling") {
      this.clearRing();
      this.state.set((p) => ({ ...p, status: "connecting" }));
    }
  }

  private connectionLost() {
    const s = this.state.get();
    if (!this.busy) return;
    if (s.call) void this.signaling.endIfOpen(s.call.id); // or it stays "answered" forever, with no length in the history
    this.finish("failed", s.connectedAt ? "The call was cut off." : "The call couldn't connect on this network.");
  }

  private clearLost() { if (this.lostTimer) clearTimeout(this.lostTimer); this.lostTimer = null; }
  private clearRing() { if (this.ringTimer) clearTimeout(this.ringTimer); this.ringTimer = null; }

  private finish(status: "ended" | "failed", error: string | null = null, outcome: CallState["outcome"] = null) {
    this.attempt++;
    this.clearRing(); this.clearLost();
    this.subs.splice(0).forEach((u) => u());
    this.channel?.close();
    this.pc?.close();
    this.state.get().localStream?.getTracks().forEach((t) => t.stop());
    this.videoTrack?.stop();
    if (this.remoteAudio) { this.remoteAudio.srcObject = null; this.remoteAudio.volume = 1; }
    this.pc = null; this.channel = null; this.audioTrack = null; this.videoTrack = null;
    this.pendingCandidates = []; this.hasRemote = false;
    this.state.set((s) => ({ ...s, status, error, outcome, localStream: null, remoteStream: null }));
    this.events.emit("ended", status);
    // Show "Call ended" briefly, then go idle (unless a new call started).
    setTimeout(() => { if (this.state.get().status === status) this.state.set(IDLE); }, error || outcome ? 3500 : 1500);
  }
}

const stopAll = (s: MediaStream) => s.getTracks().forEach((t) => t.stop());

function errorText(e: unknown): string {
  const name = (e as { name?: string })?.name;
  if (name === "NotAllowedError") return "Allow microphone (and camera) access in your browser to call.";
  if (name === "NotFoundError") return "No microphone or camera was found.";
  return (e as { message?: string })?.message ?? "The call couldn't be started.";
}
