// What live translation really sends to Google, measured on the app's own code (no network, no keys).
// A pretend recognizer "hears" a script at normal talking speed; a pretend server counts letters and requests.
//   node scripts/translation-cost.mjs
import { build } from "esbuild";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const dir = mkdtempSync(join(tmpdir(), "lt-cost-"));
await build({ stdin: { contents: `export * from "./src/core/calls/liveTranslation"; export * from "./src/core/calls/groupTranslation"; export { Emitter } from "./src/core/util"; export * from "./src/core/calls/newWords";`, resolveDir: process.cwd(), loader: "ts" },
  bundle: true, format: "esm", platform: "neutral", mainFields: ["module", "main"], outfile: join(dir, "m.mjs"), logLevel: "error" });
const { LiveTranslationSession, GroupTranslation, Emitter, newWords } = await import(pathToFileURL(join(dir, "m.mjs")).href);
rmSync(dir, { recursive: true });

// A clock we move by hand, so a ten-minute call takes a moment.
let now = 1e12, id = 0; const timers = new Map(); const realTick = setImmediate;
Date.now = () => now;
globalThis.setTimeout = (fn, ms = 0) => { timers.set(++id, { at: now + ms, fn }); return id; };
globalThis.clearTimeout = (t) => { timers.delete(t); };
async function advance(ms) {
  const end = now + ms;
  for (;;) {
    let k, best; for (const [i, t] of timers) if (t.at <= end && (!best || t.at < best.at)) { k = i; best = t; }
    if (!best) break;
    timers.delete(k); now = Math.max(now, best.at); best.fn(); await new Promise((r) => realTick(r));
  }
  now = end; await new Promise((r) => realTick(r));
}

// Ordinary family-call talk. "|" is a pause for breath (1 second).
const SCRIPT = `hi mom how are you doing today | I wanted to tell you about the new apartment | it has two bedrooms and a small kitchen |
the kids start school on Monday and they are really excited about it | I bought them new shoes and a backpack each |
can you come visit us in the spring | we can pick you up at the airport and you can stay as long as you like |
grandpa said he is feeling much better now | the doctor told him to walk every day |
what are you cooking for dinner tonight | I miss your soup so much | please send me the recipe when you have time | I love you and I will call you again tomorrow`
  .replace(/\s+/g, " ").split("|").map((s) => s.trim().split(" "));

/** fix: 0 = the recognizer never changes a word, n = it changes a word in the last phrase after every nth pause. */
async function run({ minutes = 10, fix = 0, group = 0 }) {
  const sent = { requests: 0, letters: 0, voiced: 0 }; let spoken = 0, words = 0;
  const stt = { supported: true, cb: null, text: [], since: 0,
    start(_l, cb, end) { this.cb = cb; this.end = end; this.text = []; this.since = now; }, stop() { this.cb = null; } };
  const engine = () => ({ events: new Emitter(), sendData() {}, setRemoteVolume() {}, broadcast() {}, sendTo() {}, setPeerVolume() {} });
  const backend = { translate: async (t) => { sent.requests++; sent.letters += [...t].length; return { translatedText: t }; }, speak: async () => { throw new Error("none"); } };
  let session;
  if (!group) {
    const e = engine(); e.sendData = (j) => { const p = JSON.parse(j); if (p.type === "subtitle") sent.voiced += [...p.translated].length; };
    session = new LiveTranslationSession(e, backend, () => "female-1", stt);
    session.start(); session.handleIncoming(JSON.stringify({ type: "lang", lang: "es" }));
  } else {
    // One person talks, each of the others translates into their own language.
    const e = engine(); const others = Array.from({ length: group - 1 }, () => { const o = engine();
      const g = new GroupTranslation(o, backend, { supported: false, start() {}, stop() {} }, { language: () => "es", locale: () => "es-ES", voice: () => null, name: () => "x" }); g.start(); return o; });
    e.broadcast = (j) => { const p = JSON.parse(j); if (p.type === "subtitle") sent.voiced += [...p.original].length * others.length; for (const o of others) o.events.emit("data", { from: "a", text: j }); };
    session = new GroupTranslation(e, backend, stt, { language: () => "en", locale: () => "en-US", voice: () => "female-1", name: () => "A" });
    session.start();
  }
  const begin = now; let line = 0, pauses = 0;
  while (now - begin < minutes * 60000) {
    for (const w of SCRIPT[line++ % SCRIPT.length]) { stt.text.push(w); spoken += w.length + 1; words++; stt.cb?.(stt.text.join(" ")); await advance(60000 / 175); }
    await advance(800);
    // After the pause the recognizer often settles on the final wording: a capital, a comma, or another word.
    if (fix && ++pauses % fix === 0 && stt.text.length > 2) { const i = stt.text.length - 2; stt.text[i] = stt.text[i] + ","; stt.cb?.(stt.text.join(" ")); }
    await advance(200);
    if (now - stt.since > 55000) { await advance(800); stt.end?.(); await advance(300); } // Chrome ends a session after about a minute
  }
  await advance(1000);
  const m = (now - begin) / 60000; session.stop?.(); timers.clear();
  const r = (x) => Math.round(x / m);
  return { wordsPerMin: r(words), spoken: r(spoken), translated: r(sent.letters), voiced: r(sent.voiced), requests: +(sent.requests / m).toFixed(1), times: +(sent.letters / spoken).toFixed(2) };
}

// What has been sent, what the recognizer says now, what must still go out.
const CASES = [
  ["", "hello there", "hello there"], ["hello", "hello there", "there"], ["hello there", "Hello, there.", ""],
  ["I went to the stork", "I went to the store yesterday", "store yesterday"], ["one two three", "one two", ""],
  ["dont go", "Don't go home", "home"], ["今日は", "今日は、元気です", "元気です"], ["안녕하세요 엄마", "안녕하세요, 엄마 보고 싶어요", "보고 싶어요"],
  ["كيف حالك", "كيف حالك؟ أنا بخير", "أنا بخير"], ["मैं ठीक हूँ", "मैं ठीक हूँ। आप कैसे हैं", "आप कैसे हैं"],
];
let wrong = 0;
for (const [a, b, want] of CASES) { const got = newWords(a, b); if (got !== want) { wrong++; console.log("FAIL", JSON.stringify([a, b]), "gave", JSON.stringify(got), "wanted", JSON.stringify(want)); } }
console.log(`New words only: ${CASES.length - wrong} of ${CASES.length}`);

const rows = {
  "1:1, words never change": await run({}),
  "1:1, change after every 4th pause": await run({ fix: 4 }),
  "1:1, change after every pause": await run({ fix: 1 }),
  "4 people, words never change": await run({ group: 4 }),
  "4 people, change after every pause": await run({ group: 4, fix: 1 }),
};
console.log("Per minute in which one person talks without stopping:"); console.table(rows);
const limit = Number(process.env.MAX_TIMES ?? 1.25);
const bad = Object.entries(rows).filter(([k, v]) => v.times / (k.startsWith("4") ? 3 : 1) > limit);
for (const [k, v] of bad) console.log(`FAIL ${k}: ${v.times} times the spoken letters are sent`);
const ok = !bad.length && !wrong; console.log(ok ? "PASS" : "FAIL"); process.exitCode = ok ? 0 : 1;
