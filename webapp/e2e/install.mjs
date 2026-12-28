// Installing Let Talk from the browser, in full Chrome: the finished build is served like a plain web host would,
// Chrome installs it for real, then we pull the plug, publish a "new version" and break things on purpose.
//   npm run e2e:install        (no database needed; add E2E_SHOTS=folder to keep pictures)
import { execFileSync } from "node:child_process";
import { appendFileSync, createReadStream, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import http from "node:http";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { dirname, extname, join } from "node:path";
import { fileURLToPath } from "node:url";
const { chromium } = createRequire(import.meta.url)("playwright");

const web = join(dirname(fileURLToPath(import.meta.url)), ".."), work = mkdtempSync(join(tmpdir(), "lettalk-install-"));
const shots = process.env.E2E_SHOTS; if (shots) mkdirSync(shots, { recursive: true });
// Version 2 is version 1 with one line of the program changed, so the file names change like in a real release.
const build = (name, extra) => {
  const src = join(web, "src/main.tsx"), before = readFileSync(src, "utf8");
  try { if (extra) appendFileSync(src, extra); execFileSync("npx", ["vite", "build", "--outDir", join(work, name), "--emptyOutDir", "--logLevel", "error"], { cwd: web, stdio: "inherit", env: { ...process.env, VITE_SUPABASE_URL: "http://localhost:1", VITE_SUPABASE_ANON_KEY: "none" } }); }
  finally { if (extra) writeFileSync(src, before); }
};
build("v1"); build("v2", '\n(window as unknown as Record<string, unknown>).__v2 = true;\n');

const types = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".png": "image/png", ".webmanifest": "application/manifest+json" };
let live = "v1", mode = "up"; const asked = [], sockets = new Set();
const site = http.createServer((q, r) => {
  const path = new URL(q.url, "http://x").pathname; asked.push(path);
  if (mode === "broken") { r.writeHead(503, { "content-type": "text/html" }); return r.end("<h1>Host is down</h1>"); }
  if (mode === "stuck") return; // never answers
  let f = join(work, live, path); if (!existsSync(f) || statSync(f).isDirectory()) f = join(work, live, "index.html"); // as server-changes/02 asks: unknown paths get the page
  r.writeHead(200, { "content-type": types[extname(f)] ?? "application/octet-stream", "cache-control": path.startsWith("/assets/") ? "max-age=31536000, immutable" : "no-cache" }); createReadStream(f).pipe(r);
});
site.on("connection", (c) => { sockets.add(c); c.on("close", () => sockets.delete(c)); });
const listen = (port) => new Promise((k) => site.listen(port, "127.0.0.1", k));
await listen(0); const port = site.address().port, base = `http://localhost:${port}`;
const unplug = async () => { const closed = new Promise((k) => site.close(k)); sockets.forEach((c) => c.destroy()); await closed; };

let pass = 0; const failed = [];
const step = async (name, fn) => { try { await fn(); pass++; console.log("PASS  " + name); } catch (e) { failed.push(name); console.log(`FAIL  ${name}\n      ${String(e.message ?? e).split("\n").slice(0, 4).join("\n      ")}`); } };
const ok = (c, m) => { if (!c) throw new Error(m); };
const until = async (fn, m, ms = 12000) => { const end = Date.now() + ms; while (Date.now() < end) { const v = await Promise.resolve().then(fn).catch(() => null); if (v) return v; await new Promise((r) => setTimeout(r, 150)); } throw new Error("waited too long: " + m); };
const open = async (opts = {}) => {
  const c = await chromium.launchPersistentContext(opts.profile ?? mkdtempSync(join(work, "profile-")), { channel: "chromium", viewport: null, locale: opts.lang ?? "en-US", args: ["--window-size=1280,800", "--bypass-app-banner-engagement-checks"], ...(opts.ua ? { userAgent: opts.ua } : {}) });
  c.setDefaultTimeout(9000); return c;
};
const signedOut = (p) => p.locator('input[type="email"]').waitFor();
const cached = (p) => p.evaluate(async () => { const out = []; for (const k of await caches.keys()) for (const r of await (await caches.open(k)).keys()) out.push(new URL(r.url).pathname); return out; });
const ready = (p) => until(() => p.evaluate(() => navigator.serviceWorker.controller?.state === "activated"), "the offline helper never started");
const shot = async (p, n) => { if (shots) await p.screenshot({ path: join(shots, n + ".png") }); };
const running = (p) => p.evaluate(() => new Promise((k) => { const { port1, port2 } = new MessageChannel(); port1.onmessage = (e) => k(e.data); navigator.serviceWorker.controller.postMessage({ type: "version?" }, [port2]); setTimeout(() => k(null), 1000); }));
const version = (v) => readFileSync(join(work, v, "index.html"), "utf8").match(/name="build" content="(\w+)"/)[1];
const bar = (p) => p.locator("[data-testid=update-bar]");

const profile = mkdtempSync(join(work, "profile-")); let c = await open({ profile }), p = c.pages()[0], app;
try {
  await step("Chrome accepts Let Talk as an app: no complaints about the page, name or icons", async () => {
    await p.goto(base); await signedOut(p); const x = await c.newCDPSession(p);
    const { installabilityErrors } = await x.send("Page.getInstallabilityErrors"); ok(!installabilityErrors.length, JSON.stringify(installabilityErrors));
    const m = await x.send("Page.getAppManifest"); ok(!m.errors.length, JSON.stringify(m.errors)); const j = JSON.parse(m.data);
    ok(j.name === "Let Talk" && j.display === "standalone", "wrong name or window style");
    for (const i of j.icons) { const real = await p.evaluate(async (s) => { const g = new Image(); g.src = s; await g.decode(); return `${g.naturalWidth}x${g.naturalHeight}`; }, i.src); ok(real === i.sizes, `${i.src} is ${real}`); }
    ok(j.icons.some((i) => i.purpose === "maskable"), "no icon with a safe edge");
  });
  await step("The first visit alone saves everything needed to open without internet", async () => {
    await ready(p); const have = new Set(await cached(p));
    const need = readdirSync(join(work, "v1/assets")).filter((f) => !f.startsWith("mock-")).map((f) => "/assets/" + f);
    const missing = ["/", ...need].filter((f) => !have.has(f)); ok(!missing.length, `${missing.length} files not saved, like ${missing[0]}`);
  });
  await step("Settings offers an Install button, and pressing it asks Chrome", async () => {
    const q = await c.newPage(); await q.goto(base + "/?mock=app"); await q.locator("[data-nav=settings]").click(); await q.locator("[data-page=about]").click();
    const b = q.locator("[data-testid=install]"); await b.waitFor(); await shot(q, "install-button");
    await q.evaluate(() => { const real = BeforeInstallPromptEvent.prototype.prompt; BeforeInstallPromptEvent.prototype.prompt = function () { window.__asked = true; void real; return Promise.resolve(); }; });
    await b.click(); ok(await q.evaluate(() => window.__asked), "the button did nothing"); await q.close();
  });
  await step("Chrome installs it, and it opens in its own window", async () => {
    const x = await c.newCDPSession(p), id = base + "/"; await x.send("PWA.install", { manifestId: id });
    await x.send("PWA.changeAppUserSettings", { manifestId: id, displayMode: "standalone" }); // what a person's click on Install picks; the test hook starts it as a tab
    const next = c.waitForEvent("page"); await x.send("PWA.launch", { manifestId: id }); app = await next; await signedOut(app);
    ok(await app.evaluate(() => matchMedia("(display-mode: standalone)").matches), "it opened as a normal tab"); await shot(app, "installed-window");
  });
  await step("The installed window doesn't offer to install again", async () => {
    await app.goto(base + "/?mock=app"); await app.locator("[data-nav=settings]").click(); await app.locator("[data-page=about]").click();
    await app.locator("[data-testid=installed]").waitFor(); ok(!(await app.locator("[data-testid=install]").count()), "still offers to install"); await shot(app, "installed-about");
  });
  await step("No internet: the installed app still opens after the computer restarts", async () => {
    await c.close(); await unplug(); c = await open({ profile }); p = c.pages()[0]; await p.goto(base); await signedOut(p);
    ok(await p.locator("button.primary").first().evaluate((b) => getComputedStyle(b).backgroundColor !== "rgba(0, 0, 0, 0)"), "no styles"); await shot(p, "offline");
  });
  await step("No internet: switching to a language never used before still works", async () => {
    await p.evaluate(() => localStorage.setItem("lettalk.prefs.v1", JSON.stringify({ language: "ar" }))); await p.reload(); await signedOut(p);
    ok(await p.locator("html").getAttribute("dir") === "rtl", "not Arabic"); await p.evaluate(() => localStorage.setItem("lettalk.prefs.v1", JSON.stringify({ language: "en" })));
  });
  await step("The host has an outage: people get the saved app, not an error page", async () => { await listen(port); mode = "broken"; await p.goto(base); await signedOut(p); });
  await step("Internet that never answers: the saved app opens within seconds", async () => { mode = "stuck"; const t = Date.now(); await p.goto(base); await signedOut(p); ok(Date.now() - t < 8000, "took too long"); mode = "up"; });

  await step("A new version while the app is open: a quiet bar appears, nothing reloads by itself", async () => {
    await p.goto(base + "/?mock=app"); await p.locator(".row").first().click(); await p.locator(".composer textarea").fill("half a mess"); ok(!(await bar(p).count()), "bar shown with nothing new");
    await p.waitForTimeout(1000); live = "v2"; await p.evaluate(() => navigator.serviceWorker.getRegistration().then((r) => r.update()));
    await bar(p).waitFor(); ok(await p.locator(".composer textarea").inputValue() === "half a mess", "lost what was being typed"); ok(!(await p.evaluate(() => window.__v2)), "reloaded by itself"); await shot(p, "update-bar");
  });
  await step("Until then the old window keeps working, even for parts it hadn't loaded yet", async () => {
    const f = readdirSync(join(work, "v1/assets")).find((n) => n.startsWith("ko-") && !existsSync(join(work, "v2/assets", n))) ?? readdirSync(join(work, "v1/assets")).find((n) => n.startsWith("index-") && n.endsWith(".js"));
    ok(await p.evaluate(async (u) => (await fetch(u)).headers.get("content-type").includes("javascript"), "/assets/" + f), "an old file is gone");
  });
  await step("Clicking Update opens the new version, and the bar is gone", async () => {
    await bar(p).locator("button").click(); await until(() => p.evaluate(() => window.__v2), "still the old version"); await p.locator("[data-nav]").first().waitFor(); await p.waitForTimeout(800); ok(!(await bar(p).count()), "the bar is still there");
  });
  await step("The new version works without internet too", async () => { await unplug(); await p.goto(base); await signedOut(p); ok(await p.evaluate(() => window.__v2), "went back to the old version"); await listen(port); });
  await step("Opening the app fresh after a release shows the new version with no bar", async () => {
    live = "v1"; const q = await c.newPage(); await q.goto(base + "/?mock=app"); await q.locator("[data-nav]").first().waitFor(); ok(!(await q.evaluate(() => window.__v2)), "opened the previous one");
    await until(async () => await running(q) === version("v1"), "the new version was not picked up"); await q.waitForTimeout(500); ok(!(await bar(q).count()), "asks to update to what is already open");
    await bar(p).waitFor(); // the window left open from before does get it await q.close();
  });
  await step("A new version during a call waits until the call is over", async () => {
    await p.goto(base + "/?mock=call"); await shot(p, "call"); await p.locator(".round.end").waitFor(); live = "v2";
    await until(async () => { await p.evaluate(() => navigator.serviceWorker.getRegistration().then((r) => r.update())); return await running(p) === version("v2"); }, "new version never arrived"); await p.waitForTimeout(700);
    ok(!(await bar(p).count()), "the bar interrupts the call"); await p.locator('.round.end').click(); await bar(p).waitFor();
  });
  await step("A file that no longer exists is never saved as if it were the program", async () => {
    const r = await p.evaluate(async () => { const x = await fetch("/assets/gone-123.js"); return [x.status, x.headers.get("content-type")]; }); ok(!(r[0] === 200 && r[1]?.includes("html")), "a web page was handed over as a program file");
    ok(!(await cached(p)).includes("/assets/gone-123.js"), "it was saved");
  });
  await step("Private data is never saved for offline use", async () => { const l = await cached(p); ok(l.every((x) => x === "/" || /^\/(assets|icons)\/|^\/manifest/.test(x)), "saved: " + l.join(" ")); });

  const steps = async (ua, want) => { const o = await open({ ua }); try { const q = o.pages()[0]; await q.addInitScript(() => window.addEventListener("beforeinstallprompt", (e) => e.stopImmediatePropagation(), true)); await q.goto(base + "/?mock=app"); await q.locator("[data-nav=settings]").click(); await q.locator("[data-page=about]").click(); await q.locator("[data-testid=install-steps]", { hasText: want }).waitFor(); } finally { await o.close(); } };
  await step("Safari on a Mac gets the Add to Dock steps", () => steps("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15", "Add to Dock"));
  await step("Edge without its own prompt gets the address bar steps", () => steps("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36 Edg/140.0.0.0", "address bar"));
  await step("Firefox is told which browsers can install it", () => steps("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0", "This browser can't install"));
} finally {
  await c.close().catch(() => {}); sockets.forEach((s) => s.destroy()); site.close(); rmSync(work, { recursive: true, force: true });
}
console.log(`\n${pass} of ${pass + failed.length} passed${failed.length ? "\nFailed: " + failed.join("; ") : ""}`);
process.exit(failed.length ? 1 : 0);
