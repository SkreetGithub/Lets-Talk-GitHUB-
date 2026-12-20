// Converts the iOS app's Localizable.strings (12 languages) into JSON for the web app.
// Run: npm run i18n   (re-run whenever the iOS strings change)
import { readFileSync, writeFileSync, readdirSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const iosDir = join(here, "..", "..", "Let Talk 3.0");
const outDir = join(here, "..", "src", "i18n", "strings");

const unescape = (s) => s.replace(/\\(["\\nt])/g, (_, c) => (c === "n" ? "\n" : c === "t" ? "\t" : c));
const line = /^\s*"((?:[^"\\]|\\.)*)"\s*=\s*"((?:[^"\\]|\\.)*)"\s*;/;

for (const folder of readdirSync(iosDir).filter((f) => f.endsWith(".lproj"))) {
  const code = folder.replace(".lproj", "") === "zh-Hans" ? "zh" : folder.replace(".lproj", "");
  const text = readFileSync(join(iosDir, folder, "Localizable.strings"), "utf8");
  const out = {};
  for (const raw of text.split("\n")) {
    const m = raw.match(line);
    // %@ / %d placeholders become {0}, {1}… for the web formatter.
    if (m) {
      let i = 0;
      out[unescape(m[1])] = unescape(m[2]).replace(/%(\d+\$)?[@dlfs]+/g, () => `{${i++}}`);
    }
  }
  writeFileSync(join(outDir, `${code}.json`), JSON.stringify(out, null, 0) + "\n");
  console.log(code, Object.keys(out).length);
}
