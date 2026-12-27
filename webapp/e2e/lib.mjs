// Test only: starts the private backend, builds the app against it, and opens browser windows for made-up people.
// Used by flow.mjs (one-to-one) and group.mjs (group calls).
import { execFileSync } from "node:child_process";
import { createReadStream, existsSync, mkdirSync, mkdtempSync, rmSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, extname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { createRequire } from "node:module";
import { startServer } from "./server.mjs";
const { chromium } = createRequire(import.meta.url)("playwright");


export async function openApp({ extraSql = [], env = {} } = {}) {
const web = join(dirname(fileURLToPath(import.meta.url)), "..");
const shots = process.env.E2E_SHOTS; if (shots) mkdirSync(shots, { recursive: true });
const s = await startServer({ extraSql });

// The real production build, pointed at the private backend.
const dist = mkdtempSync(join(tmpdir(), "lettalk-dist-"));
execFileSync("npx", ["vite", "build", "--outDir", dist, "--emptyOutDir", "--logLevel", "error"], { cwd: web, stdio: "inherit", env: { ...process.env, VITE_SUPABASE_URL: s.url, VITE_SUPABASE_ANON_KEY: s.anonKey, ...env } });
const types = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".png": "image/png", ".webmanifest": "application/manifest+json" };
const site = http.createServer((q, r) => {
  const p = new URL(q.url, "http://x").pathname; let f = join(dist, p); if (p === "/" || !existsSync(f)) f = join(dist, "index.html");
  r.writeHead(200, { "content-type": types[extname(f)] ?? "application/octet-stream" }); createReadStream(f).pipe(r);
});
await new Promise((k) => site.listen(0, "127.0.0.1", k));
const base = `http://localhost:${site.address().port}`;

const browser = await chromium.launch({ args: ["--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream", "--autoplay-policy=no-user-gesture-required", "--disable-features=WebRtcHideLocalIpsWithMdns"] });
let pass = 0; const failed = [];
async function step(name, fn) {
  try { await fn(); pass++; console.log("PASS  " + name); }
  catch (e) {
    failed.push(name); console.log("FAIL  " + name + "\n      " + String(e.message ?? e).split("\n").slice(0, 6).join("\n      "));
    for (const [n, p] of Object.entries(people)) await p.page.screenshot({ path: join(shots ?? tmpdir(), `FAILED-${failed.length}-${n}.png`) }).catch(() => {});
  }
}
const ok = (cond, msg) => { if (!cond) throw new Error(msg); };
async function until(fn, msg, ms = 12000) {
  const end = Date.now() + ms; let last;
  while (Date.now() < end) { last = await fn(); if (last) return last; await new Promise((r) => setTimeout(r, 150)); }
  throw new Error("waited too long: " + msg);
}
const people = {};
async function person(key, lang, opts = {}) {
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 800 }, locale: lang, permissions: opts.permissions ?? ["microphone", "camera", "geolocation", "notifications", "clipboard-read", "clipboard-write"], geolocation: { latitude: 33.75, longitude: -84.39 } });
  await ctx.addInitScript(() => {
    // Headless browsers can't recognize speech. window.say("…") plays the part of someone talking.
    window.webkitSpeechRecognition = window.SpeechRecognition = class { start() { window.__rec = this; } stop() { this.onend?.(); } abort() { if (window.__rec === this) window.__rec = null; } };
    window.say = (text) => { if (!window.__rec) return false; const r = [{ transcript: text }]; r.isFinal = true; window.__rec.onresult({ results: [r] }); return true; };
    window.__notes = []; window.__beeps = 0;
    const beep = OscillatorNode.prototype.start; OscillatorNode.prototype.start = function (...a) { window.__beeps++; return beep.apply(this, a); };
    window.Notification = class { constructor(title, o) { window.__notes.push({ title, body: o?.body }); } close() {} static get permission() { return "granted"; } static requestPermission() { return Promise.resolve("granted"); } };
  });
  const page = await ctx.newPage(); const errors = [];
  page.on("pageerror", (e) => errors.push(String(e)));
  await page.goto(base);
  return (people[key] = { ctx, page, errors, email: `${key}.${Date.now()}@example.test`, password: "a-made-up-password" });
}
const shot = async (who, name) => { if (shots) await who.page.screenshot({ path: join(shots, name + ".png") }); };
const nav = (who, i) => who.page.locator(".rail-btn").nth(i).click(); // chats, calls, contacts, translator, settings
const settingsPage = async (who, icon) => { await nav(who, 4); await who.page.locator(".settings-row").nth(icon).click(); };
const row = async (sql, args) => (await s.sql(sql, args))[0];
const bubble = (who, text) => who.page.locator(".bubble", { hasText: text });
async function signUp(who, name, area) {
  const p = who.page;
  await p.locator(".auth-links .link").nth(1).click();
  await p.locator('input[autocomplete="name"]').fill(name);
  await p.locator('input[type="email"]').fill(who.email);
  const pw = p.locator('input[autocomplete="new-password"]'); await pw.nth(0).fill(who.password); await pw.nth(1).fill(who.password);
  await p.locator(".seg button").first().click();
  await p.locator("form button.primary").click();
  await p.locator("select").nth(0).selectOption(area[0]); await p.locator("select").nth(1).selectOption(area[1]);
  await p.locator(".number-option").first().click();
  await p.locator(".hold-btn").hover(); await p.mouse.down(); await p.locator(".number-card .btn.primary.block").waitFor({ timeout: 8000 }); await p.mouse.up();
  await p.locator(".number-card .btn.primary.block").click();
  await p.locator(".shell").waitFor();
  const tour = p.locator(".tour-tip"); await tour.waitFor({ timeout: 4000 }); await p.keyboard.press("Escape");
  Object.assign(who, await row("select id, phone from profiles where email=$1", [who.email]));
}
async function finish() {
  await browser.close(); site.close(); await s.stop(); rmSync(dist, { recursive: true, force: true });
  console.log(`\n${pass} of ${pass + failed.length} passed${failed.length ? "\nFailed: " + failed.join("; ") : ""}`);
  if (process.env.E2E_DEBUG) console.log(s.errors.slice(0, 40));
  process.exit(failed.length ? 1 : 0);
}
return { s, base, browser, people, person, step, ok, until, shot, nav, settingsPage, row, bubble, signUp, finish };
}
