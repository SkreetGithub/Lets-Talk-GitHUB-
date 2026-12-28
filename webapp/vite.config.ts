import { createHash } from "node:crypto";
import { readFileSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { join, relative, resolve } from "node:path";
import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";

/** After a build: gives it a version (from what's in the files), tells the page, and gives sw.js the list of files to save. */
function offlineCopy(): Plugin {
  let out = "";
  return {
    name: "lettalk-offline-copy",
    apply: "build",
    configResolved(c) { out = resolve(c.root, c.build.outDir); },
    closeBundle() {
      const all = (dir: string): string[] => readdirSync(dir).flatMap((f) => { const p = join(dir, f); return statSync(p).isDirectory() ? all(p) : [p]; });
      const files = all(out).map((p) => "/" + relative(out, p).split("\\").join("/")).filter((f) => !f.startsWith("/assets/mock-") && !f.endsWith(".map")).sort(); // mock = demo data
      const hash = createHash("sha256");
      for (const f of files) hash.update(f).update(readFileSync(join(out, f)));
      const version = hash.digest("hex").slice(0, 12);
      const edit = (name: string, pairs: [string | RegExp, string][]) => {
        const p = join(out, name); let s = readFileSync(p, "utf8");
        for (const [a, b] of pairs) { const next = s.replace(a, () => b); if (next === s) throw new Error(`${name}: nothing to fill in for ${a}`); s = next; }
        writeFileSync(p, s);
      };
      edit("index.html", [["</head>", `  <meta name="build" content="${version}" />\n  </head>`]]);
      const save = ["/", ...files.filter((f) => f !== "/index.html" && f !== "/sw.js")];
      edit("sw.js", [['const VERSION = "dev";', `const VERSION = "${version}";`], [/const FILES = \[.*\];/, `const FILES = ${JSON.stringify(save)};`]]);
    },
  };
}

export default defineConfig({
  plugins: [react(), offlineCopy()],
  build: { target: "es2022", sourcemap: false },
  server: { port: 5173 },
});
