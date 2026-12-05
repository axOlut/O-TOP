// O'TOP : l'application s'ouvre même sans connexion (les dernières données sont gardées par l'application).
const CACHE = "otop-v1";
const FILES = ["/", "index.html", "style.css", "app.js", "i18n.js", "manifest.webmanifest", "logo.png", "icon-192.png", "icon-512.png", "favicon.svg"];
self.addEventListener("install", (e) => { e.waitUntil(caches.open(CACHE).then((c) => c.addAll(FILES))); self.skipWaiting(); });
self.addEventListener("activate", (e) => { e.waitUntil(caches.keys().then((ks) => Promise.all(ks.filter((k) => k !== CACHE).map((k) => caches.delete(k))))); self.clients.claim(); });
self.addEventListener("fetch", (e) => {
    const url = new URL(e.request.url);
    if (url.origin !== location.origin || e.request.method !== "GET") return;
    e.respondWith(fetch(e.request).then((r) => { if (r.ok && !r.redirected) { const copy = r.clone(); caches.open(CACHE).then((c) => c.put(e.request, copy)); } return r; })
        .catch(() => caches.match(e.request).then((r) => r || caches.match("/"))));
});
