// The 12 Let Talk languages (same list and codes as the iPhone app's LiveLanguage / Localizable.strings).

export interface LetTalkLanguage {
  code: string;      // translation + UI code ("zh" maps to iOS zh-Hans)
  locale: string;    // speech recognition / TTS locale
  name: string;      // English name
  native: string;    // name in that language
  rtl?: boolean;
}

export const LANGUAGES: LetTalkLanguage[] = [
  { code: "en", locale: "en-US", name: "English", native: "English" },
  { code: "es", locale: "es-ES", name: "Spanish", native: "Español" },
  { code: "fr", locale: "fr-FR", name: "French", native: "Français" },
  { code: "de", locale: "de-DE", name: "German", native: "Deutsch" },
  { code: "it", locale: "it-IT", name: "Italian", native: "Italiano" },
  { code: "pt", locale: "pt-BR", name: "Portuguese", native: "Português" },
  { code: "ru", locale: "ru-RU", name: "Russian", native: "Русский" },
  { code: "ja", locale: "ja-JP", name: "Japanese", native: "日本語" },
  { code: "ko", locale: "ko-KR", name: "Korean", native: "한국어" },
  { code: "zh", locale: "zh-CN", name: "Chinese", native: "中文" },
  { code: "ar", locale: "ar-SA", name: "Arabic", native: "العربية", rtl: true },
  { code: "hi", locale: "hi-IN", name: "Hindi", native: "हिन्दी" },
];

export const languageByCode = (code: string | null | undefined): LetTalkLanguage | undefined =>
  LANGUAGES.find((l) => l.code === (code ?? "").slice(0, 2).toLowerCase());

/** Best guess from the browser, falling back to English. */
export function detectBrowserLanguage(): string {
  const prefs = (globalThis.navigator?.languages ?? [globalThis.navigator?.language ?? "en"]) as readonly string[];
  for (const p of prefs) {
    const hit = languageByCode(p);
    if (hit) return hit.code;
  }
  return "en";
}
