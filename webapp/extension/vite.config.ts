// Builds the extension into webapp/extension/dist:   npx vite build --config extension/vite.config.ts
import { cpSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";
import { KEYS, strings } from "./src/strings";

const here = dirname(fileURLToPath(import.meta.url)), web = join(here, "..");
const VERSION = "0.1.0";
const server = new URL(process.env.VITE_SUPABASE_URL || "https://tbjsaubpwyloyjpiibbr.supabase.co").origin;

/** Writes manifest.json, the store texts and the icons next to the built pages. */
function manifest(): Plugin {
  let out = "";
  return {
    name: "lettalk-manifest", apply: "build",
    configResolved(c) { out = resolve(c.root, c.build.outDir); },
    closeBundle() {
      for (const [lang, t] of Object.entries(strings)) {
        for (const k of KEYS) if (!t[k]) throw new Error(`strings.ts: ${lang} has no "${k}"`);
        if (t.store.length > 132) throw new Error(`strings.ts: the ${lang} store text is over Chrome's 132 letters`);
        for (const code of lang === "pt" ? ["pt_BR", "pt_PT"] : [lang === "zh" ? "zh_CN" : lang]) {
          mkdirSync(join(out, "_locales", code), { recursive: true });
          writeFileSync(join(out, "_locales", code, "messages.json"), JSON.stringify({ description: { message: t.store } }, null, 1));
        }
      }
      const icons = Object.fromEntries([16, 32, 48, 128].map((n) => [n, `icons/icon-${n}.png`])); // Chrome's own sizes; the app itself uses the website's icons
      cpSync(join(web, "public/icons"), join(out, "icons"), { recursive: true });
      cpSync(join(here, "icons"), join(out, "icons"), { recursive: true });
      for (const f of Object.values(icons)) readFileSync(join(out, f)); // stop if one is missing
      writeFileSync(join(out, "manifest.json"), JSON.stringify({
        manifest_version: 3, name: "Let Talk", version: VERSION, description: "__MSG_description__", default_locale: "en",
        minimum_chrome_version: "116", icons,
        // No access to websites, tabs or history. The only thing Chrome mentions when installing is showing notifications.
        permissions: ["sidePanel", "storage", "notifications"],
        action: { default_title: "Let Talk", default_icon: { 16: icons[16], 32: icons[32] } },
        side_panel: { default_path: "panel.html" },
        background: { service_worker: "background.js", type: "module" },
        web_accessible_resources: [{ resources: ["signin.html"], matches: ["<all_urls>"] }], // our email links are opened from anybody's webmail
        content_security_policy: { extension_pages: `script-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'self'; connect-src 'self' blob: ${server} ${server.replace(/^http/, "ws")}` },
      }, null, 2));
      if (!process.env.VITE_SUPABASE_ANON_KEY) console.warn("\nNo VITE_SUPABASE_ANON_KEY: this build opens, but nobody can sign in with it.");
    },
  };
}

export default defineConfig({
  root: here, publicDir: false, plugins: [react(), manifest()],
  build: {
    outDir: "dist", emptyOutDir: true, target: "chrome116", sourcemap: false,
    rollupOptions: {
      input: { panel: join(here, "panel.html"), permission: join(here, "permission.html"), signin: join(here, "signin.html"), background: join(here, "src/background.ts") },
      output: { entryFileNames: (c) => (c.name === "background" ? "background.js" : "assets/[name]-[hash].js") },
    },
  },
});
