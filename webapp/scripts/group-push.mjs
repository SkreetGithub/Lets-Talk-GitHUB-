// The function that rings iPhones for a group call while Let Talk is closed, run for real in Deno against a throwaway
// database and a pretend Apple server. Nothing reaches Apple or Supabase: Deno may only talk to this computer.
//   node scripts/group-push.mjs          (needs Postgres; gets Deno with npx, or set DENO=path)
import { spawn, execFileSync } from "node:child_process";
import crypto from "node:crypto";
import http2 from "node:http2";
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { createClient } from "@supabase/supabase-js";
import { startServer } from "../e2e/server.mjs";

const here = dirname(fileURLToPath(import.meta.url)), repo = join(here, "../.."), work = mkdtempSync(join(tmpdir(), "lettalk-push-"));
const source = process.env.FUNCTION ?? join(repo, "docs/NOT_APPLIED_10_send-group-call-push/index.ts");
const BUNDLE = "com.example.test", KEY_ID = "TESTKEY001", TEAM = "TESTTEAM01";
const ok = (v, why) => { if (!v) throw new Error(why); };
const same = (a, b, why) => ok(JSON.stringify(a) === JSON.stringify(b), `${why}: got ${JSON.stringify(a)}, expected ${JSON.stringify(b)}`);
const cleanup = [() => rmSync(work, { recursive: true, force: true })];
let passed = 0, failed = 0;

// ---- pretend Apple: checks what Apple documents, then answers what the test asks for
const { privateKey, publicKey } = crypto.generateKeyPairSync("ec", { namedCurve: "P-256" });
execFileSync("openssl", ["req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-keyout", join(work, "k.pem"), "-out", join(work, "c.pem"), "-days", "1", "-subj", "/CN=pretend-apple", "-addext", "subjectAltName=IP:127.0.0.1", "-addext", "basicConstraints=critical,CA:FALSE"], { stdio: "pipe" });
const apple = { got: [], bad: [], tokens: new Set(), answer: new Map(), expired: new Set() };
function check(h, body) {
  if (h[":method"] !== "POST" || !/^\/3\/device\/[0-9a-f]{64}$/.test(h[":path"])) return [404, "BadPath"];
  if (h["apns-topic"] !== BUNDLE + ".voip") return [400, "BadTopic"];
  if (h["apns-push-type"] !== "voip") return [400, "InvalidPushType"];
  if (h["apns-priority"] !== "10" || h["apns-expiration"] !== "0") return [400, "BadPriority"];
  if (body.length > 5120) return [413, "PayloadTooLarge"];
  const jwt = String(h.authorization ?? "").replace(/^bearer /, ""), [a, b, sig] = jwt.split(".");
  if (!sig) return [403, "MissingProviderToken"];
  const head = JSON.parse(Buffer.from(a, "base64url")), claims = JSON.parse(Buffer.from(b, "base64url"));
  if (!crypto.verify("sha256", Buffer.from(`${a}.${b}`), { key: publicKey, dsaEncoding: "ieee-p1363" }, Buffer.from(sig, "base64url")) || head.alg !== "ES256" || head.kid !== KEY_ID || claims.iss !== TEAM) return [403, "InvalidProviderToken"];
  apple.tokens.add(jwt);
  if (apple.expired.has(jwt) || Date.now() / 1000 - claims.iat > 3600) return [403, "ExpiredProviderToken"];
  return null;
}
const server = http2.createSecureServer({ key: readFileSync(join(work, "k.pem")), cert: readFileSync(join(work, "c.pem")) });
server.on("stream", async (st, h) => {
  st.on("error", () => {});
  const chunks = []; for await (const c of st) chunks.push(c);
  const body = Buffer.concat(chunks), token = h[":path"].split("/").pop(), host = h["x-test-host"];
  let r = check(h, body);
  if (r && r[1] !== "ExpiredProviderToken") apple.bad.push(r[1]);
  r ??= apple.answer.get(token)?.(host) ?? [200];
  if (r === "cut") return st.close(http2.constants.NGHTTP2_INTERNAL_ERROR);
  if (r === "silent") return;
  apple.got.push({ token, host, status: r[0], body: JSON.parse(body) });
  st.respond({ ":status": r[0], "content-type": "application/json" }); st.end(r[1] ? JSON.stringify({ reason: r[1] }) : "");
});
await new Promise((r) => server.listen(0, "127.0.0.1", r)); cleanup.push(() => server.close());

// ---- throwaway database with the group call SQL, and five made-up people
const sqlFile = (n) => join(repo, "webapp/server-changes", n);
const files = (process.env.SQL_FILES ?? "NOT_APPLIED_09_group_calls.sql,NOT_APPLIED_09b_group_calls_call_again.sql,NOT_APPLIED_09c_group_calls_two_devices.sql,NOT_APPLIED_09d_group_calls_ring_once.sql,NOT_APPLIED_09e_group_calls_shared_phone.sql").split(",");
const s = await startServer({ extraSql: files.map(sqlFile) }); cleanup.push(() => s.stop());
async function person(name) {
  const c = createClient(s.url, s.anonKey, { auth: { persistSession: false, autoRefreshToken: false } });
  const { data, error } = await c.auth.signUp({ email: `${name.toLowerCase()}@example.com`, password: "made-up-pass-1" }); if (error) throw error;
  await s.sql("insert into profiles(id,email,name) values($1,$2,$3) on conflict (id) do update set name=excluded.name", [data.user.id, data.user.email, name]);
  return { c, id: data.user.id, name, jwt: data.session.access_token };
}
const [ana, ben, cam, dee, eve, gone] = await Promise.all(["Ana", "Ben", "Cam", "Dee", "Eve", "Gone"].map(person));
// The test server keeps its admin key to itself; its real "delete account" run hands it to the settings we read here.
await gone.c.functions.invoke("delete-account"); const adminKey = globalThis.Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
const tok = () => crypto.randomBytes(32).toString("hex");
async function phone(p, platform = "ios", token = tok()) {
  const id = crypto.randomUUID().toUpperCase(), { error } = await p.c.from("group_call_devices").upsert({ device_id: id, user_id: p.id, platform, app_version: "2.0", voip_token: platform === "ios" ? token : null });
  if (error) throw error; return { id, token };
}
const rpc = async (p, fn, args) => { const { data, error } = await p.c.rpc(fn, args); if (error) throw new Error(error.message); return data; };
const call = (p, who, kind = "video") => rpc(p, "create_group_call", { p_invitees: who.map((w) => w.id), p_kind: kind });
const invite = (p, id, w) => rpc(p, "invite_to_group_call", { p_call_id: id, p_user_id: w.id });
const state = (p, id, st) => rpc(p, "set_group_call_state", { p_call_id: id, p_state: st });

// ---- the function itself
const fnDir = join(work, "functions/send-group-call-push"); mkdirSync(fnDir, { recursive: true });
cpSync(source, join(fnDir, "index.ts")); cpSync(join(repo, "supabase/functions/_shared_cors.ts"), join(work, "functions/_shared_cors.ts")); cpSync(join(here, "group-push-host.ts"), join(work, "host.ts"));
writeFileSync(join(work, "deno.json"), JSON.stringify({ imports: { "https://esm.sh/@supabase/supabase-js@2": "npm:@supabase/supabase-js@2.45.4", "https://esm.sh/jose@5": "npm:jose@5.9.6" } }));
const [deno, pre] = process.env.DENO ? [process.env.DENO, []] : ["npx", ["--yes", "deno@2"]];
const cfg = ["--config", join(work, "deno.json"), "--node-modules-dir=none"];
execFileSync(deno, [...pre, "check", ...cfg, join(fnDir, "index.ts")], { cwd: work, stdio: "pipe" });
const { HTTP_PROXY, HTTPS_PROXY, ALL_PROXY, http_proxy, https_proxy, all_proxy, ...clean } = process.env;
async function start(extra = {}) {
  const p = spawn(deno, [...pre, "run", ...cfg, "--cached-only", "--allow-env", "--allow-read=" + work, "--allow-net=127.0.0.1", join(work, "host.ts")], { cwd: work, detached: true, env: { ...clean,
    TEST_APPLE: `https://127.0.0.1:${server.address().port}`, TEST_CA: readFileSync(join(work, "c.pem"), "utf8"), TEST_FUNCTION: pathToFileURL(join(fnDir, "index.ts")).href,
    SUPABASE_URL: s.url, SUPABASE_ANON_KEY: s.anonKey, SUPABASE_SERVICE_ROLE_KEY: adminKey, APNS_KEY_ID: KEY_ID, APNS_TEAM_ID: TEAM, APNS_BUNDLE_ID: BUNDLE, APNS_ENV: "production",
    APNS_KEY_P8: privateKey.export({ type: "pkcs8", format: "pem" }).replaceAll("\n", "\\n"), ...extra } });
  let out = ""; const stop = () => { try { process.kill(-p.pid); } catch { /* already gone */ } }; cleanup.push(stop);
  const port = await new Promise((res, rej) => { const on = (d) => { out += d; const m = out.match(/READY (\d+)/); if (m) res(m[1]); }; p.stdout.on("data", on); p.stderr.on("data", on); p.on("exit", () => rej(new Error("the function didn't start:\n" + out))); });
  return { stop, log: () => out, ring: async (who, body) => { const r = await fetch(`http://127.0.0.1:${port}/`, { method: "POST", headers: who ? { authorization: "Bearer " + who.jwt } : {}, body: JSON.stringify(body) }); return { status: r.status, ...(await r.json()) }; } };
}
let fn = await start();
const ring = (p, id) => fn.ring(p, { call_id: id });
async function step(name, run) {
  await s.sql("delete from group_calls"); await s.sql("delete from group_call_devices"); await s.sql("delete from blocks"); await s.sql("update profiles set settings='{}'");
  apple.got = []; apple.bad = []; apple.answer.clear(); s.errors.length = 0;
  try { await run(); same(apple.bad, [], "Apple would have refused"); passed++; console.log("PASS " + name); } catch (e) { failed++; console.log(`FAIL ${name}\n     ${e.message}`); }
}
const rang = () => apple.got.filter((g) => g.status === 200).map((g) => g.token).sort();

try {
  await step("Two closed iPhones ring, with the right message for each", async () => {
    const b = await phone(ben), c = await phone(cam), id = await call(ana, [ben, cam]), r = await ring(ana, id);
    ok(r.status === 200 && r.sent, "not sent: " + JSON.stringify(r)); same(rang(), [b.token, c.token].sort(), "wrong phones");
    const m = apple.got.find((g) => g.token === b.token);
    same({ ...m.body, participants: 0 }, { type: "group_call", kind: "group", group_call_id: id, caller_id: ana.id, caller_name: "Ana", video: true, participants: 0 }, "wrong message");
    same(m.host, "api.push.apple.com", "wrong Apple server");
  });
  await step("The other people named on the screen don't include yourself (the iPhone shows \"Ana + 1\")", async () => {
    const b = await phone(ben), c = await phone(cam), id = await call(ana, [ben, cam]); await ring(ana, id);
    same(apple.got.find((g) => g.token === b.token).body.participants, ["Cam"], "Ben's screen"); same(apple.got.find((g) => g.token === c.token).body.participants, ["Ben"], "Cam's screen");
  });
  await step("A voice call says it's a voice call", async () => { await phone(ben); await ring(ana, await call(ana, [ben], "audio")); same(apple.got[0].body.video, false, "video"); });
  await step("One phone Apple doesn't answer for (line cut) doesn't stop the others", async () => {
    const b = await phone(ben), c = await phone(cam), d = await phone(dee); apple.answer.set(b.token, () => "cut");
    const r = await ring(ana, await call(ana, [ben, cam, dee])); same(rang(), [c.token, d.token].sort(), "phones that rang"); ok(r.sent, "should say it was sent");
  });
  await step("Apple stays silent for one phone: the others ring within 2 seconds, and it gives up on that one", async () => {
    const b = await phone(ben), c = await phone(cam); apple.answer.set(b.token, () => "silent");
    const id = await call(ana, [ben, cam]), t = Date.now(), done = ring(ana, id).catch(() => null); await new Promise((r) => setTimeout(r, 2000)); same(rang(), [c.token], "after 2 seconds");
    const r = await Promise.race([done, new Promise((r) => setTimeout(r, 15000, null))]); ok(r?.sent, `no answer after ${Date.now() - t} ms`);
  });
  await step("Adding one more person doesn't ring the first one again", async () => {
    const b = await phone(ben), c = await phone(cam), id = await call(ana, [ben]); await ring(ana, id); await invite(ana, id, cam); await ring(ana, id);
    same(rang(), [b.token, c.token].sort(), "phones that rang");
  });
  await step("Pressing it ten times at once rings a phone once", async () => {
    const b = await phone(ben), id = await call(ana, [ben]); await Promise.all(Array.from({ length: 10 }, () => ring(ana, id))); same(rang(), [b.token], "phones that rang");
  });
  await step("Calling someone again after no answer rings again", async () => {
    const b = await phone(ben), id = await call(ana, [ben]); await ring(ana, id); await state(ben, id, "missed").catch(() => {});
    await s.sql("update group_calls set ended_at=null"); await invite(ana, id, ben); const r = await ring(ana, id); ok(r.sent, JSON.stringify(r)); same(rang(), [b.token, b.token], "phones that rang");
  });
  await step("Apple is down: nothing rang, and trying again works", async () => {
    const b = await phone(ben), id = await call(ana, [ben]); apple.answer.set(b.token, () => [503, "ServiceUnavailable"]); const r = await ring(ana, id); ok(r.status === 200 && !r.sent, JSON.stringify(r));
    apple.answer.clear(); ok((await ring(ana, id)).sent, "second try"); same(rang(), [b.token], "phones that rang");
  });
  await step("Only the person who invited rings: someone else in the call can't ring for them", async () => {
    await phone(ben); await phone(cam); await phone(dee); const id = await call(ana, [ben, cam]); await state(ben, id, "joined"); await ring(ben, id); same(rang(), [], "Ben rang Ana's guest");
  });
  await step("Someone who answered, turned it down or was called too long ago isn't rung", async () => {
    await phone(ben); await phone(cam); await phone(dee); const id = await call(ana, [ben, cam, dee]); await state(ben, id, "joined"); await state(cam, id, "declined");
    await s.sql("update group_call_participants set invited_at=now()-interval '50 seconds' where user_id=$1", [dee.id]); const r = await ring(ana, id); ok(!r.sent, "sent"); same(rang(), [], "phones that rang");
  });
  await step("Blocked after the invite, either way round: no ring", async () => {
    await phone(ben); await phone(cam); const id = await call(ana, [ben, cam]); await s.sql("insert into blocks(blocker_id,blocked_id) values($1,$2),($2,$3)", [ben.id, ana.id, cam.id]);
    await ring(ana, id); same(rang(), [], "phones that rang");
  });
  await step("If the block list can't be read, nobody is rung by mistake", async () => {
    await phone(ben); const id = await call(ana, [ben]); await s.sql("alter table blocks rename to blocks_away"); try { await ring(ana, id); } finally { await s.sql("alter table blocks_away rename to blocks"); } same(rang(), [], "phones that rang");
  });
  for (const [what, set] of [["Allow calls", { privacy: { allowCalls: false } }], ["Call notifications", { notifications: { calls: false } }], ["All notifications", { notifications: { push: false } }]])
    await step(`"${what}" off: no ring`, async () => { await phone(ben); await s.sql("update profiles set settings=$2 where id=$1", [ben.id, set]); const r = await ring(ana, await call(ana, [ben])); ok(!r.sent, "sent"); same(rang(), [], "phones that rang"); });
  await step("Two iPhones of one person both ring; the same phone listed twice rings once", async () => {
    const a = await phone(ben), b = await phone(ben); await phone(ben, "ios", b.token); await ring(ana, await call(ana, [ben])); same(rang(), [a.token, b.token].sort(), "phones that rang");
  });
  await step("Android, web and a phone without a token get nothing from Apple", async () => {
    await phone(ben, "android"); await phone(cam, "web"); await phone(dee, "ios", null); const r = await ring(ana, await call(ana, [ben, cam, dee])); same([r.status, r.sent, apple.got.length, r.results.length], [200, false, 0, 3], "answer");
  });
  await step("An old iPhone (version 1.0, only in the old list) is never rung for a group call", async () => {
    await s.sql("insert into push_tokens(user_id,kind,token) values($1,'voip',$2) on conflict do nothing", [ben.id, tok()]); await ring(ana, await call(ana, [ben])); same(apple.got.length, 0, "messages to Apple");
  });
  await step("A phone on Apple's test server is found there", async () => {
    const b = await phone(ben); apple.answer.set(b.token, (h) => h === "api.push.apple.com" ? [400, "BadDeviceToken"] : [200]); ok((await ring(ana, await call(ana, [ben]))).sent, "not sent"); same(apple.got.map((g) => g.host), ["api.push.apple.com", "api.sandbox.push.apple.com"], "servers tried");
  });
  await step("App deleted (410): that phone's token is cleared, the other phone keeps its own", async () => {
    const a = await phone(ben), b = await phone(ben); apple.answer.set(a.token, () => [410, "Unregistered"]); ok((await ring(ana, await call(ana, [ben]))).sent, "other phone");
    const t = Object.fromEntries((await s.sql("select device_id, voip_token from group_call_devices")).map((d) => [d.device_id, d.voip_token])); same([t[a.id], t[b.id]], [null, b.token], "tokens");
  });
  await step("A phone that got a new token while Apple said 410 keeps the new one", async () => {
    const a = await phone(ben), fresh = tok(); let done; const saved = new Promise((r) => { done = r; });
    apple.answer.set(a.token, () => { done(s.sql("update group_call_devices set voip_token=$1 where device_id=$2", [fresh, a.id])); return [410, "Unregistered"]; });
    const id = await call(ana, [ben]), r = await ring(ana, id); await saved; ok(!r.sent, "sent"); same((await s.sql("select voip_token t from group_call_devices"))[0].t, fresh, "token");
  });
  await step("Apple's pass is made once and reused", async () => {
    const before = apple.tokens.size; await phone(ben); await phone(cam); await ring(ana, await call(ana, [ben, cam])); await ring(ana, await call(ana, [ben])); same([before <= 1, apple.tokens.size], [true, 1], "passes used");
  });
  await step("Pass expired with three phones waiting: one new pass, all three ring", async () => {
    for (const t of apple.tokens) apple.expired.add(t); await s.sql("update apns_token_cache set issued_at=now()"); const n = apple.tokens.size; await new Promise((r) => setTimeout(r, 1100));
    const t = [await phone(ben), await phone(cam), await phone(dee)].map((x) => x.token).sort(); await ring(ana, await call(ana, [ben, cam, dee])); same(rang(), t, "phones that rang"); same(apple.tokens.size - n, 1, "new passes");
  });
  await step("A very long name still fits in Apple's limit", async () => {
    await phone(ben); await s.sql("update profiles set name=repeat('😀',3000) where id=$1", [ana.id]); try { ok((await ring(ana, await call(ana, [ben]))).sent, "not sent"); } finally { await s.sql("update profiles set name='Ana' where id=$1", [ana.id]); }
  });
  await step("Strangers are refused: not signed in, not in the call, invited but not joined, left, ended, wrong or missing call", async () => {
    await phone(ben); const id = await call(ana, [ben, cam]);
    same([(await fn.ring(null, { call_id: id })).status, (await ring(eve, id)).status, (await ring(ben, id)).status, (await fn.ring(ana, {})).status, (await fn.ring(ana, { call_id: 5 })).status], [401, 403, 403, 400, 400], "answers");
    same((await ring(ana, crypto.randomUUID())).sent, false, "unknown call"); await state(ana, id, "left"); same((await ring(ana, id)).status, 403, "after leaving");
    await s.sql("update group_calls set ended_at=now()"); same((await ring(ana, id)).sent, false, "ended call"); same(apple.got.length, 0, "messages to Apple");
  });
  await step("The answer never shows a phone's token or id, whatever happened to that phone", async () => {
    const b = await phone(ben), c = await phone(cam, "android"), d = await phone(dee); apple.answer.set(d.token, () => "cut"); const r = await ring(ana, await call(ana, [ben, cam, dee]));
    same(r.results.map((x) => x.user_id).sort(), [ben.id, cam.id, dee.id].sort(), "people in the answer");
    for (const x of [b, c, d]) ok(!JSON.stringify(r).includes(x.id) && !JSON.stringify(r).includes(x.token) && !fn.log().includes(x.token), "token or id shown");
  });

  // ---- one phone, several people (NOT_APPLIED_09e): the app registers the phone for whoever is signed in
  const signIn = async (p, x, more = {}) => rpc(p, "register_group_call_device", { p_device_id: x.id, p_platform: "ios", p_app_version: "2.0", p_voip_token: x.token, ...more });
  const listed = () => s.sql("select device_id, user_id, voip_token from group_call_devices order by device_id");
  const refused = async (run, why, what) => { let m = ""; try { await run(); } catch (e) { m = e.message; } ok(m.includes(why), `${what}: ${m || "was allowed"}`); };
  const newPhone = () => ({ id: crypto.randomUUID().toUpperCase(), token: tok() });
  await step("Ben signs out without internet and Cam signs in on that phone: Ben's calls don't ring there, Cam's do", async () => {
    const x = newPhone(); await signIn(ben, x); await signIn(cam, x);
    ok(!(await ring(ana, await call(ana, [ben]))).sent, "Ben's call rang on Cam's phone"); same(rang(), [], "phones that rang");
    ok((await ring(ana, await call(ana, [cam]))).sent, "Cam wasn't rung"); same(rang(), [x.token], "phones that rang"); same(apple.got[0].body.participants, [], "names");
  });
  await step("Ben's other phone keeps ringing, and his late sign-out doesn't take the phone from Cam", async () => {
    const x = newPhone(), own = newPhone(); await signIn(ben, x); await signIn(ben, own); await signIn(cam, x);
    await ben.c.from("group_call_devices").delete().eq("device_id", x.id); await ring(ana, await call(ana, [ben, cam])); same(rang(), [x.token, own.token].sort(), "phones that rang");
  });
  await step("Ben signs in again on that phone: it's his again", async () => {
    const x = newPhone(); await signIn(ben, x); await signIn(cam, x); await signIn(ben, x); await ring(ana, await call(ana, [ben, cam])); same(apple.got.length, 1, "rings"); same((await listed()).map((d) => d.user_id), [ben.id], "owner");
  });
  await step("App removed and installed again (new id, same Apple token), other person: only the newest listing counts", async () => {
    const x = newPhone(), again = { id: crypto.randomUUID(), token: x.token.toUpperCase() }; await signIn(ben, x); await signIn(cam, again); same((await listed()).map((d) => [d.device_id, d.user_id]), [[again.id, cam.id]], "listed");
  });
  await step("Opening the app before Apple gave a token: the same person keeps the old one, a new person doesn't get it", async () => {
    const x = newPhone(); await signIn(ben, x); await signIn(ben, x, { p_voip_token: null }); same((await listed())[0].voip_token, x.token, "Ben's token");
    await signIn(cam, x, { p_voip_token: null }); same((await listed()).map((d) => [d.user_id, d.voip_token]), [[cam.id, null]], "after Cam signed in"); await signIn(cam, x); ok((await ring(ana, await call(ana, [cam]))).sent, "Cam isn't rung after the token came");
  });
  await step("Two people signing in on one phone ten times at once: one owner, one listing", async () => {
    const x = newPhone(); await Promise.all(Array.from({ length: 10 }, (_, i) => signIn(i % 2 ? ben : cam, i % 3 ? x : { ...x, id: crypto.randomUUID() }))); same((await listed()).length, 1, "listings");
  });
  await step("Nobody can sign up someone else's phone: not signed in, bad id, wrong kind of token, or writing the list directly", async () => {
    const x = newPhone(), anon = { c: createClient(s.url, s.anonKey, { auth: { persistSession: false } }) }; await signIn(ben, x);
    await refused(() => signIn(anon, x), "permission denied", "not signed in"); await refused(() => signIn(eve, { ...x, id: "1" }), "bad device id", "bad id"); await refused(() => signIn(eve, { ...x, id: null }), "bad device id", "no id");
    await refused(() => signIn(eve, newPhone(), { p_platform: "fridge" }), "bad platform", "platform"); await refused(() => signIn(eve, newPhone(), { p_app_version: "" }), "bad app version", "version");
    await refused(() => signIn(eve, newPhone(), { p_voip_token: "../x" }), "bad token", "token"); await refused(() => signIn(eve, newPhone(), { p_platform: "web" }), "bad token", "Apple token on a computer");
    same((await eve.c.from("group_call_devices").select("device_id")).data, [], "what Eve can read"); ok((await eve.c.from("group_call_devices").upsert({ device_id: x.id, user_id: eve.id, platform: "ios", app_version: "2.0" })).error, "Eve took the phone by writing the list");
    same((await listed()).map((d) => [d.device_id, d.user_id]), [[x.id, ben.id]], "listed");
  });
  await step("Android and computers can be listed the same way", async () => {
    const x = newPhone(), y = newPhone(); await signIn(ben, x, { p_platform: "android", p_voip_token: null, p_push_token: "made:up-token" }); await signIn(cam, x, { p_platform: "android", p_voip_token: null, p_push_token: "made:up-token" }); await signIn(dee, y, { p_platform: "web", p_voip_token: null });
    same((await rpc(ana, "group_calls_supported", { p_user_ids: [ben.id, cam.id, dee.id] })).sort(), [cam.id, dee.id].sort(), "who can take group calls");
  });
  fn.stop(); fn = await start({ APNS_KEY_P8: "" });
  await step("No Apple key on the server: a calm answer, no crash", async () => { await phone(ben); const r = await ring(ana, await call(ana, [ben])); same([r.status, r.sent, r.results?.[0]?.reason], [200, false, "apns not configured"], "answer"); });
} finally { for (const f of cleanup.reverse()) await f(); }
console.log(`\n${passed} of ${passed + failed} passed`);
process.exit(failed ? 1 : 0);
