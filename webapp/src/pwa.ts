// Installing Let Talk from the browser, opening it without internet, and noticing new versions.
import { Store } from "./core";

interface BeforeInstallPromptEvent extends Event { prompt(): Promise<unknown> }

/** Chrome's and Edge's own install question, when they offer one. */
export const installPrompt = new Store<BeforeInstallPromptEvent | null>(null);
/** Running in its own window, or just installed from this tab. */
export const installed = new Store(false);
/** A newer version is saved and opens on the next load. */
export const updateReady = new Store(false);

/** Which steps fit this browser when it has no install question of its own. */
export function installHelp(ua = navigator.userAgent): "addressBar" | "dock" | "none" {
  if (/Firefox\//.test(ua)) return "none";
  if (/Chrome\//.test(ua)) return "addressBar";
  return /Macintosh/.test(ua) && /Safari\//.test(ua) ? "dock" : "none";
}

export async function askToInstall() {
  const p = installPrompt.get();
  installPrompt.set(null); // each question works once; the browser hands over a new one if they say no
  await p?.prompt();
}

/** Call this first thing: the browser may send its install question before the app has finished starting. */
export function setupPwa() {
  window.addEventListener("beforeinstallprompt", (e) => { e.preventDefault(); installPrompt.set(e as BeforeInstallPromptEvent); });
  window.addEventListener("appinstalled", () => { installPrompt.set(null); installed.set(true); });
  const own = window.matchMedia("(display-mode: standalone)");
  installed.set(own.matches);
  own.addEventListener("change", () => installed.set(own.matches));

  if (!("serviceWorker" in navigator)) return;
  navigator.serviceWorker.addEventListener("message", (e: MessageEvent<{ type?: string; version?: string }>) => {
    const mine = document.querySelector<HTMLMetaElement>('meta[name="build"]')?.content;
    if (mine && e.data?.type === "version") updateReady.set(e.data.version !== mine);
  });
  if (!import.meta.env.PROD) return;

  const start = async () => {
    const reg = await navigator.serviceWorker.register("/sw.js", { updateViaCache: "none" });
    if (navigator.serviceWorker.controller) reg.update().catch(() => {}); // Chrome's own check comes later, or not at all in a short visit
    // An installed app can stay open for weeks, so look for a new version now and then.
    let last = Date.now();
    const look = () => { if (Date.now() - last > 3_600_000 && navigator.onLine) { last = Date.now(); reg.update().catch(() => {}); } };
    setInterval(look, 600_000);
    document.addEventListener("visibilitychange", () => { if (document.visibilityState === "visible") look(); });
  };
  const go = () => { start().catch(() => {}); };
  if (document.readyState === "complete") go(); else window.addEventListener("load", go);
}
