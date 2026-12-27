// Group calls, in five real browser windows, against the private throwaway backend with the group call SQL added
// (server-changes/NOT_APPLIED_09, 09b and 09c, which are NOT on the real server) and the group switch ON.
//   npm run e2e:group            (add E2E_SHOTS=folder to keep pictures)
import { fileURLToPath } from "node:url";
import { openApp } from "./lib.mjs";
const sqlFile = (n) => fileURLToPath(new URL("../server-changes/" + n, import.meta.url));
const { s, person, people, step, ok, until, shot, nav, settingsPage, row, signUp, finish } = await openApp({
  extraSql: ["NOT_APPLIED_09_group_calls.sql", "NOT_APPLIED_09b_group_calls_call_again.sql", "NOT_APPLIED_09c_group_calls_two_devices.sql"].map(sqlFile), env: { VITE_GROUP_CALLS: "1" },
});

const ana = await person("ana", "en-US"), ben = await person("ben", "es-ES"), cam = await person("cam", "en-US"), dee = await person("dee", "fr-FR"), eve = await person("eve", "en-US");
const all = [ana, ben, cam, dee, eve];
const tiles = (w) => w.page.locator("[data-testid=peer-tile]");
const tile = (w, name) => w.page.locator("[data-testid=peer-tile]", { hasText: name });
const ringing = (w) => w.page.locator(".call-controls.incoming");
const overlay = (w) => w.page.locator(".group-call");
const gone = (w, ms = 12000) => overlay(w).waitFor({ state: "detached", timeout: ms });
const addButton = (w) => w.page.locator(".group-call .call-controls > button.round.small").last();
const end = (w) => w.page.locator(".group-call .round.end").click();
const videos = (w, n) => until(() => w.page.evaluate((n) => { const lit = (x) => { if (!x.videoWidth) return false; const c = document.createElement("canvas"); c.width = c.height = 8; const g = c.getContext("2d"); g.drawImage(x, 0, 0, 8, 8); return g.getImageData(0, 0, 8, 8).data.some((p, i) => i % 4 < 3 && p > 60); }; /* a black picture is no picture */ const v = [...document.querySelectorAll("[data-testid=peer-tile] video")]; return v.length === n && v.every(lit); }, n), `should see ${n} live pictures`, 25000);
const state = async (w, id) => (await row("select state from group_call_participants where call_id=$1 and user_id=$2", [id, w.id]))?.state;
const latest = async () => (await row("select id from group_calls order by created_at desc limit 1"))?.id;
const pick = async (w, names) => { for (const n of names) await w.page.locator(".pick-list .row", { hasText: n }).click(); await w.page.locator(".pick-actions .btn.primary").click(); };
/** Asks the web API straight, as this person, the way someone poking at it would. */
const api = (w, method, path, body) => w.page.evaluate(async ([url, method, path, body]) => {
  const t = JSON.parse(localStorage.getItem("lettalk-auth")).access_token;
  const r = await fetch(`${url}/rest/v1/${path}`, { method, headers: { authorization: "Bearer " + t, "content-type": "application/json" }, body: body ? JSON.stringify(body) : undefined });
  const x = await r.text(); return { status: r.status, body: x ? JSON.parse(x) : null };
}, [s.url, method, path, body]);
async function call(w, names) {
  const before = await latest();
  await nav(w, 2); await w.page.locator('[data-tour="group"]').click(); await pick(w, names);
  return until(async () => { const id = await latest(); return id !== before && id; }, "the call was never made");
}
const accept = (w) => ringing(w).locator(".accept").first().click();
/** Everyone out, whatever the step before left behind. */
async function clear() {
  for (const w of all) if (!w.page.isClosed()) {
    if (await ringing(w).count()) await ringing(w).locator(".decline").click().catch(() => {});
    await w.page.locator(".call .round.end").first().click({ timeout: 300 }).catch(() => {});
    await w.page.locator(".modal").first().waitFor({ state: "detached", timeout: 300 }).catch(() => w.page.keyboard.press("Escape"));
  }
  for (const w of all) if (!w.page.isClosed()) await w.page.locator(".call").first().waitFor({ state: "detached", timeout: 8000 }).catch(() => {});
}

try {
  await step("Five people sign up and know each other", async () => {
    const areas = [["Georgia", "404"], ["Florida", "305"], ["Texas", "214"], ["Georgia", "470"], ["Texas", "512"]], names = ["Ana Rivers", "Ben Solano", "Cam Doe", "Dee Laurent", "Eve Stone"];
    await Promise.all(all.map((w, i) => signUp(w, w.name = names[i], areas[i]).then(() => w.page.locator(".consent .btn.primary").click())));
    for (const a of all) for (const b of all) if (a !== b) await s.sql("insert into contacts(id, owner_id, name, phone, contact_user_id) values(gen_random_uuid()::text,$1,$2,$3,$4)", [a.id, b.name, b.phone, b.id]);
    await until(async () => (await row("select count(distinct user_id)::int n from group_call_devices")).n === 5, "not everyone's computer was registered for group calls");
  });
  await step("Someone whose app is too old for group calls can't be picked", async () => {
    await s.sql("update group_call_devices set updated_at = now() - interval '90 days' where user_id=$1", [eve.id]);
    await nav(ana, 2); await ana.page.locator('[data-tour="group"]').click(); await ana.page.locator(".pick-list .row:disabled", { hasText: "Eve Stone" }).waitFor(); ok(await ana.page.locator(".pick-list .row:not(:disabled)").count() === 3, "the others should be free to pick");
    await ana.page.waitForTimeout(500); await shot(ana, "group-pick"); await ana.page.keyboard.press("Escape"); await s.sql("update group_call_devices set updated_at = now() where user_id=$1", [eve.id]);
  });

  let id;
  await step("Ana calls Ben and Cam: both ring out loud, and see who is calling and who else is on", async () => {
    for (const w of [ben, cam]) await w.page.evaluate(() => { window.__beeps = 0; });
    id = await call(ana, ["Ben Solano", "Cam Doe"]); for (const w of [ben, cam]) await ringing(w).waitFor(); await ben.page.locator(".call-top", { hasText: "Ana Rivers" }).waitFor(); await ben.page.locator(".call-top", { hasText: "Cam Doe" }).waitFor();
    await until(() => ben.page.evaluate(() => window.__beeps > 0), "no ringing sound", 4000); await shot(ben, "group-ringing");
  });
  await step("Three people connect and everyone sees everyone", async () => { await accept(ben); await accept(cam); for (const w of [ana, ben, cam]) await videos(w, 2); await shot(ana, "group-three"); });
  await step("Each person reads the speaker in their own language, under the right name", async () => {
    await until(() => ana.page.evaluate(() => window.say("Good morning all")), "not listening");
    await tile(ben, "Ana Rivers").locator(".tile-sub", { hasText: "[es] Good morning all" }).waitFor(); await tile(cam, "Ana Rivers").locator(".tile-sub", { hasText: /Good morning all$/ }).waitFor();
    ok(!(await tile(cam, "Ana Rivers").locator(".tile-sub").innerText()).includes("["), "translated for someone who speaks the same language");
    ok(await tile(ben, "Cam Doe").locator(".tile-sub").count() === 0, "shown under the wrong person");
    // His microphone is ignored while Ana's translation is playing out loud, so he may have to say it again.
    await until(async () => { await ben.page.evaluate(() => window.say("Buenos días")); await ben.page.waitForTimeout(1300); return tile(ana, "Ben Solano").locator(".tile-sub", { hasText: "[en] Buenos días" }).count(); }, "Ana never read what Ben said");
  });
  await step("Ben, who didn't start the call, adds Dee; now four people see each other", async () => {
    await addButton(ben).click(); await pick(ben, ["Dee Laurent"]); await ringing(dee).waitFor(); await accept(dee);
    for (const w of [ana, ben, cam, dee]) await videos(w, 3); await until(() => dee.page.evaluate(() => window.say("Bonjour")), "not listening"); await tile(ana, "Dee Laurent").locator(".tile-sub", { hasText: "[en] Bonjour" }).waitFor(); await shot(ana, "group-four"); await shot(dee, "group-four-fr");
  });
  await step("A fifth person is refused: the button is off, and the server says no even when asked directly", async () => {
    await until(() => addButton(ana).isDisabled(), "Add person is still on");
    const r = await api(ana, "POST", "rpc/invite_to_group_call", { p_call_id: id, p_user_id: eve.id }); ok(r.status === 400 && r.body.message === "GROUP_FULL:4", JSON.stringify(r));
    const four = await api(ana, "POST", "rpc/create_group_call", { p_invitees: [ben.id, cam.id, dee.id, eve.id] }); ok(four.body.message === "GROUP_FULL:4", JSON.stringify(four));
    ok(!(await state(eve, id)), "Eve got a place"); ok(await ringing(eve).count() === 0, "Eve is ringing");
  });
  await step("Someone outside the call can't see it, join it, or send anything into it", async () => {
    for (const t of ["group_calls?select=*", "group_call_participants?select=*", "group_call_signals?select=*"]) { const r = await api(eve, "GET", t); ok(r.status === 200 && r.body.length === 0, t + " " + JSON.stringify(r).slice(0, 200)); }
    ok((await api(ana, "GET", "group_call_participants?select=*")).body.length === 4, "Ana should see all four (is the check above real?)");
    ok((await api(eve, "GET", "group_call_devices?select=user_id")).body.every((d) => d.user_id === eve.id), "Eve can read other people's devices");
    const join = await api(eve, "POST", "rpc/set_group_call_state", { p_call_id: id, p_state: "joined" }); ok(join.status === 400 && !(await state(eve, id)), JSON.stringify(join));
    const inv = await api(eve, "POST", "rpc/invite_to_group_call", { p_call_id: id, p_user_id: eve.id }); ok(inv.status === 400 && !(await state(eve, id)), JSON.stringify(inv));
    const sig = await api(eve, "POST", "group_call_signals", { id: crypto.randomUUID(), call_id: id, from_id: eve.id, to_id: ana.id, type: "offer", sdp: "x" }); ok(sig.status === 403, "sent a signal: " + sig.status);
    const fake = await api(cam, "POST", "group_call_signals", { id: crypto.randomUUID(), call_id: id, from_id: ben.id, to_id: ana.id, type: "bye" }); ok(fake.status === 403, "Cam pretended to be Ben: " + fake.status);
    const put = await api(eve, "POST", "group_call_participants", { call_id: id, user_id: eve.id, state: "joined" }); ok(put.status === 403, "added herself: " + put.status);
    await api(cam, "PATCH", `group_call_participants?call_id=eq.${id}&user_id=eq.${ben.id}`, { state: "left" }); ok(await state(ben, id) === "joined", "Cam threw Ben out");
    await api(cam, "PATCH", `group_calls?id=eq.${id}`, { ended_at: new Date().toISOString() }); ok(!(await row("select ended_at e from group_calls where id=$1", [id])).e, "Cam ended the call for everyone");
  });
  await step("Ben's other computer, still ringing, can't pull him out of the call he answered here", async () => {
    for (const p_state of ["ringing", "missed"]) { await api(ben, "POST", "rpc/set_group_call_state", { p_call_id: id, p_state }); ok(await state(ben, id) === "joined", `"${p_state}" from the other computer threw him out`); }
  });
  await step("Camera off shows a name instead of a frozen picture, and on again brings it back", async () => {
    const camera = cam.page.locator(".group-call .call-controls > button.round.small").nth(1); await camera.click(); await until(async () => (await tile(ana, "Cam Doe").locator("video").count()) === 0, "Ana still shows Cam's picture");
    await camera.click(); await videos(ana, 3);
  });
  await step("Muting stops my words going out", async () => {
    const mute = ana.page.locator(".group-call .call-controls > button.round.small").first(); await mute.click(); await ana.page.waitForTimeout(400); ok(!(await ana.page.evaluate(() => { window.say("secret"); return document.querySelector(".tile.me .tile-sub")?.textContent?.includes("secret"); })), "still listening while muted"); await mute.click();
  });
  await step("Turning translation off keeps it off", async () => {
    const captions = cam.page.locator(".group-call .menu-wrap > .round"); await captions.click(); await cam.page.locator(".call-menu > button").click(); await cam.page.waitForTimeout(2500); ok(!(await captions.getAttribute("class")).includes(" on"), "it turned itself back on");
  });
  await step("Cam leaves: the others carry on and his place is free", async () => {
    await end(cam); await gone(cam); for (const w of [ana, ben, dee]) await until(async () => (await tiles(w).count()) === 2, "Cam's picture stayed"); await videos(ana, 2); ok(await state(cam, id) === "left", "not marked as left"); await until(async () => !(await addButton(ana).isDisabled()), "his place isn't free");
  });
  await step("Cam can be added back: he rings again and everyone sees him again", async () => {
    await addButton(ana).click(); await pick(ana, ["Cam Doe"]); await ringing(cam).waitFor(); await accept(cam); for (const w of [ana, ben, cam, dee]) await videos(w, 3);
  });
  await step("Closing the window leaves the call; nobody is left looking at a frozen picture", async () => {
    await dee.page.close({ runBeforeUnload: false }); for (const w of [ana, ben, cam]) await until(async () => (await tiles(w).count()) === 2, "Dee's picture stayed", 9000); ok(await state(dee, id) === "left", "Dee still counts as in the call");
    dee.page = await dee.ctx.newPage(); await dee.page.goto(ana.page.url()); await dee.page.locator(".shell").waitFor();
  });
  await step("When the others go, the last person isn't left alone and the call is over", async () => {
    await end(ana); await gone(ana); await videos(ben, 1); await end(ben); await gone(cam); ok((await row("select ended_at e from group_calls where id=$1", [id])).e, "the call never ended");
    const r = await api(ana, "POST", "rpc/set_group_call_state", { p_call_id: id, p_state: "joined" }); ok(r.body?.message === "GROUP_ENDED", "joined a finished call: " + JSON.stringify(r));
  });

  await clear();
  await step("Declined: the caller is told and let go", async () => { id = await call(ana, ["Ben Solano"]); await ringing(ben).waitFor(); await ringing(ben).locator(".decline").click(); await gone(ana, 9000); ok(await state(ben, id) === "declined", "not marked declined"); });
  await step("Camera refused: Ben still joins by voice and is told why", async () => {
    id = await call(ana, ["Ben Solano"]); await ringing(ben).waitFor();
    await ben.page.evaluate(() => { window.__gum = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices); navigator.mediaDevices.getUserMedia = (c) => c.video ? Promise.reject(new DOMException("no", "NotAllowedError")) : window.__gum(c); });
    await accept(ben); await videos(ben, 1); await tiles(ana).first().waitFor(); await ben.page.locator(".group-head", { hasText: /cámara/i }).waitFor(); await shot(ben, "group-camera-refused");
  });
  await clear();
  await step("Microphone refused: Ben is told what to do and Ana isn't left waiting", async () => {
    id = await call(ana, ["Ben Solano"]); await ringing(ben).waitFor(); await ben.page.evaluate(() => { navigator.mediaDevices.getUserMedia = () => Promise.reject(new DOMException("no", "NotAllowedError")); });
    await accept(ben); await ben.page.locator(".call-error", { hasText: /micrófono/i }).waitFor(); await gone(ana, 9000); await ben.page.evaluate(() => { navigator.mediaDevices.getUserMedia = window.__gum; });
  });
  await clear();
  await step("Hanging up while the browser asks for the microphone never rings anyone", async () => {
    const before = await latest(); await ana.page.evaluate(() => { const g = navigator.mediaDevices.getUserMedia; window.__gum = g.bind(navigator.mediaDevices); navigator.mediaDevices.getUserMedia = (c) => new Promise((r) => { window.__allow = () => r(window.__gum(c)); }); });
    await nav(ana, 2); await ana.page.locator('[data-tour="group"]').click(); await pick(ana, ["Ben Solano"]); await until(() => ana.page.evaluate(() => !!window.__allow), "never asked"); await end(ana); await ana.page.evaluate(() => { window.__allow(); navigator.mediaDevices.getUserMedia = window.__gum; });
    await ana.page.waitForTimeout(3000); ok(await latest() === before, "a call was made anyway"); ok(await ringing(ben).count() === 0, "Ben is ringing");
  });
  await clear();
  await step("Tab in the background: a group call shows a notification", async () => {
    await ben.page.evaluate(() => { window.__notes = []; Object.defineProperty(document, "visibilityState", { get: () => "hidden", configurable: true }); });
    await call(ana, ["Ben Solano"]); const n = await until(() => ben.page.evaluate(() => window.__notes[0]), "no notification"); ok(n.title === "Ana Rivers", JSON.stringify(n)); await ben.page.evaluate(() => { delete document.visibilityState; });
  });
  await clear();
  await step("Allow Incoming Calls off: a group call doesn't ring either", async () => {
    await s.sql(`update profiles set settings = jsonb_set(coalesce(settings,'{}'), '{privacy}', '{"allowCalls": false}') where id=$1`, [cam.id]); await cam.page.reload(); await cam.page.locator(".shell").waitFor(); await cam.page.waitForTimeout(1500);
    id = await call(ana, ["Cam Doe"]); await gone(ana, 9000); ok(await ringing(cam).count() === 0, "it rang"); ok(await state(cam, id) === "declined", "not turned down: " + await state(cam, id));
    await s.sql(`update profiles set settings = settings - 'privacy' where id=$1`, [cam.id]); await cam.page.reload(); await cam.page.locator(".shell").waitFor();
  });
  await clear();
  await step("Blocked people can't be pulled into a group call, in either direction", async () => {
    await s.sql("insert into blocks(blocker_id, blocked_id) values($1,$2)", [eve.id, ana.id]);
    const r = await api(ana, "POST", "rpc/create_group_call", { p_invitees: [eve.id] }); ok(r.body?.message === "GROUP_NO_INVITEES", JSON.stringify(r));
    id = await call(ana, ["Ben Solano"]); await ringing(ben).waitFor(); await accept(ben); await videos(ana, 1); await addButton(ana).click(); await pick(ana, ["Eve Stone"]); await ana.page.locator(".toast", { hasText: "can't be added" }).waitFor(); ok(await ringing(eve).count() === 0, "Eve is ringing");
    await s.sql("delete from blocks");
  });
  await clear();
  await step("Add person turns a one-to-one call into a group call without dropping anyone", async () => {
    await nav(ana, 2); await ana.page.locator(".row", { hasText: "Ben Solano" }).first().click(); await ana.page.locator(".action").nth(2).click(); await ringing(ben).waitFor(); await accept(ben);
    await ana.page.locator(".call-controls > button.round.small", { has: ana.page.locator("svg") }).last().waitFor(); await until(() => ana.page.evaluate(() => { const v = document.querySelector(".remote-video"); return v && v.videoWidth > 0; }), "the one-to-one call never connected", 20000);
    await ana.page.locator(".call-controls > button.round.small").last().click(); await pick(ana, ["Cam Doe"]); await ringing(cam).waitFor(); await accept(cam);
    for (const w of [ana, ben, cam]) await videos(w, 2); ok(await ringing(ben).count() === 0, "Ben was rung a second time"); await until(async () => (await row("select status from calls order by created_at desc limit 1")).status === "ended", "the old call never ended");
    await until(() => ana.page.evaluate(() => window.say("Now we are three")), "not listening"); await tile(ben, "Ana Rivers").locator(".tile-sub", { hasText: "[es] Now we are three" }).waitFor();
  });
  await clear();
  await step("Nobody answers: it stops ringing, says so, and the person can be called again", async () => {
    await eve.ctx.setOffline(true); await ben.page.waitForTimeout(500); id = await call(ana, ["Ben Solano", "Eve Stone"]); await ringing(ben).waitFor(); await accept(ben); await videos(ana, 1); await ana.page.locator(".tile.pending", { hasText: "Eve Stone" }).waitFor();
    await ana.page.locator(".tile.pending").waitFor({ state: "detached", timeout: 60000 }); await videos(ana, 1);
    await eve.ctx.setOffline(false); await eve.page.waitForTimeout(3000); ok(await ringing(eve).count() === 0, "an old call rang when Eve came back");
    await addButton(ana).click(); await pick(ana, ["Eve Stone"]); await ringing(eve).waitFor(); await accept(eve); for (const w of [ana, ben, eve]) await videos(w, 2);
  });
  await step("Eve's computer dies mid-call: her frozen picture goes away and the others carry on", async () => {
    await eve.page.goto("chrome://crash").catch(() => {}); for (const w of [ana, ben]) await until(async () => (await tile(w, "Eve Stone").count()) === 0, "Eve's frozen picture stayed", 45000); await videos(ana, 1); await videos(ben, 1);
    await eve.page.close().catch(() => {}); eve.page = await eve.ctx.newPage(); await eve.page.goto(ana.page.url()); await eve.page.locator(".shell").waitFor();
  });
  await clear();
  await step("The next person to use this computer can get group calls too", async () => {
    await settingsPage(eve, 8); await eve.page.locator(".card", { has: eve.page.locator("svg") }).locator("button").first().click(); await eve.page.locator(".auth-form").waitFor(); ok(!(await row("select 1 from group_call_devices where user_id=$1", [eve.id])), "still rung after signing out");
    await s.sql("delete from group_call_devices where user_id=$1", [dee.id]); await eve.page.locator('input[type="email"]').fill(dee.email); await eve.page.locator('input[type="password"]').fill(dee.password); await eve.page.locator("form button.primary").click(); await eve.page.locator(".shell").waitFor(); await until(() => row("select 1 from group_call_devices where user_id=$1", [dee.id]), "Dee isn't registered on Eve's computer");
  });
  await step("Delete account clears a person out of group calls", async () => {
    await settingsPage(ben, 8); await ben.page.locator(".danger-zone .btn").click(); await ben.page.locator(".modal input").fill("DELETE"); await ben.page.locator(".modal .btn.danger").click(); await ben.page.locator(".auth-form").waitFor();
    for (const [t, c] of [["group_call_participants", "user_id=$1"], ["group_call_signals", "from_id=$1 or to_id=$1"], ["group_call_devices", "user_id=$1"], ["group_calls", "host_id=$1"]]) ok(!(await row(`select 1 from ${t} where ${c}`, [ben.id])), "left behind in " + t);
  });
  await step("No page crashed along the way", async () => { for (const [k, w] of Object.entries(people)) ok(!w.errors.length, `${k}: ${w.errors.join(" | ")}`); });
} catch (e) {
  await step("The journey ran to its end", () => { throw e; });
} finally { await finish(); }
