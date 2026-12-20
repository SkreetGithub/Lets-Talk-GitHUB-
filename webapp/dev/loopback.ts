// Dev-only test (not part of the app build): two CallEngines in one page, joined by an
// in-memory copy of the Supabase signaling tables. Exercises the real WebRTC path:
// offer/answer, ICE, the "subtitles" data channel, the video packet, and live-translation
// "lang"/"subtitle" packets. Run: npx vite, then open /dev/loopback.html (Playwright does this).
import { CallEngine } from "../src/core/calls/callEngine";
import { LiveTranslationSession, type SpeechToText } from "../src/core/calls/liveTranslation";
import type { CallRow, SignalRow } from "../src/core/types";

type Watcher<T> = (x: T) => void;
const calls = new Map<string, CallRow>();
const signals: SignalRow[] = [];
const incoming = new Map<string, Watcher<CallRow>>();
const callWatchers: { id: string; fn: Watcher<CallRow> }[] = [];
const signalWatchers: { id: string; me: string; seen: Set<string>; fn: Watcher<SignalRow> }[] = [];
let n = 0;

function hub(me: string) {
  const update = (id: string, patch: Partial<CallRow>) => {
    const c = { ...calls.get(id)!, ...patch }; calls.set(id, c);
    callWatchers.filter((w) => w.id === id).forEach((w) => setTimeout(() => w.fn(c), 5));
  };
  const pushSignal = (s: Omit<SignalRow, "id" | "timestamp" | "senderId">) => {
    const row = { ...s, id: String(++n), senderId: me, timestamp: new Date().toISOString() } as SignalRow;
    signals.push(row);
    signalWatchers.filter((w) => w.id === row.callId && w.me !== me).forEach((w) => setTimeout(() => w.fn(row), 20));
  };
  return {
    async createCall(callee: string, isVideo: boolean) {
      const c: CallRow = { id: "call-" + ++n, callerId: me, calleeId: callee, isVideo, status: "initiated", createdAt: new Date().toISOString(), participants: [me, callee], answeredAt: null, endedAt: null };
      calls.set(c.id, c);
      setTimeout(() => incoming.get(callee)?.(c), 50);
      return c;
    },
    answer: async (id: string, isVideo: boolean) => update(id, { status: "answered", isVideo }),
    end: async (id: string) => update(id, { status: "ended" }),
    reject: async (id: string) => update(id, { status: "rejected" }),
    markMissed: async (id: string) => update(id, { status: "missed" }),
    sendSdp: async (callId: string, type: "offer" | "answer", sdp: string) => pushSignal({ callId, type, sdp, candidate: null, sdpMLineIndex: null, sdpMid: null }),
    sendCandidate: async (callId: string, c: RTCIceCandidate) => pushSignal({ callId, type: "iceCandidate", sdp: null, candidate: c.candidate, sdpMLineIndex: c.sdpMLineIndex ?? 0, sdpMid: c.sdpMid ?? "" }),
    watchIncoming(fn: Watcher<CallRow>) { incoming.set(me, fn); return () => incoming.delete(me); },
    watchCall(id: string, fn: Watcher<CallRow>) { const w = { id, fn }; callWatchers.push(w); return () => { callWatchers.splice(callWatchers.indexOf(w), 1); }; },
    watchSignals(id: string, fn: Watcher<SignalRow>) {
      const w = { id, me, seen: new Set<string>(), fn };
      signalWatchers.push(w);
      // Deliver what's already there (the callee joins after the offer was written), like a poll would.
      signals.filter((s) => s.callId === id && s.senderId !== me).forEach((s) => setTimeout(() => fn(s), 10));
      return () => { signalWatchers.splice(signalWatchers.indexOf(w), 1); };
    },
  };
}

const backend = {
  turnCredentials: async () => ({ iceServers: [], ttl: 0 }),
  sendVoipPush: async () => ({}),
  translate: async (text: string, _s: string | null, target: string) => ({ translatedText: `[${target}] ${text}`, detectedLanguage: null }),
  speak: async () => { throw new Error("no tts in test"); },
};

class FakeStt implements SpeechToText {
  supported = true;
  onText: ((t: string) => void) | null = null;
  start(_l: string, onText: (t: string) => void) { this.onText = onText; }
  stop() { this.onText = null; }
}

const log = (s: string) => { (document.getElementById("log")!).textContent += "\n" + s; };
const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));
async function until(label: string, fn: () => boolean, ms = 15000) {
  const t0 = Date.now();
  while (!fn()) { if (Date.now() - t0 > ms) throw new Error("timeout: " + label); await wait(50); }
  log("ok  " + label);
}

async function main() {
  const A = new CallEngine(hub("alice") as never, backend as never, () => "Alice");
  const B = new CallEngine(hub("bob") as never, backend as never, () => "Bob");
  const sttA = new FakeStt(), sttB = new FakeStt();
  const LA = new LiveTranslationSession(A, backend as never, () => "female-2", sttA);
  const LB = new LiveTranslationSession(B, backend as never, () => "male-3", sttB);
  LA.setMyLanguage("en"); LB.setMyLanguage("es");
  LA.setSpeakAloud(false); LB.setSpeakAloud(false);
  A.listenForIncoming(); B.listenForIncoming();

  await A.startCall("bob", false);
  await until("bob rings", () => B.state.get().status === "incoming");
  await B.answer(false);
  await until("alice connected", () => A.state.get().status === "connected");
  await until("bob connected", () => B.state.get().status === "connected");
  await until("bob receives alice's audio track", () => (B.state.get().remoteStream?.getAudioTracks().length ?? 0) > 0);

  LA.start(); LB.start();
  await until("alice learns bob speaks Spanish (lang packet)", () => LA.state.get().peerLanguage?.code === "es");
  await until("bob learns alice speaks English", () => LB.state.get().peerLanguage?.code === "en");
  sttA.onText?.("hello there");
  await until("bob sees translated subtitle", () => LB.state.get().subtitle === "[es] hello there");
  sttB.onText?.("hola amiga");
  await until("alice sees translated subtitle", () => LA.state.get().subtitle === "[en] hola amiga");

  await A.setCamera(true);
  await until("bob told alice's camera is on (video packet)", () => B.state.get().remoteVideoOn === true);
  await until("bob receives alice's video track", () => (B.state.get().remoteStream?.getVideoTracks().length ?? 0) > 0);

  await A.hangUp();
  await until("bob's call ends when alice hangs up", () => ["ended", "idle"].includes(B.state.get().status));
  log("ALL PASSED");
  (window as unknown as { __done: string }).__done = "pass";
}
main().catch((e) => { log("FAILED " + e); (window as unknown as { __done: string }).__done = "fail: " + e; });
