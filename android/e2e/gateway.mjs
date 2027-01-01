// Test only. Stands where Supabase's front door stands: sign-in and storage are small stand-ins, the database is a real Postgres + PostgREST
// with the project's own SQL files (all access rules on), and the Edge Functions are the project's own files, run as they are.
// Nothing here reaches the internet: outside addresses are refused, and there are no real keys.
import http from 'node:http'; import crypto from 'node:crypto'; import fs from 'node:fs'; import { SignJWT, jwtVerify } from 'jose';
const PORT = 5431, REST = 'http://127.0.0.1:5430', SECRET = new TextEncoder().encode(process.env.E2E_JWT); let HOUR = 3600;   // how long a sign-in lasts
const sign = (o, secs = HOUR) => new SignJWT(o).setProtectedHeader({ alg: 'HS256' }).setExpirationTime(Math.floor(Date.now() / 1000) + secs).sign(SECRET);
const service = await sign({ role: 'service_role' }, 86400), anon = await sign({ role: 'anon' }, 86400);
const realFetch = globalThis.fetch;
globalThis.fetch = (u, o) => ['127.0.0.1', 'localhost'].includes(new URL(u.url ?? u).hostname) ? realFetch(u, o) : (console.log('[outside, refused]', new URL(u.url ?? u).hostname), Promise.reject(new Error('outside calls are off in tests')));

// ---- the project's own Edge Functions
const fns = {}; const env = { SUPABASE_URL: `http://127.0.0.1:${PORT}`, SUPABASE_ANON_KEY: anon, SUPABASE_SERVICE_ROLE_KEY: service };
let loading; globalThis.Deno = { serve: h => { fns[loading] = h; }, env: { get: k => env[k] } };
for (const f of ['delete-account', 'match-contacts', 'send-message-push', 'send-voip-push']) {
  loading = f; const src = fs.readFileSync(`${process.env.E2E_FUNCTIONS}/${f}/index.ts`, 'utf8').replaceAll(/"https:\/\/esm\.sh\/(@supabase\/supabase-js|jose)@\d+"/g, '"$1"');
  fs.writeFileSync(`${process.env.E2E_WORK}/fn-${f}.mts`, src); await import(`${process.env.E2E_WORK}/fn-${f}.mts`);
}
// These two only pass on to paid outside services, so they are pretend here.
fns.translate = async q => { const b = await q.json(); return Response.json({ translatedText: `[${b.target}] ${b.text}`, detectedLanguage: b.source ?? 'en' }); };
fns.speak = async () => Response.json({ audio: tone().toString('base64'), voice: 'test' });
/** A quarter of a second of quiet tone, so a "translated voice" really plays. */
function tone() {
  const n = 2000, b = Buffer.alloc(44 + n); b.write('RIFF', 0); b.writeUInt32LE(36 + n, 4); b.write('WAVEfmt ', 8); b.writeUInt32LE(16, 16); b.writeUInt16LE(1, 20); b.writeUInt16LE(1, 22);
  b.writeUInt32LE(8000, 24); b.writeUInt32LE(8000, 28); b.writeUInt16LE(1, 32); b.writeUInt16LE(8, 34); b.write('data', 36); b.writeUInt32LE(n, 40);
  for (let i = 0; i < n; i++) b[44 + i] = 128 + Math.round(20 * Math.sin(i / 3)); return b;
}
fns['turn-credentials'] = async () => Response.json({ iceServers: [{ urls: ['stun:127.0.0.1:9'] }], ttl: 3600 });

const db = async (schema, path, method = 'GET', body, token = service) => {
  const r = await realFetch(REST + path, { method, headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json', 'accept-profile': schema, 'content-profile': schema, prefer: 'return=representation' }, body: body && JSON.stringify(body) });
  return { ok: r.ok, status: r.status, body: await r.json().catch(() => null) };
};
const files = new Map(), refresh = new Map(), hash = p => crypto.createHash('sha256').update('test' + p).digest('hex');
const pub = u => ({ id: u.id, aud: 'authenticated', role: 'authenticated', email: u.email, user_metadata: u.raw_user_meta_data ?? {}, app_metadata: {}, created_at: u.created_at });
const session = async u => { const rt = crypto.randomUUID(); refresh.set(rt, u); return { access_token: await sign({ sub: u.id, role: 'authenticated', aud: 'authenticated', email: u.email }), refresh_token: rt, token_type: 'bearer', expires_in: HOUR, expires_at: Math.floor(Date.now() / 1000) + HOUR, user: pub(u) }; };
const bearer = q => String(q.headers.authorization ?? '').replace(/^Bearer /, '');
const claims = async q => { try { return (await jwtVerify(bearer(q), SECRET)).payload; } catch { return null; } };
const send = (r, code, o, type = 'application/json') => { r.writeHead(code, { 'content-type': type }); r.end(Buffer.isBuffer(o) ? o : JSON.stringify(o)); };

async function auth(q, r, p, url, raw) {
  const b = raw.length ? JSON.parse(raw) : {}, user = async (k, v) => (await db('auth', `/users?${k}=eq.${encodeURIComponent(v)}`)).body?.[0];
  if (p === 'signup') {
    if (await user('email', b.email.toLowerCase())) return send(r, 422, { code: 422, error_code: 'user_already_exists', msg: 'User already registered' });
    const x = await db('auth', '/users', 'POST', { email: b.email.toLowerCase(), encrypted_password: hash(b.password), raw_user_meta_data: b.data ?? {} });
    return x.ok ? send(r, 200, await session(x.body[0])) : (console.log('[signup]', x.body), send(r, 500, { code: 500, msg: 'Database error saving new user' }));
  }
  if (p === 'token' && url.searchParams.get('grant_type') === 'refresh_token') {
    const u = refresh.get(b.refresh_token); refresh.delete(b.refresh_token);
    return u && await user('id', u.id) ? send(r, 200, await session(u)) : send(r, 400, { code: 400, error_code: 'refresh_token_not_found', msg: 'Invalid Refresh Token: Refresh Token Not Found' });
  }
  if (p === 'token') { const u = await user('email', String(b.email).toLowerCase()); return u?.encrypted_password === hash(b.password) ? send(r, 200, await session(u)) : send(r, 400, { code: 400, error_code: 'invalid_credentials', msg: 'Invalid login credentials' }); }
  if (p === 'logout' || p === 'recover') return send(r, 200, {});
  const c = await claims(q), m = p.match(/^admin\/users\/([\w-]+)$/);
  if (p === 'user') { const u = c?.sub && await user('id', c.sub); return u ? send(r, 200, pub(u)) : send(r, 403, { code: 403, error_code: 'user_not_found', msg: 'User from sub claim in JWT does not exist' }); }
  if (m && q.method === 'GET' && c?.role === 'service_role') { const u = await user('id', m[1]); return u ? send(r, 200, pub(u)) : send(r, 404, { msg: 'User not found' }); }
  if (m && q.method === 'DELETE' && c?.role === 'service_role') { const x = await db('auth', '/users?id=eq.' + m[1], 'DELETE'); return x.ok && x.body.length ? send(r, 200, {}) : send(r, 404, { msg: 'User not found' }); }
  send(r, 404, { msg: 'auth ' + p });
}

async function storage(q, r, p, url, raw) {
  const tok = bearer(q), row = (bucket, name, method = 'GET') => db('storage', `/objects?bucket_id=eq.${bucket}&name=eq.${encodeURIComponent(name)}`, method, undefined, tok); let m;
  if (q.method === 'GET' && (m = p.match(/^object\/sign\/([\w-]+)\/(.+)$/))) {
    const t = await jwtVerify(url.searchParams.get('token') ?? '', SECRET).catch(() => null), k = m[1] + '/' + m[2];
    return t?.payload.url === k && files.has(k) ? send(r, 200, files.get(k).bytes, files.get(k).type) : send(r, 400, { statusCode: '400', error: 'InvalidJWT', message: 'invalid signature' });
  }
  if (!await claims(q)) return send(r, 400, { statusCode: '403', error: 'Unauthorized', message: 'Invalid Compact JWS' });
  if ((m = p.match(/^object\/sign\/([\w-]+)\/(.+)$/))) return (await row(m[1], m[2])).body?.length ? send(r, 200, { signedURL: `/object/sign/${m[1]}/${encodeURI(m[2])}?token=${await sign({ url: m[1] + '/' + m[2] }, JSON.parse(raw).expiresIn)}` }) : send(r, 400, { statusCode: '404', error: 'not_found', message: 'Object not found' });
  if ((m = p.match(/^object\/list\/([\w-]+)$/))) {
    const b = JSON.parse(raw), pre = b.prefix ? b.prefix.replace(/\/$/, '') + '/' : '';
    const all = (await db('storage', `/objects?bucket_id=eq.${m[1]}`, 'GET', undefined, tok)).body ?? [];
    return send(r, 200, all.filter(o => o.name.startsWith(pre) && !o.name.slice(pre.length).includes('/') && o.name.slice(pre.length).includes(b.search ?? '')).map(o => ({ id: o.id, name: o.name.slice(pre.length) })));
  }
  if (q.method === 'DELETE' && (m = p.match(/^object\/([\w-]+)$/))) { const out = []; for (const n of JSON.parse(raw).prefixes) { const x = await row(m[1], n, 'DELETE'); if (x.body?.length) { files.delete(m[1] + '/' + n); out.push(...x.body); } } return send(r, 200, out); }
  if (q.method === 'POST' && (m = p.match(/^object\/([\w-]+)\/(.+)$/))) {
    const x = await realFetch(REST + '/objects', { method: 'POST', headers: { authorization: 'Bearer ' + tok, 'content-type': 'application/json', 'content-profile': 'storage', prefer: 'return=minimal' }, body: JSON.stringify({ bucket_id: m[1], name: m[2], owner: (await claims(q)).sub }) });
    if (x.status === 409) return send(r, 400, { statusCode: '409', error: 'Duplicate', message: 'The resource already exists' });
    if (!x.ok) return send(r, 400, { statusCode: '403', error: 'Unauthorized', message: 'new row violates row-level security policy' });
    files.set(m[1] + '/' + m[2], { bytes: raw, type: q.headers['content-type'] }); return send(r, 200, { Key: m[1] + '/' + m[2] });
  }
  send(r, 404, { message: 'storage ' + p });
}

// ---- the phone's test tells the desktop windows (desktop.mjs) what to do, and hears how it went
const lose = [];   // group call messages that will get lost (/__test/lose)
const jobs = []; let given = 0; const old = { until: 0 };   // old: one person gets the call's list of people as it was, for a few seconds (a slow answer)
function desk(q, r, p, url, raw) {
  if (p === 'next') return send(r, 200, given < jobs.length ? jobs[given++] : null);
  if (p === 'done') { const b = JSON.parse(raw); Object.assign(jobs[b.id], { ok: b.ok, note: b.note }); return send(r, 200, {}); }
  if (q.method === 'POST') { const j = { ...JSON.parse(raw), id: jobs.length }; jobs.push(j); return send(r, 200, j); }
  send(r, 200, jobs[Number(url.searchParams.get('id'))] ?? null);
}

http.createServer(async (q, r) => {
  try {
    // The desktop app is a web page on another address, so a browser asks first whether it may come in (Supabase answers the same way).
    r.setHeader('access-control-allow-origin', '*');
    if (q.method === 'OPTIONS') { r.writeHead(204, { 'access-control-allow-headers': q.headers['access-control-request-headers'] ?? '*', 'access-control-allow-methods': 'GET,POST,PATCH,PUT,DELETE,HEAD', 'access-control-max-age': '600' }); return r.end(); }
    const url = new URL(q.url, 'http://x'), p = url.pathname, chunks = []; for await (const c of q) chunks.push(c); const raw = Buffer.concat(chunks);
    if (p === '/__test/ready') return send(r, (await db('public', '/profiles?limit=1')).ok ? 200 : 503, {});
    if (p === '/__test/signins-last') { HOUR = Number(url.searchParams.get('seconds')); return send(r, 200, {}); }
    if (p.startsWith('/__test/desk')) return desk(q, r, p.slice(13), url, raw);
    if (p === '/__test/old-list') { Object.assign(old, { user: url.searchParams.get('user'), until: Date.now() + 1000 * url.searchParams.get('seconds'), list: null }); return send(r, 200, {}); }
    // The next group call message of this type from one person to another gets lost: the sender hears "saved", nobody ever sees it. Without type: how many got lost since.
    if (p === '/__test/lose') { const [type, from, to] = ['type', 'from', 'to'].map(n => url.searchParams.get(n)?.toLowerCase()); if (type) lose.push({ type, from, to, lost: false }); return send(r, 200, { lost: lose.filter(x => x.lost).length, waiting: lose.filter(x => !x.lost).length }); }
    if (p === '/__test/hours-pass') {   // this call's connection data gets two hours older, then the server's own hourly cleaning runs (v13). Answers how many were there and how many are left.
      const one = '?call_id=eq.' + url.searchParams.get('call'), old = new Date(Date.now() - 7200e3).toISOString(), n = {};
      for (const [t, at] of [['call_signals', 'received_at'], ['group_call_signals', 'created_at']]) { const x = await db('public', `/${t}${one}`, 'PATCH', { [at]: old }); if (!x.ok) throw new Error(JSON.stringify(x.body)); n.before = (n.before ?? 0) + x.body.length; }
      const x = await db('public', '/rpc/remove_old_call_data', 'POST', {}); if (!x.ok) throw new Error(JSON.stringify(x.body));
      n.left = 0; for (const t of ['call_signals', 'group_call_signals']) n.left += (await db('public', `/${t}${one}&${t === 'call_signals' ? 'received_at' : 'created_at'}=lte.${old}`)).body.length;
      console.log('[hours pass]', JSON.stringify(n)); return send(r, 200, n);
    }
    if (p === '/__test/files') return send(r, 200, [...files.keys()]);
    if (p === '/__test/users') return send(r, 200, (await db('auth', '/users?select=id,email')).body);
    if (p.startsWith('/__test/table/')) return send(r, 200, (await db('public', p.slice(13) + url.search)).body);   // the test looking straight into the database
    if (p.startsWith('/auth/v1/')) return await auth(q, r, p.slice(9), url, raw);
    if (p.startsWith('/storage/v1/')) return await storage(q, r, decodeURIComponent(p.slice(12)), url, raw);
    if (p.startsWith('/functions/v1/')) {
      const f = fns[p.slice(14)]; if (!f) return send(r, 404, { code: 'NOT_FOUND', message: 'Requested function was not found' });
      if (!await claims(q)) return send(r, 401, { code: 401, message: 'Invalid JWT' });
      const x = await f(new Request('http://127.0.0.1' + q.url, { method: q.method, headers: { authorization: q.headers.authorization, 'content-type': 'application/json' }, body: raw.length ? raw : undefined }));
      const t = await x.text(); console.log('[function]', p.slice(14), x.status, t.slice(0, 200)); r.writeHead(x.status, { 'content-type': 'application/json' }); return r.end(t);
    }
    if (p.startsWith('/rest/v1/')) {
      const h = {}; for (const n of ['content-type', 'prefer', 'accept', 'range']) if (q.headers[n]) h[n] = q.headers[n];
      const c = await claims(q); if (c) h.authorization = q.headers.authorization; else if (bearer(q).split('.').length === 3) return send(r, 401, { code: 'PGRST301', message: 'JWT expired' });
      if (q.method === 'POST' && p.endsWith('/group_call_signals') && lose.length) {
        const m = JSON.parse(raw), x = [m].flat().length === 1 && lose.find(x => { const o = [m].flat()[0]; return !x.lost && x.type === o.type.toLowerCase() && x.from === String(o.from_id).toLowerCase() && x.to === String(o.to_id).toLowerCase(); });
        if (x && c?.sub === x.from) { x.lost = true; console.log('[lost]', x.type, x.from, '->', x.to); r.writeHead(201); return r.end(); }
      }
      const stale = q.method === 'GET' && p.endsWith('/group_call_participants') && url.searchParams.get('call_id') && c?.sub === old.user && Date.now() < old.until;
      if (stale && old.list) return send(r, 200, old.list);
      const x = await realFetch(REST + p.slice(8) + url.search, { method: q.method, headers: h, body: raw.length ? raw : undefined });
      const t = Buffer.from(await x.arrayBuffer()); if (x.status >= 400) console.log('[rest]', x.status, q.method, q.url.slice(0, 160), t.toString().slice(0, 300));
      if (stale) old.list = t;
      r.writeHead(x.status, { 'content-type': x.headers.get('content-type') ?? 'application/json' }); return r.end(t);
    }
    send(r, 404, { message: 'no such address ' + p });
  } catch (e) { console.log('[gateway]', e); if (!r.headersSent) send(r, 500, { message: String(e) }); }
}).listen(PORT, '127.0.0.1', () => console.log('gateway ready'));
