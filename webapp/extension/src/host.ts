// What the extension gives the shared Let Talk code instead of what a web page has.
import type { KeyValueStore } from "../../src/core";

/** The sign-in stays inside the extension. Web pages can't read this. */
export const extensionStorage: KeyValueStore = {
  async getItem(k) { const v = (await chrome.storage.local.get(k))[k]; return typeof v === "string" ? v : null; },
  async setItem(k, v) { await chrome.storage.local.set({ [k]: v }); },
  async removeItem(k) { await chrome.storage.local.remove(k); },
};

/** The page behind email links and outside sign-in. This address must be on Supabase's list of allowed addresses. */
export const signInAddress = () => chrome.runtime.getURL("signin.html");

type Device = "microphone" | "camera";
export async function permission(name: Device): Promise<PermissionStatus | null> {
  try { return await navigator.permissions.query({ name: name as PermissionName }); } catch { return null; }
}

let asking = 0;
/** Opens the page where Chrome can ask. Not twice for one click. */
export async function openPermissionPage(camera: boolean) {
  if (Date.now() - asking < 3000) return;
  asking = Date.now();
  await chrome.tabs.create({ url: chrome.runtime.getURL("permission.html") + (camera ? "?camera" : "") });
}

/**
 * Chrome can't show its "Allow microphone?" question inside a side panel: the request just fails. So when the
 * answer isn't known yet, open a normal tab that asks, and let this try end the way a refusal does.
 */
export function askInTab() {
  const media = navigator.mediaDevices, real = media.getUserMedia.bind(media);
  media.getUserMedia = async (c) => {
    const want: Device[] = [...(c?.audio ? ["microphone" as const] : []), ...(c?.video ? ["camera" as const] : [])];
    for (const d of want) if ((await permission(d))?.state === "prompt") {
      void openPermissionPage(Boolean(c?.video));
      throw new DOMException("Asked in a tab", "NotAllowedError");
    }
    return real(c);
  };
}

/** The window title already counts unread messages; show the same number on the icon. */
export function showUnreadOnIcon() {
  let port: ChromePort | null = null;
  const count = () => document.title.match(/^\((\d+\+?)\)/)?.[1] ?? "";
  const connect = () => {
    port = chrome.runtime.connect({ name: "unread" });
    port.onDisconnect.addListener(() => { port = null; setTimeout(connect, 1000); }); // Chrome rests the background part now and then
    port.postMessage(count());
  };
  connect();
  let last = count();
  new MutationObserver(() => { const n = count(); if (n !== last) { last = n; port?.postMessage(n); } })
    .observe(document.head, { childList: true, subtree: true, characterData: true });
}

export const inSidePanel = async () => !(await chrome.tabs.getCurrent().catch(() => undefined));

/** After signing in through a tab: the panel is signed in too, so this tab has done its job. */
export async function closeIfPanelIsOpen() {
  const panels = await chrome.runtime.getContexts({ contextTypes: ["SIDE_PANEL"] });
  const tab = await chrome.tabs.getCurrent();
  if (panels.length && tab?.id !== undefined) await chrome.tabs.remove(tab.id);
}
