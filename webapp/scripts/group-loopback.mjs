// Runs dev/group-loopback.html (4-person mesh) in headless Chromium with fake camera/mic. Needs `npx vite` running.
import { createRequire } from "node:module"; // finds Playwright whether it is installed here or on the machine
const { chromium } = createRequire(import.meta.url)("playwright");
const base = process.env.BASE_URL ?? "http://localhost:5173";
const browser = await chromium.launch({ args: ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"] });
const page = await (await browser.newContext({ permissions: ["camera", "microphone"] })).newPage();
await page.goto(base + "/dev/group-loopback.html");
await page.waitForFunction(() => window.__done, null, { timeout: 60000 });
console.log(await page.locator("#log").textContent());
const done = await page.evaluate(() => window.__done);
await browser.close();
process.exit(done === "pass" ? 0 : 1);
