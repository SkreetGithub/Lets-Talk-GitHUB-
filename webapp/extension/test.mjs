// The extension in real Chrome, in its real side panel, against the same private throwaway backend as `npm run e2e`.
// Ana uses the side panel, Ben uses the website. Nothing here reaches the internet.
//   node extension/test.mjs          (from webapp/; add E2E_SHOTS=folder to keep pictures)
import { execFileSync } from "node:child_process";
import crypto from "node:crypto";
import { mkdirSync, mkdtempSync, readFileSync, rmSync } from "node:fs";
import http from "node:http";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { openApp } from "../e2e/lib.mjs";
const { chromium } = createRequire(import.meta.url)("playwright");

const here = dirname(fileURLToPath(import.meta.url)), work = mkdtempSync(join(tmpdir(), "lettalk-ext-")), dist = join(work, "dist");
const shots = process.env.E2E_SHOTS; if (shots) mkdirSync(shots, { recursive: true });
let s; // the backend, started below

// ---- in front of the backend: the two sign-in routes it doesn't have (Google, and the link in a reset email), with the real PKCE rule
const codes = new Map(), mails = [], newPasswords = []; let google = null, asked = 0;
const front = http.createServer(async (q, r) => {
  const chunks = []; for await (const c of q) chunks.push(c);
  const raw = Buffer.concat(chunks), url = new URL(q.url, "http://x"), p = url.searchParams; asked++;
  if (q.method === "OPTIONS") { r.writeHead(200, { "access-control-allow-origin": "*", "access-control-allow-headers": "*, authorization", "access-control-allow-methods": "*" }); return r.end(); }
  const send = (code, body) => { r.writeHead(code, { "access-control-allow-origin": "*", "access-control-allow-headers": "*, authorization", "content-type": "application/json" }); r.end(JSON.stringify(body)); };
  const back = (to, challenge, who, kind) => { const code = crypto.randomUUID(); codes.set(code, { challenge, who, kind }); r.writeHead(302, { location: `${to}?code=${code}` }); r.end(); };
  if (url.pathname === "/auth/v1/authorize") return back(p.get("redirect_to"), p.get("code_challenge"), google);
  if (url.pathname === "/auth/v1/verify") { const m = mails[Number(p.get("mail"))]; return back(m.to, m.challenge, m.who, "recovery"); }
  if (url.pathname === "/auth/v1/recover" && q.method === "POST") { const b = JSON.parse(raw); mails.push({ to: p.get("redirect_to"), challenge: b.code_challenge, who: b.email }); return send(200, {}); }
  if (url.pathname === "/auth/v1/user" && q.method === "PUT") newPasswords.push(JSON.parse(raw).password);
  if (url.pathname === "/auth/v1/token" && p.get("grant_type") === "pkce") {
    const b = JSON.parse(raw), c = codes.get(b.auth_code); codes.delete(b.auth_code);
    if (!c || crypto.createHash("sha256").update(b.code_verifier).digest("base64url") !== c.challenge) return send(400, { code: "bad_code_verifier", msg: "code challenge does not match" });
    const x = await fetch(`${s.url}/auth/v1/token?grant_type=password`, { method: "POST", body: JSON.stringify(c.who === google ? google : { email: c.who, password: ana.password }) }); return send(x.status, await x.json());
  }
  const x = await fetch(s.url + q.url, { method: q.method, headers: Object.fromEntries(Object.entries(q.headers).filter(([k]) => !["host", "connection", "content-length", "transfer-encoding"].includes(k))), body: raw.length ? raw : undefined }).catch(() => null);
  if (!x) return r.destroy();
  const out = Buffer.from(await x.arrayBuffer()), h = Object.fromEntries(x.headers); delete h["content-length"]; delete h["content-encoding"]; delete h["transfer-encoding"]; delete h.connection;
  r.writeHead(x.status, h); r.end(out);
});
await new Promise((k) => front.listen(0, "127.0.0.1", k));
const api = `http://127.0.0.1:${front.address().port}`;
const app = await openApp({ env: { VITE_SUPABASE_URL: api } }); s = app.s;
const { base, people, person, step, ok, until, nav, row, bubble, signUp, finish } = app;
// Somebody's webmail, and a site that tries to misuse us. "localhost" is another site than 127.0.0.1.
const web = http.createServer((q, r) => { r.writeHead(200, { "content-type": "text/html" }); r.end(q.url.startsWith("/mail/") ? `<a target="_blank" rel="noopener noreferrer" href="${api}/auth/v1/verify?mail=${q.url.slice(6)}">Reset your password</a>` : `<iframe src="chrome-extension://${id}/signin.html"></iframe><iframe src="chrome-extension://${id}/panel.html"></iframe>`); });
await new Promise((k) => web.listen(0, "127.0.0.1", k));
const other = `http://localhost:${web.address().port}`;

execFileSync("npx", ["vite", "build", "--config", "extension/vite.config.ts", "--outDir", dist, "--logLevel", "error"], { cwd: join(here, ".."), stdio: "inherit", env: { ...process.env, VITE_SUPABASE_URL: api, VITE_SUPABASE_ANON_KEY: s.anonKey } });
const chrome = await chromium.launchPersistentContext(join(work, "profile"), { channel: "chromium", viewport: null, locale: "en-US", args: [`--disable-extensions-except=${dist}`, `--load-extension=${dist}`, "--window-size=1280,860", "--remote-debugging-port=0", "--use-fake-device-for-media-stream", "--autoplay-policy=no-user-gesture-required", "--disable-features=WebRtcHideLocalIpsWithMdns"] });
chrome.setDefaultTimeout(9000);
const sw = chrome.serviceWorkers()[0] ?? await chrome.waitForEvent("serviceworker"), id = sw.url().split("/")[2], origin = `chrome-extension://${id}`;
const port = readFileSync(join(work, "profile/DevToolsActivePort"), "utf8").split("\n")[0];
const contexts = (type) => sw.evaluate(async (t) => (await self.chrome.runtime.getContexts({ contextTypes: [t] })).length, type);
const tabs = () => chrome.pages().filter((p) => p.url().startsWith(origin));

/** Opens Chrome's own side panel and lets us work in it like in any page. */
async function openPanel() {
  const t = await chrome.newPage(); await t.goto(`${origin}/permission.html`); // any page of ours: Chrome wants a click before it opens a panel
  const x = await chrome.newCDPSession(t);
  await x.send("Runtime.evaluate", { expression: "chrome.windows.getCurrent().then((w) => chrome.sidePanel.open({ windowId: w.id }))", awaitPromise: true, userGesture: true });
  await until(() => contexts("SIDE_PANEL"), "the side panel didn't open"); await t.close();
  const b = await chromium.connectOverCDP(`http://127.0.0.1:${port}`);
  const page = await until(async () => { for (const p of b.contexts().flatMap((c) => c.pages())) if (p.url().startsWith(origin + "/panel.html") && await p.evaluate(async () => !(await window.chrome.tabs.getCurrent())).catch(() => false)) return p; }, "can't reach the side panel");
  page.setDefaultTimeout(9000); page.on("pageerror", (e) => errors.push(String(e))); page.on("console", (m) => { if (/Content Security Policy|Refused to/.test(m.text())) errors.push(m.text()); });
  // Test browsers can't recognize speech: window.say("…") plays the part of someone talking.
  await page.addInitScript(() => { window.webkitSpeechRecognition = window.SpeechRecognition = class { start() { window.__rec = this; } stop() { this.onend?.(); } abort() { if (window.__rec === this) window.__rec = null; } }; window.say = (t) => { if (!window.__rec) return false; const r = [{ transcript: t }]; r.isFinal = true; window.__rec.onresult({ results: [r] }); return true; }; });
  await page.reload();
  return page;
}
const errors = [], ana = { email: `ana.${Date.now()}@example.test`, password: "a-made-up-password" };
const shot = async (p, n) => { if (shots) await p.screenshot({ path: join(shots, n + ".png") }); };
const tab = (i) => ana.page.locator(".tabbar button").nth(i).click(); // chats, calls, contacts, translator, settings
const badge = () => sw.evaluate(() => self.chrome.action.getBadgeText({}));
const setMic = async (setting) => { const x = await chrome.newCDPSession(chrome.pages()[0]); for (const name of ["microphone", "camera"]) await x.send("Browser.setPermission", { origin, permission: { name }, setting }); };

const ben = await person("ben", "es-ES");
try {
  await step("Chrome loads it with no complaint, and it asks for nothing beyond side panel, storage and notifications", async () => {
    const m = await sw.evaluate(() => self.chrome.runtime.getManifest()); ok(m.permissions.join() === "sidePanel,storage,notifications" && !m.host_permissions && !m.content_scripts, JSON.stringify(m.permissions));
    ok(m.description.startsWith("Translated calls"), "no store text"); ok(await sw.evaluate(async () => (await self.chrome.sidePanel.getPanelBehavior()).openPanelOnActionClick), "clicking the icon doesn't open the panel");
  });
  await step("The real side panel opens the app, in its narrow layout, with nothing cut off", async () => {
    ana.page = people.ana = await openPanel(); people.ana = { page: ana.page }; await ana.page.locator('input[type="email"]').waitFor(); await shot(ana.page, "ext-signin");
    const w = await ana.page.evaluate(() => [innerWidth, document.documentElement.scrollWidth]); ok(w[0] < 760, "not narrow: " + w[0]); ok(w[1] <= w[0], "wider than the panel: " + w);
  });
  await step("Sign up inside the panel, and get a number", async () => {
    await signUp({ ...ana, page: ana.page }, "Ana Rivers", ["Georgia", "404"]); Object.assign(ana, await row("select id, phone from profiles where email=$1", [ana.email])); ok(/^\(404\)/.test(ana.phone), "no number");
    await signUp(ben, "Ben Solano", ["Florida", "305"]); for (const w of [ana, ben]) await w.page.locator(".consent .btn.primary").click(); await shot(ana.page, "ext-chats");
  });
  await step("The sign-in is kept in the extension, not in web storage", async () => {
    ok(await ana.page.evaluate(async () => !localStorage.getItem("lettalk-auth") && Boolean((await window.chrome.storage.local.get("lettalk-auth"))["lettalk-auth"])), "wrong place");
  });
  await step("Microphone not allowed yet: the panel says so, and says when calls ring", async () => { const b = ana.page.locator("[data-testid=mic-bar]"); await b.waitFor(); ok(/only while this panel is open/.test(await b.innerText()), await b.innerText()); });
  await step("Add Ben and write to him; he gets it translated", async () => {
    await tab(2); await ana.page.locator(".head-actions .accent").click(); await ana.page.locator(".modal input").first().fill(ben.phone); await ana.page.locator(".modal .btn.primary").click(); await ana.page.locator(".contact-hero h2", { hasText: "Ben Solano" }).waitFor();
    await ana.page.locator(".action").first().click(); await ana.page.locator(".composer textarea").fill("See you at eight?"); await ana.page.keyboard.press("Enter");
    await ben.page.locator(".row", { hasText: "Ana Rivers" }).click(); await bubble(ben, "[es] See you at eight?").waitFor();
  });
  await step("Calling before the microphone is allowed opens the page that asks, and rings nobody", async () => {
    const n = (await row("select count(*) n from calls")).n, opened = chrome.waitForEvent("page"); await ana.page.locator(".chat-actions .icon-btn").first().click(); const p = await opened;
    await p.locator(".ask h1", { hasText: "Allow your microphone" }).waitFor(); await shot(p, "ext-permission"); await ana.page.locator(".call-error", { hasText: "Allow microphone" }).waitFor(); await shot(ana.page, "ext-mic-refused");
    ok((await row("select count(*) n from calls")).n === n, "it rang Ben"); await ana.page.locator(".call").waitFor({ state: "detached" }); ok(tabs().length === 1, "opened more than one tab: " + tabs().length);
  });
  await step("Refusing says how to undo it; allowing says done, and the bar in the panel goes away by itself", async () => {
    const p = tabs()[0]; await setMic("denied"); await p.locator(".btn.primary").click(); await p.locator("[data-state=refused]").waitFor();
    await setMic("granted"); await p.locator(".btn.primary").click(); await p.locator("[data-state=done]").waitFor(); await ana.page.locator("[data-testid=mic-bar]").waitFor({ state: "detached" }); await p.close();
  });
  await step("Unread messages show as a number on the icon, and it clears after reading", async () => {
    await tab(0).catch(() => {}); if (await ana.page.locator(".chat-head .icon-btn, .back").count()) await ana.page.locator(".back, .chat-head .icon-btn").first().click();
    await ben.page.locator(".composer textarea").fill("Claro que sí"); await ben.page.keyboard.press("Enter"); await until(async () => (await badge()) === "1", "no number on the icon"); await shot(ana.page, "ext-unread");
    await ana.page.locator(".row", { hasText: "Ben Solano" }).click(); await bubble(ana, "[en] Claro que sí").waitFor(); await until(async () => (await badge()) === "", "the number stayed");
  });
  const connected = (w) => until(() => w.page.locator(".call-status", { hasText: /^\d+:\d\d$/ }).count(), "never connected", 20000);
  await step("Video call from the panel: both see each other", async () => {
    await ana.page.locator(".chat-actions .icon-btn").nth(1).click(); await ben.page.locator(".round.accept").first().click();
    for (const w of [ana, ben]) await until(() => w.page.evaluate(() => { const v = document.querySelector(".remote-video"); return v && v.videoWidth > 0 && !v.classList.contains("hidden"); }), "no video from the other side", 20000);
  });
  await step("Subtitles both ways, and the translated voice plays in the panel", async () => {
    await until(() => ana.page.locator(".hearing").count(), "languages never exchanged"); await until(() => ben.page.locator(".hearing").count(), "languages never exchanged");
    await until(() => ana.page.evaluate(() => window.say("Can you hear me")), "not listening"); await ben.page.locator(".sub-main", { hasText: "[es] Can you hear me" }).waitFor(); await ben.page.waitForTimeout(3500);
    await ana.page.evaluate(() => { window.__played = 0; const p = HTMLMediaElement.prototype.play; HTMLMediaElement.prototype.play = function () { const r = p.call(this); if (this.src.startsWith("blob:")) r.then(() => window.__played++, () => {}); return r; }; });
    await until(() => ben.page.evaluate(() => window.say("Perfectamente")), "not listening"); await ana.page.locator(".sub-main", { hasText: "[en] Perfectamente" }).waitFor(); await until(() => ana.page.evaluate(() => window.__played), "the voice didn't play"); await shot(ana.page, "ext-call");
    ok(await ana.page.evaluate(() => { const c = document.querySelector(".call-controls").getBoundingClientRect(); return c.left >= 0 && c.right <= innerWidth && c.bottom <= innerHeight; }), "call buttons are cut off");
    ok(await ana.page.evaluate(() => { const r = document.createRange(); r.selectNodeContents(document.querySelector(".call-top h2")); const a = r.getBoundingClientRect(), b = document.querySelector(".local-video").getBoundingClientRect(); return a.right <= b.left || a.top >= b.bottom; }), "my picture covers the name");
  });
  await step("Closing the panel in the middle of a call ends it for Ben within seconds", async () => {
    await connected(ben); await ana.page.close({ runBeforeUnload: false }); await ben.page.locator(".call").waitFor({ state: "detached", timeout: 8000 });
    const c = await row("select status, ended_at from calls order by created_at desc limit 1"); ok(c.status === "ended" && c.ended_at, "left open: " + c.status); await until(async () => !(await contexts("SIDE_PANEL")), "the panel is still there");
  });
  await step("Opening the panel again: still signed in, and Ben's call rings there and connects", async () => {
    ana.page = await openPanel(); people.ana = { page: ana.page }; await ana.page.locator(".shell").waitFor();
    await ben.page.locator(".chat-actions .icon-btn").first().click(); await ana.page.locator(".call-controls.incoming").waitFor(); await shot(ana.page, "ext-ringing"); await ana.page.locator(".round.accept").last().click(); await connected(ana); await ana.page.locator(".round.end").click(); await ben.page.locator(".call").waitFor({ state: "detached" });
  });
  await step("Settings › About doesn't offer to install what is already installed", async () => { await tab(4); await ana.page.locator("[data-page=about]").click(); await ana.page.locator("[data-testid=installed]").waitFor(); });
  await step("No internet: the panel says so, and recovers", async () => {
    await ana.page.context().setOffline(true).catch(() => {}); const x = await ana.page.context().newCDPSession(ana.page); await x.send("Network.enable"); await x.send("Network.emulateNetworkConditions", { offline: true, latency: 0, downloadThroughput: -1, uploadThroughput: -1 });
    await ana.page.locator(".offline-bar").waitFor(); await x.send("Network.emulateNetworkConditions", { offline: false, latency: 0, downloadThroughput: -1, uploadThroughput: -1 }); await ana.page.context().setOffline(false).catch(() => {}); await ana.page.locator(".offline-bar").waitFor({ state: "detached" });
  });
  const signOut = async () => { await ana.page.evaluate(() => window.chrome.storage.local.clear()); await ana.page.reload(); await ana.page.locator('input[type="email"]').waitFor(); };
  const newPassword = async (p, name) => { const f = p.locator('.modal input[autocomplete="new-password"]'); await f.waitFor(); await shot(p, name); await f.fill("a-newer-password"); await p.locator(".modal .btn.primary").click(); };
  await step("Forgot password: the link in the email opens from another site, asks for a new password, and closes itself when done", async () => {
    await signOut(); await ana.page.locator(".auth-links .link").first().click(); await ana.page.locator('input[type="email"]').fill(ana.email); await ana.page.locator("form button.primary").click(); await until(() => mails.length, "no email");
    ok(mails[0].to === `${origin}/signin.html`, "the link goes to " + mails[0].to); const m = await chrome.newPage(); await m.goto(other + "/mail/0"); const opened = chrome.waitForEvent("page"); await m.locator("a").click();
    await newPassword(await opened, "ext-new-password"); await until(() => newPasswords[0] === "a-newer-password", "it wasn't sent"); await ana.page.locator(".shell").waitFor(); await until(() => !tabs().length, "the extra tab stayed open"); await m.close();
  });
  await step("Forgot password on the website asks for a new password too", async () => {
    const p = ben.page; await p.evaluate(() => localStorage.clear()); await p.goto(base); await p.locator(".auth-links .link").first().click(); await p.locator('input[type="email"]').fill(ben.email); await p.locator("form button.primary").click(); await until(() => mails[1], "no email");
    await p.goto(`${api}/auth/v1/verify?mail=1`); await newPassword(p, "web-new-password"); await until(() => newPasswords.length === 2, "it wasn't sent"); await p.locator(".modal").waitFor({ state: "detached" });
    await p.reload(); await p.locator(".shell").waitFor(); await p.waitForTimeout(1500); ok(!(await p.locator(".modal").count()), "it asked again after a restart");
  });
  await step("Google: opens in a tab, and the panel is signed in when it comes back", async () => {
    await signOut(); google = { email: ana.email, password: ana.password }; await ana.page.locator(".btn.google").click(); await ana.page.locator(".shell").waitFor(); await until(() => !tabs().length, "the extra tab stayed open");
  });
  await step("A sign-in link somebody else made does nothing", async () => {
    await signOut(); const code = "made-by-an-attacker"; codes.set(code, { challenge: "x", who: ben.email }); const p = await chrome.newPage(); await p.goto(`${origin}/signin.html?code=${code}&evil=1`);
    await p.locator('input[type="email"]').waitFor(); await p.waitForTimeout(1500); ok(p.url() === origin + "/panel.html", "address still holds the code: " + p.url()); ok(await ana.page.locator(".shell").count() === 0 && await p.locator(".shell").count() === 0, "somebody got signed in"); await p.close();
  });
  await step("Another site can't put the extension in a frame", async () => {
    const p = await chrome.newPage(); await p.goto(other + "/frame"); await p.waitForTimeout(800); for (const f of p.frames().slice(1)) ok(!(await f.locator("#root").count().catch(() => 0)), "it loaded in a frame: " + f.url()); await p.close();
  });
  await step("Arabic runs right to left in the panel and on the permission page", async () => {
    await ana.page.evaluate(() => window.chrome.storage.local.set({ "lettalk.prefs.v1": JSON.stringify({ language: "ar", theme: "dark" }) })); await ana.page.reload(); await ana.page.locator("form").waitFor(); ok(await ana.page.locator("html").getAttribute("dir") === "rtl", "panel"); await shot(ana.page, "ext-arabic-dark");
    await setMic("prompt"); const p = await chrome.newPage(); await p.goto(origin + "/permission.html"); await p.locator("h1", { hasText: "الميكروفون" }).waitFor(); ok(await p.locator("html").getAttribute("dir") === "rtl", "page"); await p.close();
  });
  await step("No errors in the panel, and nothing was blocked by its own safety rules", async () => { ok(!errors.length, errors.slice(0, 3).join(" | ")); ok(asked > 20, "the panel never used the server"); });
} finally {
  await chrome.close().catch(() => {}); front.closeAllConnections(); front.close(); web.closeAllConnections(); web.close(); rmSync(work, { recursive: true, force: true });
  await finish();
}
