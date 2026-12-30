// Test only. The real desktop app in real browser windows on this computer, signed in to the throwaway server (start.sh). The phone's test
// (RealServerJourneyTest.groupCallWithDesktop) decides everything: it asks for one thing at a time ("ben, answer"), this file does it and answers.
// Usage: desktop.mjs <the desktop app's folder, with node_modules> <out dir for pictures>      CHROME=<program> to use another browser
import { execFileSync } from 'node:child_process'; import { createReadStream, existsSync, mkdirSync, mkdtempSync } from 'node:fs'; import http from 'node:http';
import { tmpdir } from 'node:os'; import { extname, join, resolve } from 'node:path'; import { createRequire } from 'node:module';
const [web, out] = process.argv.slice(2).map(x => resolve(x)); mkdirSync(out, { recursive: true });
const { chromium } = createRequire(join(web, 'package.json'))('playwright-core');
const SERVER = 'http://127.0.0.1:5431', PASSWORD = 'a-made-up-password', wait = ms => new Promise(k => setTimeout(k, ms));
const get = async p => (await fetch(SERVER + p)).json(), post = (p, o) => fetch(SERVER + p, { method: 'POST', body: JSON.stringify(o) });

// The desktop app as people get it, only with this server's address and the group call switch on.
const dist = mkdtempSync(join(tmpdir(), 'lettalk-desktop-'));
execFileSync('npx', ['vite', 'build', '--outDir', dist, '--emptyOutDir', '--logLevel', 'error'], { cwd: web, stdio: 'inherit', env: { ...process.env, VITE_SUPABASE_URL: SERVER, VITE_SUPABASE_ANON_KEY: 'only-for-tests', VITE_GROUP_CALLS: '1' } });
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.webmanifest': 'application/manifest+json' };
const site = http.createServer((q, r) => { let f = join(dist, new URL(q.url, 'http://x').pathname); if (q.url === '/' || !existsSync(f)) f = join(dist, 'index.html'); r.writeHead(200, { 'content-type': types[extname(f)] ?? 'application/octet-stream' }); createReadStream(f).pipe(r); });
await new Promise(k => site.listen(0, '127.0.0.1', k)); const base = `http://localhost:${site.address().port}`;
// A pretend microphone that beeps once a second and a pretend camera with a moving picture, both built into the browser.
const browser = await chromium.launch({ ...(process.env.CHROME ? { executablePath: process.env.CHROME } : { channel: 'chrome' }), args: ['--use-fake-ui-for-media-stream', '--use-fake-device-for-media-stream', '--autoplay-policy=no-user-gesture-required', '--disable-features=WebRtcHideLocalIpsWithMdns'] });

async function until(what, fn, ms = 20000) { const end = Date.now() + ms; while (Date.now() < end) { if (await fn()) return; await wait(150); } throw new Error('waited too long: ' + what); }
async function person(name, lang, area, clock = 0) {
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 800 }, locale: lang, permissions: ['microphone', 'camera', 'notifications'] });
  await ctx.addInitScript(clock => {
    if (clock) { const Real = Date; window.Date = class extends Real { constructor(...a) { a.length ? super(...a) : super(Real.now() + clock); } static now() { return Real.now() + clock; } }; }   // a computer whose clock is wrong
    window.webkitSpeechRecognition = window.SpeechRecognition = class { start() { window.__rec = this; } stop() { this.onend?.(); } abort() { if (window.__rec === this) window.__rec = null; } };
    window.say = text => { if (!window.__rec) return false; const r = [{ transcript: text }]; r.isFinal = true; window.__rec.onresult({ results: [r] }); return true; };
    window.__pcs = []; const Pc = window.RTCPeerConnection; window.RTCPeerConnection = class extends Pc { constructor(...a) { super(...a); window.__pcs.push(this); } };
    /** Sound packets that arrived, one number per open connection. */
    window.heard = () => Promise.all(window.__pcs.filter(p => p.connectionState !== 'closed').map(async p => { let n = 0; (await p.getStats()).forEach(s => { if (s.type === 'inbound-rtp' && s.kind === 'audio') n += s.packetsReceived; }); return n; }));
  }, clock);
  const w = { ctx, name, email: `${name.split(' ')[0].toLowerCase()}.${Date.now()}@example.test`, errors: [] };
  await open(w); const p = w.page;
  await p.locator('.auth-links .link').nth(1).click(); await p.locator('input[autocomplete="name"]').fill(name); await p.locator('input[type="email"]').fill(w.email);
  const pw = p.locator('input[autocomplete="new-password"]'); await pw.nth(0).fill(PASSWORD); await pw.nth(1).fill(PASSWORD);
  await p.locator('.seg button').first().click(); await p.locator('form button.primary').click();
  await p.locator('select').nth(0).selectOption(area[0]); await p.locator('select').nth(1).selectOption(area[1]); await p.locator('.number-option').first().click();
  await p.locator('.hold-btn').hover(); await p.mouse.down(); await p.locator('.number-card .btn.primary.block').waitFor({ timeout: 8000 }); await p.mouse.up(); await p.locator('.number-card .btn.primary.block').click();
  await p.locator('.shell').waitFor(); await p.locator('.tour-tip').waitFor({ timeout: 8000 }); await p.keyboard.press('Escape');
  await p.locator('.consent .btn.primary').click();
  w.id = (await get(`/__test/table/profiles?email=eq.${w.email}&select=id`))[0].id;
  await until('this computer is ready for group calls', async () => (await get(`/__test/table/group_call_devices?user_id=eq.${w.id}&select=user_id`)).length === 1);
  console.log('DESKTOP: signed up', name, clock ? `(clock ${clock / 1000} s off)` : ''); return w;
}
async function open(w) { w.page = await w.ctx.newPage(); w.page.on('pageerror', e => w.errors.push(String(e))); await w.page.goto(base); }

const ringing = w => w.page.locator('.call-controls.incoming'), tile = (w, name) => w.page.locator('[data-testid=peer-tile]', { hasText: name });
const buttons = w => w.page.locator('.group-call .call-controls > button.round.small');   // microphone, camera, add person
const pick = async (w, names, video) => { for (const n of names) await w.page.locator('.pick-list .row', { hasText: n }).click(); await w.page.locator('.pick-actions .btn' + (video ? '.primary' : ':not(.primary)')).click(); };
const api = (w, path, body) => w.page.evaluate(async ([url, body]) => { const t = JSON.parse(localStorage.getItem('lettalk-auth')).access_token; const r = await fetch(url, { method: 'POST', headers: { authorization: 'Bearer ' + t, 'content-type': 'application/json' }, body: JSON.stringify(body) }); if (!r.ok) throw new Error(await r.text()); }, [`${SERVER}/rest/v1/${path}`, body]);
const people = {};
const can = {
  hello: async () => JSON.stringify(Object.fromEntries(Object.entries(people).map(([k, w]) => [k, w.id]))),
  knows: async (w, { name, user }) => api(w, 'contacts', { id: crypto.randomUUID(), owner_id: w.id, name, phone: '(907) 555-0100', contact_user_id: user }),
  rings: async (w, { from }) => { await ringing(w).waitFor({ timeout: 20000 }); await w.page.locator('.call-top h2', { hasText: from }).waitFor(); },
  answer: async w => ringing(w).locator('.accept').last().click(),
  // In the call with exactly these people, every connection up, and sound from each of them still arriving.
  talks: async (w, { to }) => {
    for (const n of to) await tile(w, n).waitFor({ timeout: 25000 });
    await until('everyone connected', async () => await w.page.locator('[data-testid=peer-tile]').count() === to.length && await w.page.locator('[data-testid=peer-tile] .tile-status').count() === 0, 25000);
    const before = await w.page.evaluate(() => window.heard()); let now;
    await until('sound from everyone', async () => { now = await w.page.evaluate(() => window.heard()); return now.length === to.length && now.every((n, i) => n > (before[i] ?? 0) + 20); }, 15000); return now.join(' ');
  },
  alone: async (w, { without }) => tile(w, without).waitFor({ state: 'detached', timeout: 12000 }),
  // The crossed-out microphone next to someone's name.
  muted: async (w, { name, on }) => until(`${name} shown as ${on ? '' : 'not '}muted`, async () => await tile(w, name).count() === 1 && (await tile(w, name).locator('[data-testid=peer-muted]').count() === 1) === on, 8000),
  microphone: async w => buttons(w).nth(0).click(), camera: async w => buttons(w).nth(1).click(),
  say: async (w, { text }) => until('the desktop app listens', () => w.page.evaluate(t => window.say(t), text)),
  reads: async (w, { from, text }) => tile(w, from).locator('.tile-sub', { hasText: text }).waitFor({ timeout: 10000 }).then(() => tile(w, from).locator('.tile-sub').innerText()),
  add: async (w, { name }) => { await buttons(w).last().click(); await pick(w, [name], true); },
  call: async (w, { names, video }) => { await w.page.locator('.rail-btn').nth(2).click(); await w.page.locator('[data-tour="group"]').click(); await pick(w, names, video); },
  leave: async w => { await w.page.locator('.group-call .round.end').click(); await w.page.locator('.group-call').waitFor({ state: 'detached', timeout: 12000 }); },
  over: async w => w.page.locator('.call').waitFor({ state: 'detached', timeout: 20000 }),
  restart: async w => { await w.page.close({ runBeforeUnload: false }); await open(w); await w.page.locator('.shell').waitFor(); },
  picture: async (w, { name }) => { await w.page.screenshot({ path: join(out, `d_${name}.png`) }); },
  errors: async () => { const e = Object.entries(people).flatMap(([k, w]) => w.errors.map(x => k + ': ' + x)); if (e.length) throw new Error(e.join(' | ')); },
};
Object.assign(people, { ben: await person('Ben Solano', 'es-ES', ['Florida', '305']), cam: await person('Cam Doe', 'en-US', ['Texas', '214'], 120000), dee: await person('Dee Laurent', 'fr-FR', ['Georgia', '470'], -120000) });
console.log('DESKTOP: ready');
for (const end = Date.now() + 1000 * Number(process.env.SECONDS_MAX ?? 900); Date.now() < end;) {
  const j = await get('/__test/desk/next'); if (!j) { await wait(100); continue; }
  if (j.what === 'bye') { await post('/__test/desk/done', { id: j.id, ok: true }); break; }
  let ok = true, note; try { note = await can[j.what](people[j.who], j); } catch (e) { ok = false; note = String(e.message ?? e).split('\n').slice(0, 5).join(' '); await people[j.who]?.page.screenshot({ path: join(out, `d_FAILED_${j.id}.png`) }).catch(() => {}); }
  console.log(`DESKTOP: ${ok ? 'ok  ' : 'FAIL'} ${j.who ?? ''} ${j.what} ${note ?? ''}`); await post('/__test/desk/done', { id: j.id, ok, note: note ?? '' });
}
await browser.close(); site.close(); process.exit(0);
