// Fails when a screen uses text that isn't translated in all 12 languages.   node scripts/i18n-check.mjs
import { readFileSync, readdirSync } from "node:fs";
const read = (p) => JSON.parse(readFileSync(new URL("../src/i18n/" + p, import.meta.url)));
const langs = ["en", "es", "fr", "de", "it", "pt", "ru", "ja", "ko", "zh", "ar", "hi"];
const tables = Object.fromEntries(langs.map((l) => [l, { ...read(`strings/${l}.json`), ...read(`desktop/${l}.json`) }]));
let bad = 0;
const fail = (m) => { bad++; console.log("FAIL " + m); };
const used = new Set(), ui = new URL("../src/ui/", import.meta.url);
for (const f of readdirSync(ui)) for (const m of readFileSync(new URL(f, ui), "utf8").matchAll(/\bt\("((?:[^"\\]|\\.)*)"/g)) used.add(JSON.parse(`"${m[1]}"`));
for (const k of [...used, ...Object.keys(read("desktop/en.json"))]) for (const l of langs) {
  const v = tables[l][k];
  if (!v) fail(`${l}: "${k}" has no translation`);
  else if ((k.match(/\{\d\}|%@/g) ?? []).length !== (v.match(/\{\d\}|%@/g) ?? []).length) fail(`${l}: "${k}" lost its blank`);
}
// Plan texts are keys in core/plans.ts; and no plain English may be typed straight into a screen.
const plans = readFileSync(new URL("../src/core/plans.ts", import.meta.url), "utf8");
for (const m of plans.matchAll(/(?:period|blurb): "([^"]+)"|(?:features|soon): \[([^\]]*)\]/g)) for (const k of m[1] ? [m[1]] : [...m[2].matchAll(/"([^"]+)"/g)].map((x) => x[1])) { used.add(k); for (const l of langs) if (!tables[l][k]) fail(`${l}: plan text "${k}" has no translation`); }
for (const f of readdirSync(ui)) for (const m of readFileSync(new URL(f, ui), "utf8").matchAll(/\blabel: "([^"]+)"/g)) { used.add(m[1]); for (const l of langs) if (!tables[l][m[1]]) fail(`${l}: menu name "${m[1]}" has no translation`); }
const fine = /^(Business|Pro|How was your day\?|Amazing — the call translated everything!|Where should we meet\?)$/;
for (const f of readdirSync(ui)) if (f.endsWith(".tsx")) for (const m of readFileSync(new URL(f, ui), "utf8").matchAll(/<(?:span|p|h[1-3]|strong|small|b|button|a|div)\b[^<>]*>\s*([A-Z][A-Za-z,.'’?! —-]+)\s*</g)) if (!fine.test(m[1].trim())) fail(`${f}: "${m[1].trim()}" is typed in English`);
console.log(bad ? `${bad} problems` : `ALL OK: ${used.size} texts in ${langs.length} languages`);
process.exit(bad ? 1 : 0);
