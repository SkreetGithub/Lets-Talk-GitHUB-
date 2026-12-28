// Every screen at laptop and large sizes, light and dark, with automatic checks for text that is cut off,
// text too faint to read, and controls outside the window. Pictures go to the folder given. Needs `npx vite`.
//   node scripts/gallery.mjs [folder] [--lang=de] [--size=1280] [--theme=dark] [--only=name]
import { createRequire } from "node:module";
const { chromium } = createRequire(import.meta.url)("playwright");
import { mkdirSync } from "node:fs";

const args = process.argv.slice(2);
const opt = (n) => args.find((a) => a.startsWith(`--${n}=`))?.split("=")[1];
const out = args.find((a) => !a.startsWith("--")) ?? "screenshots-local/gallery";
const base = process.env.BASE_URL ?? "http://localhost:5173";
const lang = opt("lang") ?? "en";
mkdirSync(out, { recursive: true });

// Positions, not words, so the same steps work in every language.
const nav = (n) => async (p) => { await p.locator("[data-nav]").first().waitFor(); await p.locator(`[data-nav=${n}]`).first().click(); };
const setting = (id) => async (p) => { await nav("settings")(p); await p.locator(`[data-page=${id}]`).click(); await p.waitForTimeout(150); };
const offerInstall = (p) => p.evaluate(() => { window.dispatchEvent(new Event("beforeinstallprompt")); }); // what Chrome sends
const screens = [
  ["signin", "/?mock"],
  ["signup", "/?mock", async (p) => { await p.locator("[data-testid=to-signup]").click(); }],
  ["sso", "/?mock=sso"],
  ["number", "/?mock=number", async (p) => { await p.locator("select").first().selectOption("Georgia"); await p.locator("select").nth(1).selectOption("404"); await p.locator(".number-option").first().click(); }],
  ["chats-empty", "/?mock=app"],
  ["chat", "/?mock=app", async (p) => { await p.locator(".row").first().click(); await p.locator(".bubble, .msg").first().waitFor(); }],
  ["chat-newest", "/?mock=app", async (p) => { await p.locator(".row").nth(2).click(); }],
  ["calls", "/?mock=app", nav("calls")],
  ["contacts", "/?mock=app", async (p) => { await nav("contacts")(p); await p.locator(".row").first().click(); }],
  ["translator", "/?mock=app", nav("translator")],
  ...["profile", "plan", "language", "voice", "appearance", "devices", "notifications", "privacy", "account", "help", "about"].map((id) => ["settings-" + id, "/?mock=app", setting(id)]),
  ["install-offer", "/?mock=app", async (p) => { await p.locator("[data-nav]").first().waitFor(); await offerInstall(p); await p.locator("[data-testid=install-welcome]").waitFor(); }],
  ["install-about", "/?mock=app", async (p) => { await setting("about")(p); await offerInstall(p); await p.locator("[data-testid=install]").waitFor(); }],
  ["update-bar", "/?mock=app", async (p) => { await p.locator("[data-nav]").first().waitFor(); await p.evaluate(() => { const m = document.createElement("meta"); m.name = "build"; m.content = "1"; document.head.append(m); navigator.serviceWorker.dispatchEvent(new MessageEvent("message", { data: { type: "version", version: "2" } })); }); await p.locator("[data-testid=update-bar]").waitFor(); }],
  ["waitlist", "/?mock=paywall", async (p) => { await p.locator(".plan .btn.primary").first().click(); }],
  ["paywall", "/?mock=paywall", async (p) => { await p.locator(".plans").waitFor(); }],
  ["call", "/?mock=call", async (p) => { await p.locator(".sub-main").waitFor(); }],
  ["group", "/?mock=group", async (p) => { await p.locator("[data-testid=peer-tile]").nth(2).waitFor(); }],
  ["group-incoming", "/?mock=group-incoming"],
  ["tour", "/?mock=app&tour&groupcalls=1", async (p) => { await p.locator(".tour-tip").waitFor(); }],
];

/** Runs in the page: what a person would call cut off, unreadable, or off the screen. */
function inspect() {
  const found = [], vis = (e) => { const r = e.getBoundingClientRect(); return r.width > 1 && r.height > 1 && e.checkVisibility({ opacityProperty: true, visibilityProperty: true }); };
  const name = (e) => `${e.tagName.toLowerCase()}.${String(e.className?.baseVal ?? e.className).split(" ").join(".")} "${(e.innerText || e.value || e.placeholder || "").trim().slice(0, 40)}"`;
  const cv = document.createElement("canvas").getContext("2d", { willReadFrequently: true });
  const rgb = (c) => { cv.clearRect(0, 0, 1, 1); cv.fillStyle = c; cv.fillRect(0, 0, 1, 1); const d = cv.getImageData(0, 0, 1, 1).data; return [d[0], d[1], d[2], d[3] / 255]; };
  const over = (a, b) => [0, 1, 2].map((i) => a[i] * a[3] + b[i] * (1 - a[3])).concat(1);
  const lum = (c) => { const [r, g, b] = c.map((v) => { v /= 255; return v <= .03928 ? v / 12.92 : ((v + .055) / 1.055) ** 2.4; }); return .2126 * r + .7152 * g + .0722 * b; };
  const back = (e) => { const stack = []; for (let n = e; n; n = n.parentElement) { if (n.matches(".round")) continue; const s = getComputedStyle(n); if (s.backgroundImage !== "none") return null; const c = rgb(s.backgroundColor); if (c[3] > 0) stack.push(c); if (c[3] === 1) break; } let r = [255, 255, 255, 1]; for (const c of stack.reverse()) r = over(c, r); return r; };
  const top = [...document.querySelectorAll(".modal, .tour-tip, .call, .group-call")].filter(vis).pop();
  for (const e of (top ?? document.body).querySelectorAll("*")) {
    if (!vis(e) || e.closest("svg") || e.closest(".sr-only")) continue;
    const own = [...e.childNodes].some((n) => n.nodeType === 3 && n.textContent.trim()), s = getComputedStyle(e), r = e.getBoundingClientRect();
    if (own && s.overflowX === "hidden" && e.scrollWidth > e.clientWidth + 1 && !(s.textOverflow === "ellipsis" && s.display !== "flex" && e.closest(".row"))) found.push("CUT " + name(e));
    if (own && e.tagName !== "OPTION" && !e.closest(":disabled")) {
      const bg = back(e);
      if (bg) { const fg = over(rgb(s.color), bg), a = lum(fg), b = lum(bg), k = (Math.max(a, b) + .05) / (Math.min(a, b) + .05); const big = parseFloat(s.fontSize) >= 24 || (parseFloat(s.fontSize) >= 18.6 && s.fontWeight >= 700); if (k < (big ? 3 : 4.5)) found.push(`FAINT ${k.toFixed(1)} ` + name(e)); }
      // text wider than the control that holds it
      const box = e.closest("button:not(.round), a.btn"); if (box) { const range = document.createRange(); range.selectNodeContents(e); const t = range.getBoundingClientRect(), b = box.getBoundingClientRect(); if ((s.textOverflow !== "ellipsis" && (t.left < b.left - 1 || t.right > b.right + 1)) || t.bottom > b.bottom + 2 || t.top < b.top - 2) found.push("SPILLS " + name(e)); }
    }
    if (e.matches("button, input, select, textarea, a") && (r.right > innerWidth + 1 || r.left < -1)) found.push("OFF SCREEN " + name(e));
  }
  for (const i of document.images) if (vis(i) && i.complete && !i.naturalWidth) found.push("BROKEN PICTURE " + i.getAttribute("src"));
  // words that run past the inside edge of their card
  for (const c of document.querySelectorAll(".card, .plan, .modal, .tour-tip")) { if (!vis(c)) continue; const b = c.getBoundingClientRect(), pad = parseFloat(getComputedStyle(c).paddingRight) / 2; for (const e of c.querySelectorAll("*")) { if (e.closest("svg, select, .sr-only") || ![...e.childNodes].some((n) => n.nodeType === 3 && n.textContent.trim())) continue; const g = document.createRange(); g.selectNodeContents(e); const t = g.getBoundingClientRect(); if (t.width && (t.right > b.right - pad + 1 || t.left < b.left + pad - 1)) found.push("PAST ITS CARD " + name(e)); } }
  if (document.documentElement.scrollWidth > innerWidth + 1) found.push("PAGE WIDER THAN WINDOW");
  return [...new Set(found)];
}

const sizes = [[1280, 720], [1440, 900], [1920, 1080]].filter(([w]) => !opt("size") || w === Number(opt("size")));
const browser = await chromium.launch();
let bad = 0, n = 0;
const seen = new Map();
for (const theme of ["light", "dark"].filter((x) => !opt("theme") || x === opt("theme"))) for (const [width, height] of sizes) for (const [name, path, act] of screens) {
  if (opt("only") && name !== opt("only")) continue;
  const ctx = await browser.newContext({ viewport: { width, height }, colorScheme: theme });
  await ctx.addInitScript((l) => { if (!localStorage.getItem("lettalk.prefs.v1")) localStorage.setItem("lettalk.prefs.v1", JSON.stringify({ language: l })); }, lang);
  const page = await ctx.newPage(); const where = `${name}-${width}-${theme}${lang === "en" ? "" : "-" + lang}`; n++;
  page.on("pageerror", (e) => { bad++; console.log(`ERROR ${where}: ${e}`); });
  try {
    page.setDefaultTimeout(8000);
    await page.goto(base + path); await page.waitForTimeout(450); if (act) await act(page); await page.waitForTimeout(350);
    for (const f of await page.evaluate(inspect)) { const k = `${name} ${f}`; seen.set(k, [...(seen.get(k) ?? []), `${width} ${theme}`]); bad++; }
  } catch (e) { bad++; console.log(`FAIL ${where}: ${String(e).split("\n")[0]}`); }
  await page.screenshot({ path: `${out}/${where}.png` });
  await ctx.close();
}
await browser.close();
for (const [k, w] of seen) console.log(`${k}   [${w.length >= sizes.length * (opt("theme") ? 1 : 2) ? "everywhere" : w.join(", ")}]`);
console.log(bad ? `${bad} problems in ${n} pictures` : `ALL OK: ${n} pictures (${lang})`);
process.exit(bad ? 1 : 0);
