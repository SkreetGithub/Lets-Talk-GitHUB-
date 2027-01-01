// Group calls when a connection gets into trouble: coming back into the same call, very long calls, lost messages, a
// connection the other side started anew, two offers at once. Real browser windows, throwaway database.
//   node scripts/group-connections.mjs
import { fileURLToPath } from "node:url";
import { openApp } from "../e2e/lib.mjs";
const files = ["09_group_calls", "09b_group_calls_call_again", "09c_group_calls_two_devices", "09d_group_calls_ring_once", "09e_group_calls_shared_phone", "09g_group_calls_fresh_invites"];
const { s, person, people, step, ok, until, nav, row, signUp, finish } = await openApp({
  extraSql: files.map((f) => fileURLToPath(new URL(`../server-changes/NOT_APPLIED_${f}.sql`, import.meta.url))), env: { VITE_GROUP_CALLS: "1" },
});
const PARTS = /\/rest\/v1\/group_call_participants\?select=\*/, SIGNALS = /\/rest\/v1\/group_call_signals/;
const tile = (w, name) => w.page.locator("[data-testid=peer-tile]", { hasText: name });
const ringing = (w) => w.page.locator(".call-controls.incoming");
const accept = (w) => ringing(w).locator(".accept").first().click();
const end = (w) => w.page.locator(".group-call .round.end").click();
const pick = async (w, names) => { for (const n of names) await w.page.locator(".pick-list .row", { hasText: n }).click(); await w.page.locator(".pick-actions .btn.primary").click(); };
const add = async (w, x) => { await w.page.locator(".group-call .call-controls > button.round.small").nth(2).click(); await pick(w, [x.name]); await ringing(x).waitFor(); };
const latest = async () => (await row("select id from group_calls order by created_at desc limit 1"))?.id;
async function call(w, others) {
  const before = await latest();
  await nav(w, 2); await w.page.locator('[data-tour="group"]').click(); await pick(w, others.map((o) => o.name));
  const id = await until(async () => { const id = await latest(); return id !== before && id; }, "the call was never made");
  for (const o of others) await ringing(o).waitFor();
  return id;
}
const connected = (w, x, ms = 12000) => until(async () => (await tile(w, x.name).count()) === 1 && (await tile(w, x.name).locator(".tile-status").count()) === 0, `${w.name} never connected to ${x.name}`, ms);
const both = async (a, b, ms) => { await connected(a, b, ms); await connected(b, a, ms); };
/** Sound really arrives: more bytes now than a moment ago, on a connection that is still open. */
const bytes = (w) => w.page.evaluate(async () => { let n = 0; for (const pc of window.__pcs) if (pc.connectionState === "connected") (await pc.getStats()).forEach((r) => { if (r.type === "inbound-rtp" && r.kind === "audio") n += r.bytesReceived; }); return n; });
const hears = async (w) => { const a = await bytes(w); await until(async () => (await bytes(w)) > a + 200, `no sound arrives at ${w.name}`, 6000); };
async function hangUp() {
  for (const w of Object.values(people)) { await w.page.unrouteAll({ behavior: "ignoreErrors" }); await w.page.evaluate(() => { window.__slowOffer = 0; }); await w.page.locator(".group-call .round.end, .call-controls.incoming .decline").first().click({ timeout: 500 }).catch(() => {}); }
  for (const w of Object.values(people)) await w.page.locator(".call").first().waitFor({ state: "detached", timeout: 9000 }).catch(() => {});
}
const watchPage = () => {
  window.__pcs = []; window.__slowOffer = 0; const P = RTCPeerConnection;
  window.RTCPeerConnection = class extends P { constructor(...a) { super(...a); window.__pcs.push(this); } async createOffer(...a) { if (window.__slowOffer) await new Promise((k) => setTimeout(k, window.__slowOffer)); return super.createOffer(...a); } };
};
const isPost = (r) => r.request().method() === "POST";
const typeOf = (r) => { const b = r.request().postDataJSON(); return (Array.isArray(b) ? b[0] : b)?.type; };

const ana = await person("ana", "en-US"), ben = await person("ben", "en-US"), cam = await person("cam", "en-US"), all = [ana, ben, cam];
try {
  await step("Three people sign up", async () => {
    const areas = [["Georgia", "404"], ["Florida", "305"], ["Texas", "214"]], names = ["Ana Rivers", "Ben Solano", "Cam Doe"];
    await Promise.all(all.map(async (w, i) => { await w.ctx.addInitScript(watchPage); await w.page.reload(); await signUp(w, w.name = names[i], areas[i]); await w.page.locator(".consent .btn.primary").click(); }));
    for (const a of all) for (const b of all) if (a !== b) await s.sql("insert into contacts(id, owner_id, name, phone, contact_user_id) values(gen_random_uuid()::text,$1,$2,$3,$4)", [a.id, b.name, b.phone, b.id]);
    await until(async () => (await row("select count(distinct user_id)::int n from group_call_devices")).n === 3, "not everyone was registered");
  });
  let id;
  await step("Once a call is up, old connection messages aren't downloaded again and again", async () => {
    id = await call(ana, [ben, cam]); await accept(ben); await both(ana, ben); await accept(cam); await both(ana, cam); await both(ben, cam); await hears(ben);
    await ben.page.waitForTimeout(13000); let size = 0, asked = 0; const count = async (r) => { if (SIGNALS.test(r.url()) && r.request().method() === "GET") { asked++; size += (await r.body().catch(() => "")).length; } };
    ben.page.on("response", count); await ben.page.waitForTimeout(10000); ben.page.off("response", count);
    console.log(`      ${asked} questions in 10 s, ${Math.round(size / 1024)} KB downloaded`); ok(asked > 5, "it stopped asking"); ok(size < 5000, `${Math.round(size / 1024)} KB in 10 s for nothing new`);
  });
  await step("Ben can't reach the server while Cam comes in: back online, he still gets what Cam said long before", async () => {
    await end(cam); await until(async () => (await tile(ben, cam.name).count()) === 0, "Cam's picture stayed"); await cam.page.locator(".call").first().waitFor({ state: "detached" });
    await ben.page.route(/\/rest\/v1\//, (r) => r.abort()); await add(ana, cam); await accept(cam); await both(ana, cam); await ben.page.waitForTimeout(36000);
    const age = (await row("select extract(epoch from now() - max(created_at))::float a from group_call_signals where call_id=$1 and from_id=$2 and to_id=$3 and type='offer'", [id, cam.id, ben.id])).a;
    ok(age > 11, `Cam's last offer is only ${Math.round(age)} s old, so this proves nothing`); console.log(`      Cam's last offer was ${Math.round(age)} s old`);
    await ben.page.unroute(/\/rest\/v1\//); await both(ben, cam, 15000); await hears(ben); await hears(cam);
  });
  await step("Ben leaves and is added again, and one request fails on the way in: nothing old runs again", async () => {
    await end(ben); await until(async () => (await tile(ana, ben.name).count()) === 0, "Ben's picture stayed"); await ben.page.locator(".call").first().waitFor({ state: "detached" });
    const answers = async () => (await row("select count(*)::int n from group_call_signals where call_id=$1 and from_id=$2 and type='answer'", [id, ben.id])).n, before = await answers();
    await add(ana, ben); let failed = 0;
    await ben.page.route(SIGNALS, (r) => (!failed && r.request().method() === "GET" ? (failed++, r.abort()) : r.continue()));
    await accept(ben); await both(ana, ben); await both(cam, ben); await hears(ben); ok(failed === 1, "no request failed, so this proved nothing");
    ok(await answers() === before, "Ben answered an offer from before he left");
  });
  await step("After more than 500 connection messages in one call, someone new can still connect", async () => {
    await end(cam); await until(async () => (await tile(ben, cam.name).count()) === 0, "Cam's picture stayed"); await cam.page.locator(".call").first().waitFor({ state: "detached" });
    await s.sql("insert into group_call_signals(id, call_id, from_id, to_id, type, candidate, sdp_mline_index, sdp_mid) select gen_random_uuid()::text, $1, $2, $3, 'iceCandidate', 'candidate:1 1 udp 1 192.0.2.1 9 typ host', 0, '0' from generate_series(1, 600)", [id, ana.id, ben.id]);
    await ben.page.waitForTimeout(1500); await add(ana, cam); await accept(cam); await both(ana, cam); await both(ben, cam); await hears(cam);
  });
  await hangUp();
  await step("The offer is lost on the way once: the call connects anyway", async () => {
    await call(ana, [ben]); let lost = 0; await ben.page.route(SIGNALS, (r) => (!lost && isPost(r) && typeOf(r) === "offer" ? (lost++, r.abort()) : r.continue()));
    await accept(ben); await both(ana, ben, 9000); ok(lost === 1, "nothing was lost"); await hears(ana);
  });
  await hangUp();
  await step("The answer never arrives: after a while the connection is started anew and works", async () => {
    await call(ana, [ben]); let lost = 0; const t = Date.now();
    await ana.page.route(SIGNALS, (r) => (isPost(r) && Date.now() - t < 9000 ? (lost++, r.fulfill({ status: 201, body: "" })) : r.continue())); // the server says yes, but nothing is there
    await accept(ben); await both(ana, ben, 30000); ok(lost > 0, "nothing was lost"); await hears(ana); await hears(ben); console.log(`      connected ${Math.round((Date.now() - t) / 1000)} s after answering`);
  });
  await hangUp();
  await step("Cam's window crashes and Cam comes straight back, while the others still hold the old connection", async () => {
    id = await call(ana, [ben, cam]); await accept(ben); await both(ana, ben); await accept(cam); await both(ana, cam); await both(ben, cam);
    for (const w of [ana, ben]) await w.page.route(PARTS, async (r) => { // their list is late: Cam looks as if he never left
      const a = await r.fetch().catch(() => null); if (!a) return r.abort().catch(() => {}); const j = await a.json(), m = j.find((x) => x.user_id === cam.id); if (m) m.state = "joined"; await r.fulfill({ response: a, json: j }).catch(() => {});
    });
    await cam.ctx.route(/set_group_call_state/, (r) => (/"left"/.test(r.request().postData() ?? "") ? r.abort() : r.continue())); // a crash says nothing
    await cam.page.evaluate(() => { window.__pcs.forEach((p) => p.close()); }); await cam.page.reload(); await cam.page.locator(".shell").waitFor();
    await s.sql("update group_call_participants set state='invited', invited_at=now() where call_id=$1 and user_id=$2", [id, cam.id]);
    await ringing(cam).waitFor(); await accept(cam); const t = Date.now(); await both(ana, cam); await both(ben, cam); await hears(cam); console.log(`      connected ${Math.round((Date.now() - t) / 1000)} s after answering`); await cam.ctx.unrouteAll({ behavior: "ignoreErrors" });
  });
  await hangUp();
  await step("Two people offer each other a connection at the same moment: they still connect", async () => {
    const [low, high] = ben.id < cam.id ? [ben, cam] : [cam, ben]; id = await call(ana, [ben, cam]);
    await high.page.evaluate(() => { window.__slowOffer = 2500; }); await low.page.evaluate(() => { window.__slowOffer = 800; });
    let held = 0;
    await high.page.route(PARTS, async (r) => { // the first list after joining already shows the other one
      const mine = await row("select state from group_call_participants where call_id=$1 and user_id=$2", [id, high.id]);
      if (!held && mine.state === "joined") { held++; await until(async () => (await row("select state from group_call_participants where call_id=$1 and user_id=$2", [id, low.id])).state === "joined", "the other one never joined"); }
      await r.continue().catch(() => {});
    });
    await accept(high); await until(() => held, "the first list was never asked for"); await accept(low);
    await both(low, high, 9000); await both(ana, low); await both(ana, high); await hears(high); await hears(low);
    const offers = (await s.sql("select from_id from group_call_signals where call_id=$1 and type='offer' and from_id = any($2) and to_id = any($2)", [id, [ben.id, cam.id]])).length; ok(offers >= 1, "no offers");
  });
  await hangUp();
  await step("No page crashed along the way", async () => { for (const [k, w] of Object.entries(people)) ok(!w.errors.length, `${k}: ${w.errors.join(" | ")}`); });
} catch (e) { await step("The test ran to its end", () => { throw e; }); } finally { await finish(); }
