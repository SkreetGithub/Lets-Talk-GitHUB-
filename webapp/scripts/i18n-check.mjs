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
// Words the app builds by name rather than writing out.
console.log(bad ? `${bad} problems` : `ALL OK: ${used.size} texts in ${langs.length} languages`);
process.exit(bad ? 1 : 0);
