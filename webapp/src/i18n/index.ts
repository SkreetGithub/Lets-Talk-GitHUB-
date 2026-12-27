// UI strings in the 12 Let Talk languages, generated from the iPhone app's Localizable.strings
// (npm run i18n). Keys are the English text, exactly like the iOS code; a missing key shows
// the English text. Arabic switches the layout to right-to-left.
import en from "./strings/en.json";

// Text that only the desktop version has (desktop/<code>.json, same keys in every language).
const desktop = import.meta.glob<{ default: Record<string, string> }>("./desktop/*.json");

const loaders: Record<string, () => Promise<{ default: Record<string, string> }>> = {
  ar: () => import("./strings/ar.json"), de: () => import("./strings/de.json"), es: () => import("./strings/es.json"),
  fr: () => import("./strings/fr.json"), hi: () => import("./strings/hi.json"), it: () => import("./strings/it.json"),
  ja: () => import("./strings/ja.json"), ko: () => import("./strings/ko.json"), pt: () => import("./strings/pt.json"),
  ru: () => import("./strings/ru.json"), zh: () => import("./strings/zh.json"),
};

let table: Record<string, string> = en;
let current = "en";

export async function loadLanguage(code: string): Promise<void> {
  const loader = loaders[code] as (() => Promise<{ default: Record<string, string> }>) | undefined;
  table = loader ? { ...(await loader()).default, ...(await desktop[`./desktop/${code}.json`]()).default } : en;
  current = loader ? code : "en";
  const html = document.documentElement;
  html.lang = current === "zh" ? "zh-Hans" : current;
  html.dir = current === "ar" ? "rtl" : "ltr";
}

export const currentLanguage = () => current;

/** Translate a UI string. "{0}" placeholders (from iOS %@) are filled from args. */
export function t(key: string, ...args: (string | number)[]): string {
  const s = table[key] ?? (en as Record<string, string>)[key] ?? key;
  return args.length ? s.replace(/\{(\d+)\}/g, (_, i) => String(args[Number(i)] ?? "")) : s;
}
