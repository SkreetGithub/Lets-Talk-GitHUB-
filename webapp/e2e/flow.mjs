// The whole journey, in real browser windows, against a private throwaway backend (server.mjs): made-up people
// sign up, find each other, write, call with live subtitles, block, change settings and delete an account.
//   npm run e2e            (add E2E_SHOTS=folder to keep pictures, E2E_ONLY=text to print more from the server)
import { openApp } from "./lib.mjs";
const { s, base, browser, people, person, step, ok, until, shot, nav, settingsPage, row, bubble, signUp, finish } = await openApp();

const ana = await person("ana", "en-US"), ben = await person("ben", "es-ES"), cam = await person("cam", "en-US");
try {
  await step("Three people sign up and each gets their own number", async () => {
    await signUp(ana, "Ana Rivers", ["Georgia", "404"]); await signUp(ben, "Ben Solano", ["Florida", "305"]); await signUp(cam, "Cam Doe", ["Texas", "214"]);
    ok(/^\(404\) \d{3}-\d{4}$/.test(ana.phone), "number not saved: " + ana.phone); ok(new Set([ana.phone, ben.phone, cam.phone]).size === 3, "numbers repeat");
  });
  await step("The app opens in the computer's language", async () => { ok(await ben.page.locator("html").getAttribute("lang") === "es", "not Spanish"); });
  await step("Everyone agrees before anything is translated", async () => {
    ok(!s.log.calls.some((c) => c.name === "translate"), "text was sent before anyone agreed");
    for (const w of [ana, ben, cam]) await w.page.locator(".consent .btn.primary").click();
  });
  await step("Contacts: add someone by Let Talk number", async () => {
    await nav(ana, 2); await ana.page.locator(".head-actions .accent").click();
    await ana.page.locator(".modal input").first().fill(ben.phone); await ana.page.locator(".modal .btn.primary").click();
    await ana.page.locator(".contact-hero h2", { hasText: "Ben Solano" }).waitFor();
    ok((await row("select contact_user_id c from contacts where owner_id=$1", [ana.id])).c === ben.id, "contact isn't linked to Ben");
  });
  await step("Contacts: a number nobody has says so", async () => {
    await ana.page.locator(".head-actions .accent").click(); await ana.page.locator(".modal input").first().fill("(212) 000-0000"); await ana.page.locator(".modal .btn.primary").click();
    await ana.page.locator(".modal .form-error", { hasText: "isn't on Let Talk yet" }).waitFor(); await ana.page.keyboard.press("Escape");
  });
  let qrPng;
  await step("Contacts: add someone from a picture of their QR code", async () => {
    await nav(cam, 2); await cam.page.locator(".head-actions button").first().click(); qrPng = await cam.page.locator(".qr").screenshot(); await cam.page.keyboard.press("Escape");
    await ana.page.locator(".head-actions .accent").click();
    await ana.page.locator('.modal input[type="file"]').setInputFiles({ name: "code.png", mimeType: "image/png", buffer: qrPng });
    await ana.page.locator(".contact-hero h2", { hasText: "Cam Doe" }).waitFor();
  });
  await step("Contacts: scan a QR code with the camera", async () => {
    await ana.page.evaluate(async (b64) => {
      const img = new Image(); img.src = "data:image/png;base64," + b64; await img.decode();
      const c = document.createElement("canvas"); c.width = 640; c.height = 480; const g = c.getContext("2d");
      window.__qr = setInterval(() => { g.fillStyle = "#ddd"; g.fillRect(0, 0, 640, 480); g.drawImage(img, 200, 120, 240, 240); }, 50);
      window.__gum = navigator.mediaDevices.getUserMedia; navigator.mediaDevices.getUserMedia = async () => c.captureStream(20);
    }, qrPng.toString("base64"));
    await s.sql("delete from contacts where owner_id=$1 and contact_user_id=$2", [ana.id, cam.id]);
    await ana.page.locator(".head-actions .accent").click(); await ana.page.locator(".modal .file-btn").first().click();
    await until(() => row("select 1 from contacts where owner_id=$1 and contact_user_id=$2", [ana.id, cam.id]), "the code was not read");
    await ana.page.evaluate(() => { clearInterval(window.__qr); navigator.mediaDevices.getUserMedia = window.__gum; });
  });

  await step("Chat: a message arrives translated, with an unread count", async () => {
    await ana.page.locator(".row", { hasText: "Ben Solano" }).click(); await ana.page.locator(".action").first().click();
    await ana.page.locator(".composer textarea").fill("See you at eight?"); await ana.page.keyboard.press("Enter");
    await ben.page.locator(".row.unread", { hasText: "Ana Rivers" }).waitFor();
    ok(await ben.page.locator(".unread-badge").innerText() === "1", "unread count isn't 1"); ok((await ben.page.title()).startsWith("(1)"), "no count in the window title");
  });
  await step("Chat: opening it shows the translation, clears the count and tells the sender it was read", async () => {
    await ben.page.locator(".row", { hasText: "Ana Rivers" }).click(); await bubble(ben, "[es] See you at eight?").waitFor();
    await until(async () => (await ben.page.locator(".unread-badge").count()) === 0 && (await ben.page.title()) === "Let Talk", "the unread count never cleared");
    await ana.page.locator(".receipt").waitFor();
  });
  await step("Chat: the original is one click away", async () => { await ben.page.locator(".tr-toggle").first().click(); await ben.page.locator(".bubble .text", { hasText: /^See you at eight\?$/ }).waitFor(); });
  await step("Chat: the answer comes back in the other language", async () => { await ben.page.locator(".composer textarea").fill("Claro que sí"); await ben.page.keyboard.press("Enter"); await bubble(ana, "[en] Claro que sí").waitFor(); await shot(ana, "chat"); });
  await step("Chat: copy a message", async () => { await ana.page.locator(".msg.in").first().hover(); await ana.page.locator(".msg.in .msg-copy").first().click(); ok(await ana.page.evaluate(() => navigator.clipboard.readText()) === "[en] Claro que sí", "copied something else"); });
  await step("Chat: a photo and a document arrive and open", async () => {
    const f = ana.page.locator('.composer input[type="file"]');
    await f.setInputFiles({ name: "p.png", mimeType: "image/png", buffer: qrPng });
    await until(() => ben.page.evaluate(() => { const i = document.querySelector(".att-img"); return i?.complete && i.naturalWidth > 0; }), "the photo did not open for Ben");
    await f.setInputFiles({ name: "plan ñ.txt", mimeType: "text/plain", buffer: Buffer.from("the plan") });
    const href = await until(() => ben.page.locator(".att-file").getAttribute("href", { timeout: 9000 }), "no document"); ok(await (await fetch(href)).text() === "the plan", "wrong file");
  });
  await step("Chat: someone outside the chat can't open its files", async () => {
    const o = await row("select name from storage.objects where bucket_id='chat-files' limit 1");
    const r = await cam.page.evaluate(async ({ url, name }) => { const t = JSON.parse(localStorage.getItem("lettalk-auth")).access_token; return (await fetch(`${url}/storage/v1/object/sign/chat-files/${name}`, { method: "POST", headers: { authorization: "Bearer " + t, "content-type": "application/json" }, body: '{"expiresIn":60}' })).status; }, { url: s.url, name: o.name });
    ok(r === 400, "Cam got in: " + r);
  });
  await step("Chat: a voice message records, sends and plays", async () => {
    await ana.page.locator(".composer .send").click(); await ana.page.locator(".rec-dot").waitFor(); await ana.page.waitForTimeout(1200); await ana.page.locator(".composer .send").click();
    await until(() => ben.page.evaluate(() => { const a = document.querySelector(".bubble audio"); return a && a.readyState >= 1 && !a.error; }), "the voice message can't be played");
  });
  await step("Chat: share a location and a contact, readable by the iPhone app", async () => {
    await ana.page.locator(".composer .menu-wrap .icon-btn").click(); await ana.page.locator(".composer .menu button").nth(1).click(); await ben.page.locator('.bubble a[href*="33.75"]').waitFor();
    await ana.page.locator(".composer .menu-wrap .icon-btn").click(); await ana.page.locator(".composer .menu button").nth(2).click(); await ana.page.locator(".modal .row", { hasText: "Cam Doe" }).click();
    await ben.page.locator(".contact-card", { hasText: "Cam Doe" }).waitFor();
    const c = JSON.parse((await row("select content from messages where type='contact'")).content); for (const k of ["id", "name", "phone", "email"]) ok(typeof c[k] === "string", "the iPhone needs " + k);
    await ben.page.locator(".contact-card .btn").click(); await until(() => row("select 1 from contacts where owner_id=$1 and contact_user_id=$2", [ben.id, cam.id]), "Ben couldn't save the shared contact");
  });
  await step("Offline: a banner shows, sending fails honestly, and Send Again delivers it exactly once", async () => {
    await ana.ctx.setOffline(true); await ana.page.locator(".offline-bar").waitFor();
    await ana.page.locator(".composer textarea").fill("Sent from a tunnel"); await ana.page.keyboard.press("Enter"); await ana.page.locator(".msg.failed").waitFor(); await shot(ana, "offline");
    ok(!(await row("select 1 from messages where content='Sent from a tunnel'")), "it was sent while offline?");
    await ana.ctx.setOffline(false); await ana.page.locator(".retry").click(); await bubble(ben, "[es] Sent from a tunnel").waitFor();
    ok(Number((await row("select count(*) n from messages where content='Sent from a tunnel'")).n) === 1, "sent more than once"); ok(await ana.page.locator(".offline-bar").count() === 0, "banner stayed");
  });
  await step("Background: a new message shows a translated notification", async () => {
    await ben.page.evaluate(() => { document.hasFocus = () => false; Object.defineProperty(document, "visibilityState", { get: () => "hidden", configurable: true }); });
    await ana.page.locator(".composer textarea").fill("Ping"); await ana.page.keyboard.press("Enter");
    const n = await until(() => ben.page.evaluate(() => window.__notes[0]), "no notification"); ok(n.title === "Ana Rivers" && n.body === "[es] Ping", JSON.stringify(n));
    await ben.page.evaluate(() => { delete document.hasFocus; delete document.visibilityState; });
  });

  await step("Call: video rings, connects and both people see each other", async () => {
    await ana.page.locator(".chat-actions .icon-btn").nth(1).click(); await ben.page.locator(".call-controls.incoming").waitFor(); await shot(ben, "ringing");
    await ben.page.locator(".round.accept").first().click();
    for (const w of [ana, ben]) await until(() => w.page.evaluate(() => { const v = document.querySelector(".remote-video"); return v && v.videoWidth > 0 && !v.classList.contains("hidden"); }), "no video from the other side", 20000);
  });
  await step("Call: what I say appears as subtitles in the other person's language, both ways", async () => {
    await until(() => ana.page.locator(".hearing").count(), "Ana never learned Ben's language"); await until(() => ben.page.locator(".hearing").count(), "Ben never learned Ana's language");
    await until(() => ana.page.evaluate(() => window.say("Can you hear me")), "not listening"); await ben.page.locator(".sub-main", { hasText: "[es] Can you hear me" }).waitFor();
    await until(() => s.log.calls.some((c) => c.name === "speak" && c.user === ben.id && c.language === "es"), "the translation wasn't spoken");
    await ben.page.waitForTimeout(3500); await until(() => ben.page.evaluate(() => window.say("Perfectamente")), "not listening"); await ana.page.locator(".sub-main", { hasText: "[en] Perfectamente" }).waitFor(); await shot(ana, "call");
  });
  await step("Call: muted means nothing I say is translated", async () => {
    await ana.page.locator(".call-controls .round").first().click(); const before = s.log.calls.filter((c) => c.name === "translate").length;
    await ana.page.evaluate(() => window.say("This is private")); await ana.page.waitForTimeout(1500);
    ok(s.log.calls.filter((c) => c.name === "translate").length === before, "muted speech was sent"); await ana.page.locator(".call-controls .round").first().click();
  });
  await step("Call: camera off and on again during the call", async () => {
    const cam2 = ana.page.locator(".call-controls .round").nth(1); await cam2.click(); await ben.page.locator(".remote-video.hidden").waitFor({ state: "attached" }); await cam2.click(); await ben.page.locator(".remote-video:not(.hidden)").waitFor();
  });
  await step("Call: hanging up ends it for both, and it's in the history with its length", async () => {
    await ana.page.locator(".round.end").click(); for (const w of [ana, ben]) await w.page.locator(".call").waitFor({ state: "detached" });
    await nav(ana, 1); await ana.page.locator(".row", { hasText: /\d:\d\d/ }).first().waitFor(); const c = await row("select status, answered_at from calls order by created_at desc limit 1"); ok(c.status === "ended" && c.answered_at, JSON.stringify(c));
  });
  const callBen = () => ana.page.locator(".row", { hasText: "Ben Solano" }).first().locator(".row-actions button").first().click();
  const connected = async (w) => until(() => w.page.locator(".call-status", { hasText: /^\d+:\d\d$/ }).count(), "never connected", 20000);
  const lastCall = () => row("select status, ended_at from calls order by created_at desc limit 1");
  const comeBack = async () => { await ana.page.goto(base); await ana.page.locator(".shell").waitFor(); await nav(ana, 1); await ana.page.locator(".row", { hasText: "Ben Solano" }).first().waitFor(); };
  await step("Call: translation turned off stays off, and nothing I say is sent", async () => {
    await callBen(); await ben.page.locator(".round.accept").last().click(); await connected(ana); await until(() => ana.page.evaluate(() => !!window.__rec), "translation never started");
    await ana.page.locator(".call-controls .menu-wrap .round").click(); await ana.page.locator(".call-menu button").click(); await ana.page.waitForTimeout(2500);
    const before = s.log.calls.filter((c) => c.name === "translate").length; await ana.page.evaluate(() => window.say("Just between us")); await ana.page.waitForTimeout(1500);
    ok(await ana.page.locator(".call-controls .menu-wrap .round.on").count() === 0, "it switched itself back on"); ok(s.log.calls.filter((c) => c.name === "translate").length === before, "speech was still sent");
  });
  await step("Call: closing the window in the middle ends it for the other person within seconds", async () => {
    await connected(ben); const t0 = Date.now(); await ana.page.goto("about:blank"); await ben.page.locator(".call").waitFor({ state: "detached", timeout: 8000 });
    const c = await lastCall(); ok(c.status === "ended" && c.ended_at, "left open: " + c.status); ok(Date.now() - t0 < 8000, "too slow"); await comeBack();
  });
  await step("Call: closing the window while it rings stops the ringing and counts as missed", async () => {
    await callBen(); await ben.page.locator(".call-controls.incoming").waitFor(); await ana.page.waitForTimeout(500); await ana.page.goto("about:blank"); await ben.page.locator(".call").waitFor({ state: "detached", timeout: 8000 });
    ok((await lastCall()).status === "missed", "not marked missed"); await comeBack();
  });
  await step("Call: the other computer crashes, so I'm told it was cut off and the call is closed", async () => {
    await callBen(); await ben.page.locator(".round.accept").last().click(); await connected(ben);
    await ana.page.evaluate(() => { window.fetch = () => Promise.reject(new Error("crashed")); }); await ana.page.goto("about:blank");
    await ben.page.locator(".call-error", { hasText: "se cortó" }).waitFor({ timeout: 60000 }); await until(async () => (await lastCall()).status === "ended", "left open"); await ben.page.locator(".call").waitFor({ state: "detached" }); await comeBack();
  });
  await step("Call: declined says declined", async () => {
    await callBen(); await ben.page.locator(".round.decline").click(); await ana.page.locator(".call-status", { hasText: "Call declined" }).waitFor(); await ana.page.locator(".call").waitFor({ state: "detached" });
  });
  await step("Call: hanging up while it still rings stops the ringing", async () => {
    await callBen(); await ben.page.locator(".call-controls.incoming").waitFor(); await ana.page.locator(".round.end").click(); await ben.page.locator(".call").waitFor({ state: "detached" }); await ana.page.locator(".call").waitFor({ state: "detached" });
  });
  await step("Call: nobody answers for 45 seconds, so it's marked missed and Ben sees a missed call", async () => {
    await callBen(); await ben.page.locator(".call-controls.incoming").waitFor(); await ana.page.locator(".call-status", { hasText: "No answer" }).waitFor({ timeout: 60000 });
    await until(async () => (await row("select status from calls order by created_at desc limit 1")).status === "missed", "not marked missed"); await ben.page.locator(".call").waitFor({ state: "detached" });
    await nav(ben, 1); await ben.page.locator(".row.missed").first().waitFor(); await ana.page.locator(".call").waitFor({ state: "detached" });
  });
  await step("Call: camera refused, so the call goes on as a voice call", async () => {
    await ana.page.evaluate(() => { const real = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices); window.__real = real; navigator.mediaDevices.getUserMedia = (c) => c.video ? Promise.reject(new DOMException("no", "NotAllowedError")) : real(c); });
    await ana.page.locator(".row", { hasText: "Ben Solano" }).first().locator(".row-actions button").nth(1).click(); await ana.page.locator(".call-error.soft").waitFor();
    await ben.page.locator(".round.accept").last().click(); await until(() => ana.page.locator(".call-status", { hasText: /^\d+:\d\d$/ }).count(), "never connected", 20000); await ana.page.locator(".round.end").click(); await ana.page.locator(".call").waitFor({ state: "detached" });
  });
  await step("Call: microphone refused explains what to do and rings nobody", async () => {
    await ana.page.evaluate(() => { navigator.mediaDevices.getUserMedia = () => Promise.reject(new DOMException("no", "NotAllowedError")); });
    const n = (await row("select count(*) n from calls")).n; await callBen(); await ana.page.locator(".call-error", { hasText: "Allow microphone" }).waitFor(); await shot(ana, "mic-refused"); ok((await row("select count(*) n from calls")).n === n, "a call was still made");
    await ana.page.evaluate(() => { navigator.mediaDevices.getUserMedia = window.__real; }); await ana.page.locator(".call").waitFor({ state: "detached" });
  });
  await step("Call: hanging up while the browser asks for the microphone rings nobody", async () => {
    await ana.page.evaluate(() => { navigator.mediaDevices.getUserMedia = (c) => new Promise((r) => setTimeout(() => r(window.__real(c)), 1500)); });
    const n = (await row("select count(*) n from calls")).n; await callBen(); await ana.page.locator(".round.end").click(); await ana.page.waitForTimeout(2500);
    ok((await row("select count(*) n from calls")).n === n, "it rang anyway"); await ana.page.evaluate(() => { navigator.mediaDevices.getUserMedia = window.__real; });
  });
  await step("Call: the person answering has no microphone, so the caller isn't left ringing", async () => {
    await ben.page.evaluate(() => { window.__real = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices); navigator.mediaDevices.getUserMedia = () => Promise.reject(new DOMException("no", "NotFoundError")); });
    await callBen(); await ben.page.locator(".round.accept").last().click(); await ana.page.locator(".call-status", { hasText: "Call declined" }).waitFor(); await ana.page.locator(".call").waitFor({ state: "detached" });
    await ben.page.evaluate(() => { navigator.mediaDevices.getUserMedia = window.__real; });
  });

  await step("Privacy: calls switched off are turned down without ringing", async () => {
    await settingsPage(ben, 7); await ben.page.locator(".toggle-row").nth(1).click(); await until(async () => (await row("select settings->'privacy'->>'allowCalls' v from profiles where id=$1", [ben.id])).v === "false", "not saved");
    await callBen(); await ana.page.locator(".call-status", { hasText: "Call declined" }).waitFor(); ok(await ben.page.locator(".call").count() === 0, "it rang"); await ana.page.locator(".call").waitFor({ state: "detached" });
    await ben.page.locator(".toggle-row").nth(1).click();
  });
  await step("Privacy: hiding online status really hides it, also after a restart", async () => {
    ok((await row("select is_online v from profiles where id=$1", [ben.id])).v, "Ben should start online");
    await ben.page.locator(".toggle-row").nth(0).click(); await until(async () => !(await row("select is_online v from profiles where id=$1", [ben.id])).v, "still online");
    let leaked = false; const watch = setInterval(async () => { if ((await row("select is_online v from profiles where id=$1", [ben.id]).catch(() => ({}))).v) leaked = true; }, 60);
    await ben.page.reload(); await ben.page.locator(".shell").waitFor(); await ben.page.waitForTimeout(2500); clearInterval(watch); ok(!leaked, "he was shown online");
  });
  await step("Settings: what we save is complete, so the iPhone app can read it, and iPhone-only choices survive", async () => {
    const set = (await row("select settings v from profiles where id=$1", [ben.id])).v;
    const need = { theme: 0, language: 0, sourceLanguage: 0, targetLanguage: 0, lastUpdated: 0, notifications: ["messages", "calls", "translations", "push"], privacy: ["showOnlineStatus", "allowCalls", "allowMessages", "shareLocation"], audio: ["volume", "ringtone", "vibration", "speakerMode"], video: ["quality", "autoStart", "mirrorFrontCamera"], translation: ["autoTranslate", "provider", "voiceEnabled", "confidence"], chatBubbles: ["sentColor", "receivedColor", "cornerRadius", "fontSize"], callInterface: ["background", "buttonColor", "textColor", "showWaveform"] };
    for (const [k, sub] of Object.entries(need)) { ok(k in set, "missing " + k); for (const x of sub || []) ok(x in set[k], `missing ${k}.${x}`); }
    await s.sql("update profiles set settings = jsonb_set(settings,'{theme}','\"ocean\"') where id=$1", [ben.id]);
    await settingsPage(ben, 6); await ben.page.locator(".toggle-row").first().click(); await until(async () => { const v = (await row("select settings v from profiles where id=$1", [ben.id])).v; return v.notifications.messages === false && v.theme === "ocean"; }, "the iPhone's theme was lost");
  });
  await step("Settings: dark, light and system colors", async () => {
    await settingsPage(ana, 4); const bg = () => ana.page.evaluate(() => getComputedStyle(document.body).backgroundColor); const light = await bg();
    await ana.page.locator(".seg button").nth(2).click(); await until(async () => (await bg()) !== light, "dark did nothing"); await shot(ana, "dark"); await ana.page.locator(".seg button").nth(1).click(); await until(async () => (await bg()) === light, "light did nothing");
  });
  await step("Settings: test the camera and microphone", async () => {
    await settingsPage(ana, 5); await ana.page.locator(".card .btn.ghost").click(); await until(() => ana.page.evaluate(() => document.querySelector(".device-test video")?.videoWidth > 0), "no picture"); ok(await ana.page.locator("select").first().locator("option").count() > 1, "no devices listed"); await shot(ana, "devices");
  });
  await step("Settings: a second computer uses the language on the account", async () => {
    const c2 = await browser.newContext({ locale: "en-US" }), p = await c2.newPage(); await p.goto(base); await p.locator('input[type="email"]').fill(ben.email); await p.locator('input[type="password"]').fill(ben.password); await p.locator("form button.primary").click(); await p.locator(".shell").waitFor();
    await until(async () => (await p.locator("html").getAttribute("lang")) === "es", "not Spanish"); ok((await row("select language v from profiles where id=$1", [ben.id])).v === "es", "the account's language was changed"); await c2.close();
  });

  await step("Settings: switching to Arabic changes the whole app and its direction, with no English left on the page", async () => {
    await settingsPage(cam, 2); await cam.page.locator(".page-body .lang-picker select").selectOption("ar"); await until(async () => (await cam.page.locator("html").getAttribute("dir")) === "rtl", "not right-to-left");
    await nav(cam, 4); const x = await cam.page.locator(".me-card bdi").evaluate((b) => { const r = document.createRange(), n = b.firstChild; const at = (i) => { r.setStart(n, i); r.setEnd(n, i + 1); return r.getBoundingClientRect().x; }; return at(0) < at(n.length - 1); }); ok(x, "the phone number reads backwards");
    for (const [i, name] of [[5, "devices"], [6, "notifications"], [7, "privacy"], [8, "account"]]) {
      await settingsPage(cam, i); await shot(cam, "arabic-" + name); const text = (await cam.page.locator(".page-body").innerText()).replaceAll(cam.email, "");
      const left = text.split("\n").filter((l) => (l.match(/[A-Za-z]{3,}/g) ?? []).filter((w) => !["Let", "Talk", "iPhone", "DELETE", "fake", "device", "Fake", "Default", "Audio", "Input", "Output"].includes(w)).length > 1); ok(!left.length, `${name}: ${left[0]}`);
    }
    await until(async () => (await row("select language v from profiles where id=$1", [cam.id])).v === "ar", "the account doesn't know, so notifications would come in English");
  });

  await step("Translator: translate, keep, swap and copy", async () => {
    await nav(ana, 3); await ana.page.locator(".tr-card textarea").fill("Good morning"); await ana.page.keyboard.press("Control+Enter"); await ana.page.locator(".tr-text", { hasText: "[es] Good morning" }).waitFor();
    await ana.page.locator(".tr-card").nth(1).locator(".icon-btn").nth(2).click(); await shot(ana, "translator"); await ana.page.locator(".page-head .btn").click(); await ana.page.locator(".modal .tr-hist", { hasText: "Good morning" }).waitFor(); await ana.page.keyboard.press("Escape");
    ok(await ana.page.locator(".tr-langs select").first().locator("option").count() === 45, "should offer 44 languages and Auto");
  });
  await step("Translator: says so when translation is down", async () => { s.translateDown = true; await ana.page.locator(".tr-card textarea").fill("Hello again"); await ana.page.locator(".tr-card .btn.primary").click(); await ana.page.locator(".tr-card .form-error").waitFor(); s.translateDown = false; });

  await step("Block and report: Ana stops seeing Ben, and the report is filed", async () => {
    await nav(ana, 0); await ana.page.locator(".row", { hasText: "Ben Solano" }).click(); await ana.page.locator(".chat-actions .menu-wrap .icon-btn").click(); await ana.page.locator(".menu button").nth(2).click(); await ana.page.locator(".modal textarea").fill("made-up report"); await ana.page.locator(".modal .btn.primary").click();
    await until(() => row("select 1 from reports where reporter_id=$1 and reported_id=$2 and details='made-up report'", [ana.id, ben.id]), "no report");
    await ana.page.locator(".chat-actions .menu-wrap .icon-btn").click(); await ana.page.locator(".menu button").nth(1).click(); await ana.page.locator(".composer.blocked").waitFor();
    await nav(ben, 0); await ben.page.locator(".row", { hasText: "Ana Rivers" }).click(); await ben.page.locator(".composer textarea").fill("Hello??"); await ben.page.keyboard.press("Enter"); await until(() => row("select 1 from messages where content='Hello??'"), "Ben's message wasn't stored");
    await ana.page.waitForTimeout(3000); ok(await bubble(ana, "Hello??").count() === 0, "Ana can read it"); await ben.page.locator(".chat-actions .icon-btn").first().click(); await ana.page.waitForTimeout(2500); ok(await ana.page.locator(".call").count() === 0, "a blocked person rang Ana");
    await ben.page.locator(".call").waitFor({ state: "detached" }); await ana.page.locator(".composer.blocked .link").click(); await ana.page.locator(".composer textarea").waitFor();
  });
  await step("Delete a chat for me only", async () => { await ana.page.locator(".chat-actions .menu-wrap .icon-btn").click(); await ana.page.locator(".menu .danger").click(); await until(async () => (await ana.page.locator(".row", { hasText: "Ben Solano" }).count()) === 0, "still listed"); ok(await ben.page.locator(".row", { hasText: "Ana Rivers" }).count() > 0, "Ben lost it too"); });

  await step("Opening without internet keeps you in the app (it used to ask for a new number)", async () => {
    await ana.page.route(s.url + "/**", (r) => r.abort()); await ana.page.reload(); await ana.page.locator(".shell").waitFor(); ok(await ana.page.locator(".number-card").count() === 0, "asked for a number"); await ana.page.unroute(s.url + "/**");
  });
  await step("Sign out, then a wrong password is refused with a clear message", async () => {
    await settingsPage(ana, 8); await ana.page.locator(".card", { has: ana.page.locator("svg") }).locator("button").first().click(); await ana.page.locator(".auth-form").waitFor(); ok(!(await row("select is_online v from profiles where id=$1", [ana.id])).v, "still shown online after signing out");
    await ana.page.locator('input[type="email"]').fill(ana.email); await ana.page.locator('input[type="password"]').fill("wrong"); await ana.page.locator("form button.primary").click(); await ana.page.locator(".form-error", { hasText: /password/i }).waitFor(); await shot(ana, "wrong-password");
    await ana.page.locator('input[type="password"]').fill(ana.password); await ana.page.locator("form button.primary").click(); await ana.page.locator(".shell").waitFor();
  });
  await step("Delete account removes the person, their messages and their files", async () => {
    await settingsPage(ana, 8); await ana.page.locator(".danger-zone .btn").click(); await ana.page.locator(".modal input").fill("DELETE"); await ana.page.locator(".modal .btn.danger").click(); await ana.page.locator(".auth-form").waitFor();
    for (const [t, w] of [["profiles", "id=$1"], ["messages", "sender_id=$1 or receiver_id=$1"], ["contacts", "owner_id=$1"], ["calls", "caller_id=$1 or callee_id=$1"], ["chats", "$1=any(participants)"], ["auth.users", "id::text=$1"]]) ok(Number((await row(`select count(*) n from ${t} where ${w}`, [ana.id])).n) === 0, "left behind in " + t);
    ok((await row("select count(*) n from storage.objects where bucket_id like 'chat-%'")).n === "0", "chat files left behind");
  });
  await step("No page crashed along the way", async () => { for (const [k, w] of Object.entries(people)) ok(!w.errors.length, `${k}: ${w.errors.join(" | ")}`); });
} catch (e) {
  await step("The journey ran to its end", () => { throw e; });
} finally { await finish(); }
