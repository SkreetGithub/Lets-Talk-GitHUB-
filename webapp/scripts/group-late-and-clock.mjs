// Group calls when things arrive late or a computer's clock is wrong, and showing who is muted. Real browser windows,
// throwaway database with group call files 09 to 09e and 09g (09f is left out on purpose: the app must be right without it).
//   node scripts/group-late-and-clock.mjs
import { fileURLToPath } from "node:url";
import { openApp } from "../e2e/lib.mjs";
const files = ["09_group_calls", "09b_group_calls_call_again", "09c_group_calls_two_devices", "09d_group_calls_ring_once", "09e_group_calls_shared_phone", "09g_group_calls_fresh_invites"];
const { s, person, people, step, ok, until, shot, nav, row, signUp, finish } = await openApp({
  extraSql: files.map((f) => fileURLToPath(new URL(`../server-changes/NOT_APPLIED_${f}.sql`, import.meta.url))), env: { VITE_GROUP_CALLS: "1" },
});
const tile = (w, name) => w.page.locator("[data-testid=peer-tile]", { hasText: name });
const ringing = (w) => w.page.locator(".call-controls.incoming");
const accept = (w) => ringing(w).locator(".accept").first().click();
const button = (w, i) => w.page.locator(".group-call .call-controls > button.round.small").nth(i); // mute, camera, add person
const latest = async () => (await row("select id from group_calls order by created_at desc limit 1"))?.id;
const pick = async (w, names) => { for (const n of names) await w.page.locator(".pick-list .row", { hasText: n }).click(); await w.page.locator(".pick-actions .btn.primary").click(); };
async function call(w, names) {
  const before = await latest();
  await nav(w, 2); await w.page.locator('[data-tour="group"]').click(); await pick(w, names);
  return until(async () => { const id = await latest(); return id !== before && id; }, "the call was never made");
}
/** Connected = the tile no longer says "Connecting..." or "Couldn't connect". */
const connected = (w, name, ms) => until(async () => (await tile(w, name).count()) === 1 && (await tile(w, name).locator(".tile-status").count()) === 0, `${w.name} never connected to ${name}`, ms);
const muted = (w, name) => tile(w, name).locator('[data-testid="peer-muted"]').count();
async function hangUp() {
  for (const w of Object.values(people)) { await w.page.unrouteAll({ behavior: "ignoreErrors" }); await w.page.locator(".group-call .round.end, .call-controls.incoming .decline").first().click({ timeout: 500 }).catch(() => {}); }
  for (const w of Object.values(people)) await w.page.locator(".call").first().waitFor({ state: "detached", timeout: 9000 }).catch(() => {});
}
/** This person's computer runs `ms` ahead (or behind), and connections it closes are counted. */
async function setUp(w, ms) {
  await w.ctx.addInitScript((ms) => {
    if (ms) { const D = Date, now = D.now.bind(D); window.Date = class extends D { constructor(...a) { if (a.length) super(...a); else super(now() + ms); } static now() { return now() + ms; } }; }
    window.__closed = 0; const close = RTCPeerConnection.prototype.close; RTCPeerConnection.prototype.close = function () { window.__closed++; return close.call(this); };
  }, ms);
  await w.page.reload();
}
const PARTS = /\/rest\/v1\/group_call_participants\?select=\*/;

const ana = await person("ana", "en-US"), ben = await person("ben", "es-ES"), cam = await person("cam", "en-US"), dee = await person("dee", "en-US");
try {
  await step("Four people sign up: Ben's clock is 2 minutes slow, Dee's 2 minutes fast", async () => {
    const areas = [["Georgia", "404"], ["Florida", "305"], ["Texas", "214"], ["Georgia", "470"]], names = ["Ana Rivers", "Ben Solano", "Cam Doe", "Dee Laurent"], skew = [0, -120_000, 0, 120_000], all = [ana, ben, cam, dee];
    await Promise.all(all.map(async (w, i) => { await setUp(w, skew[i]); await signUp(w, w.name = names[i], areas[i]); await w.page.locator(".consent .btn.primary").click(); }));
    for (const a of all) for (const b of all) if (a !== b) await s.sql("insert into contacts(id, owner_id, name, phone, contact_user_id) values(gen_random_uuid()::text,$1,$2,$3,$4)", [a.id, b.name, b.phone, b.id]);
    await until(async () => (await row("select count(distinct user_id)::int n from group_call_devices")).n === 4, "not everyone was registered");
    ok(Math.abs(await ben.page.evaluate(() => Date.now()) - Date.now() + 120_000) < 3000, "the slow clock isn't slow");
  });
  let id;
  await step("Ana's list of people comes 2.5 seconds late: the new connection is kept and works at once", async () => {
    await ana.page.route(PARTS, async (r) => { const a = await r.fetch().catch(() => null); await new Promise((k) => setTimeout(k, 2500)); await (a ? r.fulfill({ response: a }) : r.abort()).catch(() => {}); });
    id = await call(ana, ["Cam Doe"]); await ringing(cam).waitFor(); await ana.page.waitForTimeout(3000);
    await ana.page.evaluate(() => { window.__closed = 0; }); await accept(cam); const t = Date.now();
    await connected(ana, "Cam Doe", 30000); await connected(cam, "Ana Rivers", 30000); await ana.page.waitForTimeout(5000);
    const closed = await ana.page.evaluate(() => window.__closed); ok(closed === 0, `Ana threw ${closed} connection(s) away`);
    await connected(ana, "Cam Doe", 1000); console.log(`      connected, and still connected ${Math.round((Date.now() - t) / 1000)} s after answering`);
  });
  await step("With that late list, someone who leaves is still gone from the screen", async () => {
    await button(ana, 2).click(); await pick(ana, ["Ben Solano"]); await ringing(ben).waitFor(); await accept(ben); await connected(ana, "Ben Solano", 30000); await ana.page.waitForTimeout(5000);
    await ben.page.locator(".group-call .round.end").click(); await until(async () => (await tile(ana, "Ben Solano").count()) === 0, "Ben's picture stayed", 6000); await ana.page.waitForTimeout(5000); ok(await tile(ana, "Ben Solano").count() === 0, "Ben came back as a ghost");
  });
  await step("The caller hangs up while Cam's list is still old: he doesn't pop up again on Cam's screen", async () => {
    await button(ana, 2).click(); await pick(ana, ["Ben Solano"]); await ringing(ben).waitFor(); await accept(ben); await connected(cam, "Ben Solano", 30000); await cam.page.waitForTimeout(4000);
    await cam.page.route(PARTS, async (r) => { const a = await r.fetch().catch(() => null); await new Promise((k) => setTimeout(k, 2500)); await (a ? r.fulfill({ response: a }) : r.abort()).catch(() => {}); }); await cam.page.waitForTimeout(3000);
    await ana.page.locator(".group-call .round.end").click(); await until(async () => (await tile(cam, "Ana Rivers").count()) === 0, "Ana's picture stayed", 6000);
    for (let i = 0; i < 50; i++) { ok(await tile(cam, "Ana Rivers").count() === 0, "Ana popped up again"); await cam.page.waitForTimeout(120); } await connected(cam, "Ben Solano", 1000);
  });
  await hangUp();
  await step("A slow clock doesn't end up on connection messages: the server's time does", async () => {
    id = await call(ben, ["Ana Rivers"]); await ringing(ana).waitFor(); await accept(ana); await connected(ana, "Ben Solano", 20000);
    const r = await row("select count(*)::int n, max(abs(extract(epoch from s.created_at - p.joined_at)))::float off from group_call_signals s join group_call_participants p on p.call_id = s.call_id and p.user_id = $2 where s.call_id=$1 and s.from_id=$3", [id, ana.id, ben.id]);
    ok(r.n > 0 && r.off < 30, `${r.n} messages, up to ${Math.round(r.off)} s off`);
  });
  await hangUp();
  await step("A computer whose clock is 2 minutes fast still rings", async () => { id = await call(ana, ["Dee Laurent"]); await ringing(dee).waitFor({ timeout: 8000 }); await accept(dee); await connected(dee, "Ana Rivers", 20000); });
  await hangUp();
  await step("A computer whose clock is 2 minutes slow doesn't ring for a call from 90 seconds ago", async () => {
    await ben.ctx.setOffline(true); await ben.page.waitForTimeout(500); id = await call(ana, ["Ben Solano"]);
    await s.sql("update group_call_participants set invited_at = now() - interval '90 seconds' where call_id=$1 and user_id=$2", [id, ben.id]);
    await ben.ctx.setOffline(false); await ben.page.waitForTimeout(5000); ok(await ringing(ben).count() === 0, "an old call rang");
  });
  await hangUp();
  await step("The caller hangs up before anyone answers: it stops ringing, and the call is over", async () => {
    id = await call(ana, ["Cam Doe"]); await ringing(cam).waitFor(); await ana.page.locator(".group-call .round.end").click();
    await ringing(cam).waitFor({ state: "detached", timeout: 6000 }); await until(async () => (await row("select ended_at e from group_calls where id=$1", [id])).e, "the call never ended", 4000);
    ok((await row("select state from group_call_participants where call_id=$1 and user_id=$2", [id, cam.id])).state === "missed", "not marked as missed"); await cam.page.waitForTimeout(3000); ok(await ringing(cam).count() === 0, "it rang again");
  });
  await hangUp();
  await step("Each person only gets their own invites, and nobody signed out gets any", async () => {
    id = await call(ana, ["Cam Doe"]); await ringing(cam).waitFor(); await until(async () => (await row("select state from group_call_participants where call_id=$1 and user_id=$2", [id, cam.id])).state === "ringing", "never marked as ringing"); // or that message lands after the next line
    await s.sql("update group_call_participants set state='invited', invited_at=now() where call_id=$1 and user_id=$2", [id, cam.id]);
    const ask = (w, signedIn = true) => w.page.evaluate(async ([url, signedIn]) => { const t = JSON.parse(localStorage.getItem("lettalk-auth")).access_token; const r = await fetch(`${url}/rest/v1/rpc/my_group_call_invites`, { method: "POST", headers: { "content-type": "application/json", ...(signedIn ? { authorization: "Bearer " + t } : {}) }, body: "{}" }); return { status: r.status, body: await r.json() }; }, [s.url, signedIn]);
    const c = await ask(cam); ok(c.status === 200 && c.body.length === 1 && c.body[0].call_id === id, "Cam: " + JSON.stringify(c));
    const a = await ask(ana); ok(a.status === 200 && a.body.length === 0, "Ana, in the same call, sees Cam's: " + JSON.stringify(a));
    const no = await ask(cam, false); ok(no.status >= 400, "signed out: " + JSON.stringify(no));
  });
  await hangUp();
  await step("Slow clock and a first list that misses the caller: Ben still connects by himself", async () => {
    id = await call(ana, ["Ben Solano"]); await ringing(ben).waitFor(); let lied = 0;
    await ben.page.route(PARTS, async (r) => {
      const a = await r.fetch().catch(() => null); if (!a) return r.abort().catch(() => {});
      const j = await a.json(), me = j.find((m) => m.user_id === ben.id); // only the first list after Ben joined
      if (!lied && me?.state === "joined") { lied++; j.find((m) => m.user_id === ana.id).state = "ringing"; }
      await r.fulfill({ response: a, json: j }).catch(() => {});
    });
    await accept(ben); await connected(ben, "Ana Rivers", 15000); ok(lied === 1, "the list was never wrong, so this proved nothing");
  });
  await step("Ana mutes: Ben sees it, and sees it go away again", async () => {
    ok(await muted(ben, "Ana Rivers") === 0, "shown as muted from the start");
    await button(ana, 0).click(); await until(() => muted(ben, "Ana Rivers"), "Ben doesn't see that Ana is muted", 5000); await ben.page.waitForTimeout(400); await shot(ben, "group-peer-muted");
    await button(ana, 0).click(); await until(async () => !(await muted(ben, "Ana Rivers")), "still shown as muted", 5000);
  });
  await step("Someone who joins later sees who is already muted, and only them", async () => {
    await button(ana, 0).click(); await button(ana, 2).click(); await pick(ana, ["Cam Doe"]); await ringing(cam).waitFor(); await accept(cam);
    await connected(cam, "Ana Rivers", 20000); await connected(cam, "Ben Solano", 20000); await until(() => muted(cam, "Ana Rivers"), "Cam doesn't see that Ana is muted", 5000); ok(await muted(cam, "Ben Solano") === 0, "Ben is shown as muted");
  });
  await step("No page crashed along the way", async () => { for (const [k, w] of Object.entries(people)) ok(!w.errors.length, `${k}: ${w.errors.join(" | ")}`); });
} catch (e) { await step("The test ran to its end", () => { throw e; }); } finally { await finish(); }
