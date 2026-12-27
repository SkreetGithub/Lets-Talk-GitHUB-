// Quick check that the throwaway server behaves before the emulator starts, and that the access rules really hold. Run by start.sh's caller.
const U = 'http://127.0.0.1:5431'; let bad = 0; const n = Date.now();
const go = async (who, method, path, body, h = {}) => { const r = await fetch(U + path, { method, headers: { 'content-type': 'application/json', ...(who && { authorization: 'Bearer ' + who.access_token }), ...h }, body: body && JSON.stringify(body) }); const t = await r.text(); let j; try { j = JSON.parse(t); } catch { j = t; } return { s: r.status, j }; };
const check = (what, ok, got) => { console.log(ok ? 'ok   ' : 'WRONG', what, ok ? '' : JSON.stringify(got)); if (!ok) bad++; };
const up = async name => (await go(null, 'POST', '/auth/v1/signup', { email: `${name}.${n}@example.test`, password: 'secret-1', data: { name, phone: '', gender: 'female' } })).j;
const a = await up('smoke-ana'), b = await up('smoke-ben'), c = await up('smoke-chi'), A = a.user.id, B = b.user.id, chat = [A, B].sort().join('_');
let x = await go(a, 'GET', `/rest/v1/profiles?id=eq.${A}&select=name`); check('signing up makes a profile', x.j[0]?.name === 'smoke-ana', x);
x = await go(a, 'POST', '/rest/v1/profiles?on_conflict=id', { id: A, email: a.user.email, name: 'Ana', phone: '' }, { prefer: 'return=minimal,resolution=merge-duplicates' }); console.log('note  saving the whole profile at sign-up answers', x.s, x.j?.message ?? '');
x = await go(b, 'PATCH', `/rest/v1/profiles?id=eq.${A}`, { name: 'Hacked' }, { prefer: 'return=representation' }); check("can't change someone else's profile", x.j.length === 0, x);
x = await go(a, 'POST', '/rest/v1/chats', { id: chat, participants: [A, B] }); check('open a chat', x.s === 201, x);
x = await go(a, 'POST', '/rest/v1/messages', { id: 'S' + n, chat_id: chat, sender_id: A, receiver_id: B, content: 'hi' }); check('send a message', x.s === 201, x);
x = await go(c, 'GET', `/rest/v1/messages?chat_id=eq.${chat}`); check("a stranger can't read it", x.j.length === 0, x);
x = await go(c, 'POST', `/storage/v1/object/chat-files/${chat}/x.jpg`, { no: 1 }); check("a stranger can't add files to the chat", x.s === 400, x);
x = await go(null, 'GET', '/rest/v1/messages'); check('nobody signed in sees nothing', Array.isArray(x.j) && x.j.length === 0, x);
x = await go(c, 'POST', '/functions/v1/delete-account'); check('delete-account (the real function)', x.j?.deleted === true, x);
x = await go(c, 'GET', '/auth/v1/user'); check('and the account is gone', x.s === 403, x);
for (const p of [a, b]) await go(p, 'POST', '/functions/v1/delete-account');
process.exit(bad ? 1 : 0);
