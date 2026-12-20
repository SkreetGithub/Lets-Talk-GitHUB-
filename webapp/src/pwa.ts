// PWA: service worker + "Install app" prompt (Chrome/Edge on Mac, Windows, Linux, ChromeOS).
import { Store } from "./core";

interface BeforeInstallPromptEvent extends Event { prompt(): Promise<void>; userChoice: Promise<{ outcome: string }> }

export const installPrompt = new Store<BeforeInstallPromptEvent | null>(null);

export function setupPwa() {
  window.addEventListener("beforeinstallprompt", (e) => { e.preventDefault(); installPrompt.set(e as BeforeInstallPromptEvent); });
  window.addEventListener("appinstalled", () => installPrompt.set(null));
  if ("serviceWorker" in navigator && import.meta.env.PROD) {
    window.addEventListener("load", () => { navigator.serviceWorker.register("/sw.js").catch(() => {}); });
  }
}
