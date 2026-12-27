// Test only: a private stand-in for the Let Talk backend. The database is a REAL Postgres, built from this
// repo's own SQL files, with its real access rules. Sign-in, file storage and the web API in front of it are
// small local versions, and "delete account" runs the repo's REAL function code. Translation and voices are
// made up. Nothing here uses a key or reaches the internet.
import http from "node:http";
import crypto from "node:crypto";
import { execFileSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, chmodSync, chownSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import pg from "pg";

const here = dirname(fileURLToPath(import.meta.url));
const repo = join(here, "../..");
const SECRET = crypto.randomBytes(32).toString("hex");
const ident = (s) => { if (!/^[a-z_][a-z0-9_]*$/i.test(s)) throw Object.assign(new Error("bad name " + s), { code: "PGRST100" }); return `"${s}"`; };
const b64 = (o) => Buffer.from(typeof o === "string" ? o : JSON.stringify(o)).toString("base64url");
const sign = (claims) => { const body = `${b64({ alg: "HS256", typ: "JWT" })}.${b64(claims)}`; return `${body}.${crypto.createHmac("sha256", SECRET).update(body).digest("base64url")}`; };
const verify = (tok) => {
  const [h, p, s] = String(tok ?? "").split(".");
  if (!s || crypto.createHmac("sha256", SECRET).update(`${h}.${p}`).digest("base64url") !== s) return null;
  const c = JSON.parse(Buffer.from(p, "base64url")); return c.exp && c.exp < Date.now() / 1000 ? null : c;
};

// The repo's SQL, in the order it was applied to the real project. Extra files (group calls) can be added.
export const SQL = ["supabase_schema.sql", ...["v2_appstore", "v3_qr_contacts", "v4_voice", "v5_message_translation", "v6_contact_sync", "v7_read_receipts_private_media", "v8_profile_photos", "v9_number_rules", "v10_apns_token_cache"].map((n) => `supabase_migration_${n}.sql`)];

export async function startServer({ port = 0, extraSql = [] } = {}) {
  // ---- throwaway database
  const work = mkdtempSync(join(tmpdir(), "lettalk-e2e-"));
  const bin = process.env.PG_BIN ?? join("/usr/lib/postgresql", readdirSync("/usr/lib/postgresql").sort((a, b) => a - b).at(-1), "bin");
  if (!existsSync(join(bin, "initdb"))) throw new Error("Postgres isn't installed (set PG_BIN)");
  const root = process.getuid() === 0;
  if (root) { const [uid, gid] = ["-u", "-g"].map((f) => Number(execFileSync("id", [f, "postgres"]))); chownSync(work, uid, gid); }
  chmodSync(work, 0o755);
  const asPg = (cmd) => execFileSync(root ? "su" : "bash", root ? ["postgres", "-s", "/bin/bash", "-c", cmd] : ["-c", cmd], { cwd: work, stdio: "pipe" });
  const dbPort = 20000 + Math.floor(Math.random() * 20000);
  asPg(`${bin}/initdb -U postgres -A trust -D ${work}/data && ${bin}/pg_ctl -D ${work}/data -o "-p ${dbPort} -k ${work} -c listen_addresses=''" -l ${work}/pg.log -w start`);
  const pool = new pg.Pool({ host: work, port: dbPort, user: "postgres", database: "postgres", max: 12 });
  pool.on("error", () => {});
  // PostgREST sends rows exactly as Postgres writes them to JSON, so ask Postgres for JSON instead of converting here.
  await pool.query(readFileSync(join(here, "00_supabase_stub.sql"), "utf8"));
  for (const f of [...SQL.map((f) => join(repo, f)), ...extraSql]) {
    try { await pool.query(readFileSync(f, "utf8")); } catch (e) { throw new Error(`${f}: ${e.message}`); }
  }
  const keys = new Map((await pool.query(`select c.relname t, array_agg(a.attname::text order by a.attnum) k from pg_index i join pg_class c on c.oid=i.indrelid join pg_attribute a on a.attrelid=c.oid and a.attnum=any(i.indkey) where i.indisprimary group by 1`)).rows.map((r) => [r.t, r.k]));

  /** Runs `fn` as the caller, so every access rule applies. */
  async function as(claims, fn) {
    const c = await pool.connect();
    try {
      await c.query("begin");
      await c.query(`set local role ${claims?.role === "service_role" ? "service_role" : claims?.sub ? "authenticated" : "anon"}`);
      await c.query("select set_config('request.jwt.claims', $1, true)", [JSON.stringify(claims ?? {})]);
      const r = await fn(c);
      await c.query("commit");
      return r;
    } catch (e) { await c.query("rollback").catch(() => {}); throw e; } finally { c.release(); }
  }

  // ---- web API: the query shapes supabase-js sends for this app
  const OPS = { eq: "=", neq: "<>", gt: ">", gte: ">=", lt: "<", lte: "<=", cs: "@>", ilike: "ilike", like: "like" };
  function cond(col, spec, args) {
    let not = false;
    if (spec.startsWith("not.")) { not = true; spec = spec.slice(4); }
    const dot = spec.indexOf("."), op = spec.slice(0, dot), val = spec.slice(dot + 1);
    let sql;
    if (op === "is") sql = `${ident(col)} is ${{ null: "null", true: "true", false: "false" }[val]}`;
    else if (op === "in") {
      const list = [...val.slice(1, -1).matchAll(/"((?:[^"\\]|\\.)*)"|([^,]+)/g)].map((m) => m[1]?.replace(/\\(.)/g, "$1") ?? m[2]);
      sql = list.length ? `${ident(col)} in (${list.map((v) => `$${args.push(v)}`).join(",")})` : "false";
    } else if (OPS[op]) sql = `${ident(col)} ${OPS[op]} $${args.push(op.endsWith("like") ? val.replaceAll("*", "%") : val)}`;
    else throw Object.assign(new Error("not covered by the test server: " + spec), { code: "PGRST100" });
    return not ? `not (${sql})` : sql;
  }
  function where(q, args) {
    const out = [];
    for (const [k, v] of q) {
      if (["select", "order", "limit", "offset", "on_conflict", "columns"].includes(k)) continue;
      if (k === "or") {
        out.push("(" + v.slice(1, -1).split(/,(?![^{(]*[)}])/).map((part) => { const i = part.indexOf("."); return cond(part.slice(0, i), part.slice(i + 1), args); }).join(" or ") + ")");
      } else out.push(cond(k, v, args));
    }
    return out.length ? " where " + out.join(" and ") : "";
  }
  async function rest(req, claims, path, q, raw) {
    const prefer = String(req.headers.prefer ?? ""), back = prefer.includes("return=representation");
    const body = raw.length ? JSON.parse(raw) : undefined;
    return as(claims, async (c) => {
      if (path.startsWith("rpc/")) {
        const fn = path.slice(4), names = Object.keys(body ?? {});
        const found = (await c.query(`select p.proretset, t.typname ret, (select json_object_agg(n, format_type(ty,null)) from unnest(p.proargnames, p.proargtypes::oid[]) x(n,ty)) args from pg_proc p join pg_type t on t.oid=p.prorettype where p.proname=$1 and p.pronamespace='public'::regnamespace`, [fn])).rows[0];
        if (!found || names.some((n) => !found.args?.[n])) throw Object.assign(new Error(`Could not find the function public.${fn}`), { code: "PGRST202", http: 404 });
        const call = `${ident(fn)}(${names.map((n) => `${ident(n)} => x.${ident(n)}`).join(",")})`;
        const from = names.length ? ` from json_to_record($1::json) x(${names.map((n) => `${ident(n)} ${found.args[n]}`).join(",")})` : "";
        const args = names.length ? [JSON.stringify(body)] : [];
        if (found.ret === "void") { await c.query(`select ${call}${from}`, args); return [204, null]; }
        if (found.proretset) {
          const src = names.length ? `json_to_record($1::json) x(${names.map((n) => `${ident(n)} ${found.args[n]}`).join(",")}), lateral ${call} r` : `${call} r`;
          return [200, (await c.query(`select coalesce(json_agg(r),'[]') j from ${src}`, args)).rows[0].j];
        }
        return [200, (await c.query(`select to_json(${call}) j${from}`, args)).rows[0].j];
      }
      const table = ident(path), args = [];
      const cols = (q.get("select") ?? "*").split(",").map((s) => (s === "*" ? "*" : ident(s))).join(",");
      if (req.method === "GET" || req.method === "HEAD") {
        const order = q.get("order")?.split(",").map((o) => { const [n, ...m] = o.split("."); return ident(n) + (m.includes("desc") ? " desc" : "") + (m.includes("nullslast") ? " nulls last" : ""); }).join(",");
        const sql = `select ${cols} from ${table}${where(q, args)}${order ? " order by " + order : ""}${q.get("limit") ? " limit " + Number(q.get("limit")) : ""}`;
        return [200, (await c.query(`select coalesce(json_agg(r),'[]') j from (${sql}) r`, args)).rows[0].j];
      }
      let sql;
      if (req.method === "POST") {
        const rows = Array.isArray(body) ? body : [body], names = [...new Set(rows.flatMap(Object.keys))];
        const list = names.map(ident).join(",");
        sql = `insert into ${table} (${list}) select ${list} from json_populate_recordset(null::${table}, $${args.push(JSON.stringify(rows))}::json)`;
        const res = prefer.match(/resolution=(merge|ignore)-duplicates/)?.[1];
        if (res) {
          const on = (q.get("on_conflict")?.split(",") ?? keys.get(path)).map(ident).join(",");
          sql += ` on conflict (${on}) do ${res === "ignore" ? "nothing" : "update set " + names.map((n) => `${ident(n)}=excluded.${ident(n)}`).join(",")}`;
        }
      } else if (req.method === "PATCH") {
        const names = Object.keys(body);
        sql = `update ${table} set ${names.map((n) => `${ident(n)}=(json_populate_record(null::${table}, $1::json)).${ident(n)}`).join(",")}`;
        args.push(JSON.stringify(body)); sql += where(q, args);
      } else if (req.method === "DELETE") sql = `delete from ${table}${where(q, args)}`;
      if (!back) { await c.query(sql, args); return [req.method === "POST" ? 201 : 204, null]; }
      return [req.method === "POST" ? 201 : 200, (await c.query(`with r as (${sql} returning ${cols}) select coalesce(json_agg(r),'[]') j from r`, args)).rows[0].j];
    });
  }

  // ---- sign-in
  const refresh = new Map(), hash = (p) => crypto.createHash("sha256").update("t" + p).digest("hex");
  const pub = (u) => ({ id: u.id, aud: "authenticated", role: "authenticated", email: u.email, user_metadata: u.raw_user_meta_data, app_metadata: {}, created_at: u.created_at });
  const session = (u) => {
    const rt = crypto.randomUUID(), exp = Math.floor(Date.now() / 1000) + 3600; refresh.set(rt, u);
    return { access_token: sign({ sub: u.id, role: "authenticated", aud: "authenticated", email: u.email, exp }), refresh_token: rt, token_type: "bearer", expires_in: 3600, expires_at: exp, user: pub(u) };
  };
  const log = { pushes: [], calls: [], emails: [] };
  async function auth(req, claims, path, q, raw) {
    const b = raw.length ? JSON.parse(raw) : {};
    const byEmail = async (e) => (await pool.query("select * from auth.users where email=$1", [String(e ?? "").toLowerCase()])).rows[0];
    if (path === "signup") {
      if (await byEmail(b.email)) return [422, { code: "user_already_exists", msg: "User already registered" }];
      const u = (await pool.query("insert into auth.users(email,password,raw_user_meta_data) values($1,$2,$3) returning *", [b.email.toLowerCase(), hash(b.password), b.data ?? {}])).rows[0];
      return [200, session(u)];
    }
    if (path === "token" && q.get("grant_type") === "refresh_token") { const u = refresh.get(b.refresh_token); return u ? [200, session(u)] : [400, { code: "refresh_token_not_found", msg: "Invalid Refresh Token" }]; }
    if (path === "token") { const u = await byEmail(b.email); return u?.password === hash(b.password) ? [200, session(u)] : [400, { code: "invalid_credentials", msg: "Invalid login credentials" }]; }
    if (path === "recover") { log.emails.push({ to: b.email, kind: "reset" }); return [200, {}]; }
    if (path === "logout") return [204, null];
    if (path === "user" && claims?.sub) { const u = (await pool.query("select * from auth.users where id=$1", [claims.sub])).rows[0]; return u ? [200, pub(u)] : [403, { code: "user_not_found", msg: "User not found" }]; }
    const del = path.match(/^admin\/users\/([\w-]+)$/);
    if (del && req.method === "DELETE" && claims?.role === "service_role") { await pool.query("delete from auth.users where id=$1", [del[1]]); return [200, {}]; }
    return [404, { msg: "auth " + path }];
  }

  // ---- files
  const files = new Map();
  async function storage(req, claims, path, q, raw) {
    let m;
    if ((m = path.match(/^object\/sign\/([\w-]+)\/(.+)$/))) {
      if (req.method === "GET") return verify(q.get("token"))?.url === `${m[1]}/${m[2]}` && files.has(`${m[1]}/${m[2]}`) ? [200, files.get(`${m[1]}/${m[2]}`)] : [400, { message: "InvalidJWT" }];
      const r = await as(claims, (c) => c.query("select 1 from storage.objects where bucket_id=$1 and name=$2", [m[1], m[2]]));
      return r.rowCount ? [200, { signedURL: `/object/sign/${m[1]}/${m[2]}?token=${sign({ url: `${m[1]}/${m[2]}`, exp: Date.now() / 1000 + JSON.parse(raw).expiresIn })}` }] : [400, { statusCode: "404", error: "not_found", message: "Object not found" }];
    }
    if ((m = path.match(/^object\/list\/([\w-]+)$/))) {
      const b = JSON.parse(raw), pre = b.prefix ? b.prefix.replace(/\/$/, "") + "/" : "";
      const r = await as(claims, (c) => c.query("select id,name from storage.objects where bucket_id=$1 and starts_with(name,$2) limit $3", [m[1], pre + (b.search ?? ""), b.limit ?? 100]));
      return [200, r.rows.map((o) => ({ id: o.id, name: o.name.slice(pre.length) })).filter((o) => !o.name.includes("/"))];
    }
    if ((m = path.match(/^object\/([\w-]+)$/)) && req.method === "DELETE") {
      const r = await as(claims, (c) => c.query("delete from storage.objects where bucket_id=$1 and name=any($2) returning name", [m[1], JSON.parse(raw).prefixes]));
      r.rows.forEach((o) => files.delete(`${m[1]}/${o.name}`)); return [200, r.rows];
    }
    if ((m = path.match(/^object\/([\w-]+)\/(.+)$/)) && req.method === "POST") {
      const type = String(req.headers["content-type"] ?? "");
      let file = { data: raw, type };
      if (type.startsWith("multipart/form-data")) {
        const form = await new Response(raw, { headers: { "content-type": type } }).formData();
        const part = [...form.values()].find((v) => typeof v !== "string"); file = { data: Buffer.from(await part.arrayBuffer()), type: part.type };
      }
      await as(claims, (c) => c.query("insert into storage.objects(bucket_id,name,owner,metadata) values($1,$2,$3,$4)", [m[1], m[2], claims?.sub ?? null, { size: file.data.length }]));
      files.set(`${m[1]}/${m[2]}`, file); return [200, { Key: `${m[1]}/${m[2]}`, Id: crypto.randomUUID(), path: m[2] }];
    }
    return [404, { message: "storage " + path }];
  }

  // ---- server functions
  let realDelete;
  async function functions(name, claims, raw, auth) {
    if (!claims?.sub) return [401, { error: "unauthorized" }];
    const b = raw.length ? JSON.parse(raw) : {};
    log.calls.push({ name, user: claims.sub, ...b });
    if (name === "translate") return api.translateDown ? [502, { error: "provider error" }] : [200, { translatedText: `[${b.target}] ${b.text}`, detectedLanguage: b.source ?? (/[áéíóúñ¿¡]/i.test(b.text) ? "es" : "en") }];
    if (name === "speak") return [200, { audio: tone().toString("base64"), voice: "test" }];
    if (name === "turn-credentials") return [200, { iceServers: [], ttl: 3600 }];
    if (name.endsWith("-push")) { log.pushes.push({ name, ...b }); return [200, { sent: true }]; }
    if (name === "delete-account") {
      realDelete ??= await loadFunction("delete-account");
      const r = await realDelete(new Request("http://x/", { method: "POST", headers: { Authorization: auth } })); return [r.status, await r.json()];
    }
    return [404, { error: "no function " + name }];
  }
  /** Runs the repo's own Deno function here, with its two outside needs (the library and the settings) swapped for local ones. */
  async function loadFunction(name) {
    const src = readFileSync(join(repo, "supabase/functions", name, "index.ts"), "utf8").replace(/"https:\/\/esm\.sh\/@supabase\/supabase-js@2"/, JSON.stringify(import.meta.resolve("@supabase/supabase-js")));
    const { transform } = await import("esbuild");
    const file = join(work, name + ".mjs"); let handler;
    globalThis.Deno = { serve: (h) => { handler = h; }, env: { get: (k) => ({ SUPABASE_URL: api.url, SUPABASE_ANON_KEY: api.anonKey, SUPABASE_SERVICE_ROLE_KEY: sign({ role: "service_role" }) })[k] } };
    writeFileSync(file, (await transform(src, { loader: "ts", format: "esm" })).code);
    await import(pathToFileURL(file)); return handler;
  }

  const cors = { "access-control-allow-origin": "*", "access-control-allow-headers": "*, authorization", "access-control-allow-methods": "*", "access-control-max-age": "600" };
  const HTTP = { 23505: 409, 23503: 409, 42501: 403, 42883: 404, "42P01": 404 };
  const server = http.createServer(async (req, res) => {
    const chunks = []; for await (const x of req) chunks.push(x);
    const raw = Buffer.concat(chunks), url = new URL(req.url, "http://x"), path = decodeURIComponent(url.pathname);
    const send = (code, body) => {
      if (body === null) { res.writeHead(code, cors); return res.end(); }
      if (body?.data) { res.writeHead(code, { ...cors, "content-type": body.type || "application/octet-stream" }); return res.end(body.data); }
      res.writeHead(code, { ...cors, "content-type": "application/json" }); res.end(JSON.stringify(body));
    };
    if (req.method === "OPTIONS") return send(200, null);
    const claims = verify(String(req.headers.authorization ?? "").replace(/^Bearer /, ""));
    try {
      const [, area, , ...restPath] = path.split("/"), p = restPath.join("/");
      if (area === "auth") return send(...await auth(req, claims, p, url.searchParams, raw));
      if (area === "rest") return send(...await rest(req, claims, p, url.searchParams, raw));
      if (area === "storage") return send(...await storage(req, claims, p, url.searchParams, raw));
      if (area === "functions") return send(...await functions(p, claims, raw, req.headers.authorization));
      send(404, { message: "no route" });
    } catch (e) {
      const code = e.http ?? HTTP[e.code] ?? 400;
      if (process.env.E2E_DEBUG || String(e.code).startsWith("PGRST")) console.log(`[server] ${code} ${req.method} ${path}${url.search} ${e.code} ${e.message}`);
      api.errors.push({ path, code: e.code, message: e.message });
      send(code, { code: String(e.code ?? ""), message: e.message, details: e.detail ?? null, hint: e.hint ?? null });
    }
  });
  server.on("upgrade", (_, s) => s.destroy()); // no live updates channel: the app must work by polling alone
  await new Promise((r) => server.listen(port, "127.0.0.1", r));
  const api = {
    url: `http://127.0.0.1:${server.address().port}`, anonKey: sign({ role: "anon" }), log, files, errors: [], translateDown: false,
    sql: async (text, args) => (await pool.query(text, args)).rows,
    async stop() {
      server.closeAllConnections(); server.close(); await pool.end();
      try { asPg(`${bin}/pg_ctl -D ${work}/data -m immediate stop`); } catch { /* already gone */ }
      rmSync(work, { recursive: true, force: true });
    },
  };
  return api;
}

/** A quarter second of quiet tone, so "translated voice" really plays. */
function tone() {
  const n = 2000, b = Buffer.alloc(44 + n); b.write("RIFF", 0); b.writeUInt32LE(36 + n, 4); b.write("WAVEfmt ", 8); b.writeUInt32LE(16, 16); b.writeUInt16LE(1, 20); b.writeUInt16LE(1, 22);
  b.writeUInt32LE(8000, 24); b.writeUInt32LE(8000, 28); b.writeUInt16LE(1, 32); b.writeUInt16LE(8, 34); b.write("data", 36); b.writeUInt32LE(n, 40);
  for (let i = 0; i < n; i++) b[44 + i] = 128 + Math.round(20 * Math.sin(i / 3)); return b;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const s = await startServer({ port: Number(process.env.PORT ?? 54321) });
  console.log(`VITE_SUPABASE_URL=${s.url}\nVITE_SUPABASE_ANON_KEY=${s.anonKey}\nCtrl+C stops it and deletes the database.`);
  process.on("SIGINT", () => s.stop().then(() => process.exit()));
}
