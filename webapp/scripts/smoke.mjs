// Smoke test: renders key screens at desktop (1440) and phone (390) widths and saves screenshots.
// Uses demo mode (?mock=...) so it needs no account or network. Usage:
//   npx vite --port 5173 &   then   node scripts/smoke.mjs [outDir]
import { createRequire } from "node:module"; // finds Playwright whether it is installed here or on the machine
const { chromium } = createRequire(import.meta.url)("playwright");
import { mkdirSync } from "node:fs";

const base = process.env.BASE_URL ?? "http://localhost:5173";
const out = process.argv[2] ?? "screenshots-local";
mkdirSync(out, { recursive: true });

const shots = [
  ["signin", "/?mock", async (p) => { await p.getByRole("button", { name: /^Sign In$/ }).waitFor(); }],
  ["signin-real", "/", async (p) => { await p.getByRole("button", { name: /^Sign In$/ }).waitFor(); }],
  ["signup", "/?mock", async (p) => { await p.getByRole("button", { name: /Sign Up/ }).click(); await p.getByText("Create your account").waitFor(); }],
  ["number", "/?mock=number", async (p) => {
    await p.locator("select").first().selectOption("Georgia");
    await p.locator("select").nth(1).selectOption("404");
    await p.locator(".number-option").first().click();
  }],
  ["chats", "/?mock=app", async (p, w) => {
    await p.locator(".row").first().waitFor();
    if (w > 760) await p.locator(".row").first().click(); else await p.locator(".row").first().click();
    await p.getByText("Hi! How was your day?").waitFor();
  }],
  ["contacts", "/?mock=app", async (p) => { await p.getByRole("button", { name: "Contacts" }).first().click(); await p.locator(".row").first().click(); }],
  ["settings-language", "/?mock=app", async (p, w) => {
    await p.getByRole("button", { name: "Settings" }).first().click();
    await p.getByRole("button", { name: /Language & Translation/ }).click();
    if (w <= 760) await p.getByText("My Language").first().waitFor();
  }],
  ["arabic-rtl", "/?mock=app", async (p) => {
    await p.evaluate(() => localStorage.setItem("lettalk.prefs.v1", JSON.stringify({ language: "ar" })));
    await p.reload(); await p.locator(".row").first().waitFor();
  }],
  ["paywall", "/?mock=paywall", async (p) => { await p.getByRole("heading", { name: "Start Pro" }).waitFor(); }],
  ["waitlist", "/?mock=paywall", async (p) => { await p.getByRole("button", { name: "Start Pro" }).click(); await p.getByText("Coming soon").first().waitFor(); }],
  ["settings-plan", "/?mock=app", async (p) => {
    await p.getByRole("button", { name: "Settings" }).first().click();
    await p.getByRole("button", { name: /^Plan$/ }).click();
    await p.getByText("Custom pricing").first().waitFor();
  }],
  ["settings-plan-invites", "/?mock=app", async (p) => {
    await p.getByRole("button", { name: "Settings" }).first().click();
    await p.getByRole("button", { name: /^Plan$/ }).click();
    await p.getByText("30 invites a month").first().waitFor();
    await p.getByText("$49").first().waitFor();
  }],
  ["sso-business", "/?mock=sso", async (p) => { await p.getByText("Sign in with your company").first().waitFor(); }],
  ["sso-link", "/?mock", async (p) => { await p.getByRole("button", { name: /company \(SSO\)/ }).click(); await p.getByRole("button", { name: "Continue with SSO" }).waitFor(); }],
  ["group-grid", "/?mock=group", async (p) => { await p.locator("[data-testid=peer-tile]").nth(2).waitFor(); await p.waitForTimeout(500); }],
  ["group-incoming", "/?mock=group-incoming", async (p) => { await p.getByText("group").first().waitFor(); }],
  ["group-new", "/?mock=app&groupcalls=1", async (p) => {
    await p.getByRole("button", { name: "Contacts" }).first().click(); await p.getByRole("button", { name: "New group call" }).click(); await p.getByText("Up to 4 people").waitFor(); await p.locator(".pick-list .row").first().click(); }],
  ["call", "/?mock=call", async (p) => { await p.locator(".sub-main").waitFor(); }],
];

// Onboarding tour: one screenshot per step (7 with group calls on), plus Arabic (RTL).
for (let k = 0; k < 7; k++) {
  shots.push([`tour-${k + 1}`, "/?mock=app&tour&groupcalls=1", async (p) => {
    await p.locator(".tour-tip").waitFor();
    for (let j = 0; j < k; j++) { await p.keyboard.press("ArrowRight"); await p.waitForTimeout(120); }
    await p.waitForTimeout(300);
  }]);
}
shots.push(["tour-arabic", "/?mock=app&tour&groupcalls=1", async (p) => {
  await p.evaluate(() => localStorage.setItem("lettalk.prefs.v1", JSON.stringify({ language: "ar" })));
  await p.reload(); await p.locator(".tour-tip").waitFor();
  await p.keyboard.press("ArrowLeft"); await p.waitForTimeout(300);
}]);
shots.push(["tour-replay", "/?mock=app", async (p) => {
  await p.getByRole("button", { name: "Settings" }).first().click();
  await p.getByRole("button", { name: /^Help$/ }).click();
  await p.getByRole("button", { name: "Show me around" }).click();
  await p.locator(".tour-tip").waitFor();
  await p.keyboard.press("Escape");
  if (await p.locator(".tour-tip").count()) throw new Error("Esc did not close the tour");
}]);

const browser = await chromium.launch();
let failures = 0;
for (const width of [1440, 390]) {
  for (const [name, path, act] of shots) {
    const ctx = await browser.newContext({ viewport: { width, height: width > 760 ? 900 : 844 }, deviceScaleFactor: width > 760 ? 1 : 2 });
    const page = await ctx.newPage();
    const errors = [];
    page.on("pageerror", (e) => errors.push(String(e)));
    try {
      await page.goto(base + path);
      await act(page, width);
      await page.waitForTimeout(400);
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
      await page.screenshot({ path: `${out}/${name}-${width}.png` });
      console.log(`${errors.length || overflow ? "WARN" : "ok  "} ${name} @${width}${overflow ? " (horizontal overflow)" : ""}${errors.length ? " errors: " + errors.join("; ") : ""}`);
      if (errors.length) failures++;
    } catch (e) {
      failures++;
      await page.screenshot({ path: `${out}/${name}-${width}-FAILED.png` }).catch(() => {});
      console.log(`FAIL ${name} @${width}: ${String(e).split("\n")[0]}`);
    }
    await ctx.close();
  }
}
await browser.close();
process.exit(failures ? 1 : 0);
