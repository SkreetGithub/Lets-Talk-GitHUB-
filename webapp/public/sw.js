// Let Talk service worker: the app opens without internet once it has been opened, and picks up new versions.
// The build fills in the two values below (vite.config.ts), so every release gets its own complete saved copy.
// Only the app's own files are saved. Messages, photos and everything else from the server never are.
const VERSION = "dev";
const FILES = ["/", "/manifest.webmanifest", "/icons/icon-192.png", "/icons/icon-512.png"];
const CACHE = "lettalk-app-" + VERSION;
const PAGE_WAIT_MS = 4000; // slower than this and the saved copy opens instead

self.addEventListener("install", (e) => {
  // "reload" skips the browser's own cache, so an old file can't end up in the new copy. If one file fails, nothing changes.
  e.waitUntil(caches.open(CACHE).then((c) => c.addAll(FILES.map((f) => new Request(f, { cache: "reload" })))).then(() => self.skipWaiting()));
});

self.addEventListener("activate", (e) => {
  e.waitUntil((async () => {
    // The copy before this one stays, so a window that is still open on it keeps working until its owner updates.
    const others = (await caches.keys()).filter((k) => k !== CACHE);
    const before = others.filter((k) => k.startsWith("lettalk-app-")).pop();
    await Promise.all(others.filter((k) => k !== before).map((k) => caches.delete(k)));
    await self.clients.claim();
    for (const w of await self.clients.matchAll({ type: "window" })) w.postMessage({ type: "version", version: VERSION });
  })());
});

self.addEventListener("message", (e) => { if (e.data?.type === "version?") e.ports[0]?.postMessage(VERSION); });

const saved = async (request) => (await (await caches.open(CACHE)).match(request, { ignoreVary: true })) ?? caches.match(request, { ignoreVary: true });

async function page(request) {
  const network = fetch(request);
  network.catch(() => {}); // handled below, also when it fails after the wait
  const slow = new Promise((r) => setTimeout(r, PAGE_WAIT_MS));
  const r = await Promise.race([network, slow]).catch(() => null);
  if (r && r.status < 500) return r;
  return (await saved("/")) ?? network;
}

async function file(request, path) {
  const hit = await saved(request);
  if (hit) return hit;
  const r = await fetch(request);
  // Hosts answer unknown addresses with the page itself. For a program file that is a "not found".
  if (path.startsWith("/assets/") && (r.headers.get("content-type") ?? "").includes("text/html")) return new Response("", { status: 404 });
  return r;
}

self.addEventListener("fetch", (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== "GET" || url.origin !== self.location.origin) return; // the server is never answered from here
  e.respondWith(e.request.mode === "navigate" ? page(e.request) : file(e.request, url.pathname));
});

// WEB PUSH (not active yet): when the server sends web pushes (see server-changes/NOT_APPLIED_04_web_push.md),
// this shows them and focuses the app on click.
self.addEventListener("push", (e) => {
  let data = {};
  try { data = e.data ? e.data.json() : {}; } catch { /* plain text */ }
  const title = data.title || "Let Talk";
  e.waitUntil(self.registration.showNotification(title, { body: data.body || "", icon: "/icons/icon-192.png", tag: data.tag, data, requireInteraction: data.kind === "call" }));
});

self.addEventListener("notificationclick", (e) => {
  e.notification.close();
  e.waitUntil(self.clients.matchAll({ type: "window", includeUncontrolled: true }).then((list) => {
    const open = list.find((c) => "focus" in c);
    return open ? open.focus() : self.clients.openWindow("/");
  }));
});
