// Dev-only: FOUR group-call engines in one page over an in-memory copy of the group tables
// (same rules as NOT_APPLIED_09_group_calls.sql). Real WebRTC mesh: offers from the newest
// joiner, simultaneous joins (glare tie-break), data channels, per-speaker translation,
// adaptive video limits, leaving. Run with scripts/group-loopback.mjs.
import { GroupCallEngine } from "../src/core/calls/groupEngine";
import { GroupTranslation } from "../src/core/calls/groupTranslation";
import type { GroupMember, GroupRoster, GroupSignal, GroupSignalingApi } from "../src/core/calls/groupSignaling";
import type { SpeechToText } from "../src/core/calls/liveTranslation";

type Call = { id: string; hostId: string; kind: "audio" | "video"; endedAt: string | null; members: GroupMember[] };
const calls = new Map<string, Call>();
const signals: GroupSignal[] = [];
const inviteWatchers = new Map<string, (r: GroupRoster) => void>();
let n = 0;
const roster = (c: Call): GroupRoster => ({ callId: c.id, hostId: c.hostId, kind: c.kind, endedAt: c.endedAt, members: c.members.map((m) => ({ ...m })) });
const now = () => new Date().toISOString();

function fakeSignaling(me: string): GroupSignalingApi {
  const ringInvited = (c: Call) => c.members.filter((m) => m.state === "invited").forEach((m) => setTimeout(() => inviteWatchers.get(m.userId)?.(roster(c)), 30));
  return {
    async createCall(invitees, kind) {
      if (invitees.length > 3) throw new Error("GROUP_FULL:4");
      const c: Call = { id: "G" + ++n, hostId: me, kind, endedAt: null, members: [{ userId: me, state: "joined", language: null, invitedAt: now(), joinedAt: now() }] };
      for (const u of invitees) c.members.push({ userId: u, state: "invited", language: null, invitedAt: now(), joinedAt: null });
      calls.set(c.id, c); ringInvited(c);
      return c.id;
    },
    async invite(callId, userId) {
      const c = calls.get(callId)!;
      if (c.members.filter((m) => ["invited", "ringing", "joined"].includes(m.state) && m.userId !== userId).length >= 4) throw new Error("GROUP_FULL:4");
      const ex = c.members.find((m) => m.userId === userId);
      if (ex) ex.state = "invited"; else c.members.push({ userId, state: "invited", language: null, invitedAt: now(), joinedAt: null });
      ringInvited(c);
    },
    async setState(callId, state) {
      const c = calls.get(callId)!;
      if (state === "joined" && c.members.filter((m) => m.state === "joined" && m.userId !== me).length >= 4) throw new Error("GROUP_FULL:4");
      const m = c.members.find((x) => x.userId === me)!;
      m.state = state; if (state === "joined") m.joinedAt = now();
      if (!c.members.some((x) => x.state === "joined" || x.state === "invited" || x.state === "ringing")) { c.endedAt = now(); return "ended"; }
      return "active";
    },
    async supported(ids) { return ids; },
    async roster(callId) { const c = calls.get(callId); return c ? roster(c) : null; },
    watchIncoming(fn) { inviteWatchers.set(me, fn); return () => inviteWatchers.delete(me); },
    watchRoster(callId, fn) { const t = setInterval(() => { const c = calls.get(callId); if (c) fn(roster(c)); }, 300); return () => clearInterval(t); },
    async send(s) { signals.push({ ...s, id: String(++n), fromId: me }); },
    watchSignals(callId, fn) {
      const seen = new Set<string>();
      const t = setInterval(() => {
        const fresh = signals.filter((s) => s.callId === callId && s.toId === me && !seen.has(s.id));
        fresh.forEach((s) => seen.add(s.id));
        [...fresh.filter((s) => s.type !== "iceCandidate"), ...fresh.filter((s) => s.type === "iceCandidate")].forEach(fn);
      }, 100);
      return () => clearInterval(t);
    },
    async ring() {},
  };
}

class NoStt implements SpeechToText { supported = true; start() {} stop() {} }
const backend = {
  translate: async (text: string, _s: string | null, target: string) => ({ translatedText: `[${target}] ${text}`, detectedLanguage: null }),
  speak: async () => { throw new Error("no tts"); },
};

const log = (s: string) => { document.getElementById("log")!.textContent += "\n" + s; };
const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));
async function until(label: string, fn: () => boolean, ms = 20000) {
  const t0 = Date.now();
  while (!fn()) { if (Date.now() - t0 > ms) throw new Error("timeout: " + label + " " + debug()); await wait(50); }
  log("ok  " + label);
}

let debug = () => "";
const people = { alice: "en", bob: "es", carol: "ja", dave: "en" } as const;
type Name = keyof typeof people;

async function main() {
  const E = {} as Record<Name, GroupCallEngine>;
  const T = {} as Record<Name, GroupTranslation>;
  for (const name of Object.keys(people) as Name[]) {
    E[name] = new GroupCallEngine({ signaling: fakeSignaling(name), me: () => name, myLanguage: () => people[name], iceServers: async () => [], otherCallBusy: () => false });
    T[name] = new GroupTranslation(E[name], backend as never, new NoStt(), { language: () => people[name], locale: () => "en-US", voice: () => null, name: () => name });
    T[name].setSpeakAloud(false);
    E[name].listenForInvites();
  }
  debug = () => JSON.stringify(Object.fromEntries((Object.keys(people) as Name[]).map((x) => [x, Object.fromEntries(Object.values(E[x].state.get().peers).map((p) => [p.userId, p.status]))])));
  const connected = (x: Name) => Object.values(E[x].state.get().peers).filter((p) => p.status === "connected").length;

  await E.alice.start(["bob", "carol"], true);
  await until("bob and carol ring", () => E.bob.state.get().status === "incoming" && E.carol.state.get().status === "incoming");
  await Promise.all([E.bob.accept(true), E.carol.accept(true)]); // simultaneous joins → glare tie-break
  await until("3-way mesh: everyone has 2 connected peers", () => (["alice", "bob", "carol"] as Name[]).every((x) => connected(x) === 2));

  await E.alice.invite("dave");
  await until("dave rings", () => E.dave.state.get().status === "incoming");
  await E.dave.accept(true);
  await until("4-way mesh: everyone has 3 connected peers (6 links)", () => (Object.keys(people) as Name[]).every((x) => connected(x) === 3));
  await until("dave receives video from all 3", () => Object.values(E.dave.state.get().peers).every((p) => (p.stream?.getVideoTracks().length ?? 0) > 0));

  let full = "";
  try { await E.bob.invite("erin"); } catch (e) { full = String(e); }
  if (!/GROUP_FULL/.test(full)) throw new Error("5th person was not refused"); else log("ok  5th person refused (GROUP_FULL)");

  const limits = await E.alice.videoLimits();
  if (!limits.length || !limits.every((l) => l.maxBitrate === 500_000 && l.maxFramerate === 15)) throw new Error("video limits not applied: " + JSON.stringify(limits));
  log("ok  4 people → video capped at 500 kbps / 15 fps per peer");

  for (const x of Object.keys(people) as Name[]) T[x].start();
  await wait(300);
  T.alice.simulateSpeech("hello everyone");
  await until("bob sees alice in Spanish", () => T.bob.state.get().lines.alice?.text === "[es] hello everyone");
  await until("carol sees alice in Japanese", () => T.carol.state.get().lines.alice?.text === "[ja] hello everyone");
  await until("dave (English) sees alice untranslated", () => T.dave.state.get().lines.alice?.text === "hello everyone");
  T.carol.simulateSpeech("konnichiwa");
  await until("alice sees carol's line separately", () => T.alice.state.get().lines.carol?.text === "[en] konnichiwa" && !T.alice.state.get().lines.alice);

  await E.alice.setCamera(false);
  await until("others see alice's camera off", () => E.bob.state.get().peers.alice?.videoOn === false);

  await E.bob.leave();
  await until("bob's links close for everyone", () => (["alice", "carol", "dave"] as Name[]).every((x) => !E[x].state.get().peers.bob && connected(x) === 2));
  await E.alice.leave(); await E.carol.leave();
  await until("dave alone → call ends", () => ["ended", "idle"].includes(E.dave.state.get().status), 15000);
  log("ALL PASSED");
  (window as unknown as { __done: string }).__done = "pass";
}
main().catch((e) => { log("FAILED " + e); (window as unknown as { __done: string }).__done = "fail: " + e; });
