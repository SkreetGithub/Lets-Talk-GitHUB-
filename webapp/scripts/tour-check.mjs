// Checks every tour step in all 12 languages at 1440 and 390: the tooltip stays on screen and
// the "N of M" counter and title aren't clipped. Saves a crop of each tooltip. Needs `npx vite`.
import { createRequire } from "node:module"; // finds Playwright whether it is installed here or on the machine
const { chromium } = createRequire(import.meta.url)("playwright");
import { mkdirSync } from "node:fs";
const out = process.argv[2] ?? "screenshots-local/tour";
mkdirSync(out, { recursive: true });
const langs = ["en", "es", "fr", "de", "it", "pt", "ru", "ja", "ko", "zh", "ar", "hi"];
const b = await chromium.launch();
let bad = 0;
for (const width of [1440, 390]) {
  const ctx = await b.newContext({ viewport: { width, height: width > 760 ? 900 : 844 } });
  const p = await ctx.newPage();
  await p.route(/supabase\.co/, (r) => r.abort());
  for (const lang of langs) {
    await p.goto("http://localhost:5173/?mock=app&tour&groupcalls=1");
    await p.evaluate((l) => localStorage.setItem("lettalk.prefs.v1", JSON.stringify({ language: l })), lang);
    await p.reload();
    await p.locator(".tour-tip").waitFor();
    const rtl = lang === "ar";
    for (let step = 1; step <= 7; step++) {
      await p.waitForTimeout(150);
      const r = await p.evaluate(() => {
        const tip = document.querySelector(".tour-tip").getBoundingClientRect();
        const count = document.querySelector(".tour-count");
        const c = count.getBoundingClientRect();
        const h = document.querySelector("#tour-title");
        const style = getComputedStyle(document.querySelector(".tour-tip"), "::before");
        return {
          tipIn: tip.left >= 0 && tip.right <= innerWidth + 0.5 && tip.top >= 0 && tip.bottom <= innerHeight + 0.5,
          countIn: c.left >= tip.left + 8 && c.right <= tip.right - 8,
          countFull: count.scrollWidth <= count.clientWidth + 1,
          titleFull: h.scrollWidth <= h.clientWidth + 1,
          arrowOk: style.content === "none" || !document.querySelector(".tour-tip").className.match(/arrow-/) ? style.content === "none" : true,
          text: count.textContent,
        };
      });
      const ok = r.tipIn && r.countIn && r.countFull && r.titleFull && r.arrowOk;
      if (!ok) { bad++; console.log(`FAIL ${lang} step ${step} @${width}`, JSON.stringify(r)); }
      if (step === 3 || lang === "ar") await p.locator(".tour-tip").screenshot({ path: `${out}/${lang}-${step}-${width}.png` });
      await p.keyboard.press(rtl ? "ArrowLeft" : "ArrowRight");
    }
  }
  await ctx.close();
}
await b.close();
console.log(bad ? `${bad} problems` : "ALL OK: 12 languages × 7 steps × 2 widths");
process.exit(bad ? 1 : 0);
