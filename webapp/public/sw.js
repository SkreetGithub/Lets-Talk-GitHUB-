// Let Talk service worker: makes the web app installable and opens instantly offline-first for
// the app shell. API calls (Supabase) are never cached.
const CACHE = "lettalk-shell-v1";
const SHELL = ["/", "/manifest.webmanifest", "/icons/icon-192.png", "/icons/icon-512.png"];

self.addEventListener("install", (e) => {
  e.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener("activate", (e) => {
  e.waitUntil(caches.keys().then((keys) => Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k)))).then(() => self.clients.claim()));
});

self.addEventListener("fetch", (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== "GET" || url.origin !== self.location.origin) return; // Supabase etc. go straight to network
  if (e.request.mode === "navigate") {
    // Network first for the page so updates arrive; fall back to the cached shell offline.
    e.respondWith(fetch(e.request).then((r) => { const copy = r.clone(); caches.open(CACHE).then((c) => c.put("/", copy)); return r; }).catch(() => caches.match("/")));
    return;
  }
  // Hashed build assets: cache first.
  e.respondWith(caches.match(e.request).then((hit) => hit || fetch(e.request).then((r) => {
    if (r.ok && url.pathname.startsWith("/assets/")) { const copy = r.clone(); caches.open(CACHE).then((c) => c.put(e.request, copy)); }
    return r;
  })));
});

// WEB PUSH (not active yet): when the server sends web pushes (see server-changes/NOT_APPLIED_web_push.md),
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
