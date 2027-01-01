// The page opens offline after the first visit. Network first, so a new deployment is never held back.
const CACHE = 'longcut-go-3';
const SHELL = [
  './', 'app.js', 'cells.js', 'logic.js', 'texts.js', 'worker.js', 'go.css', 'manifest.webmanifest',
  '../style.css', '../js/engine.js', '../js/map.js', '../js/turn.js', '../js/texts.js',
  '../vendor/maplibre-gl.js', '../vendor/maplibre-gl.css', '../vendor/pmtiles.js',
  '../wasm/longcut_wasm.wasm', '../fonts/national-park.ttf', '../brand/icon.svg', '../brand/mark.svg', '../brand/mark-dark.svg',
  '../regions/index.json',
];

self.addEventListener('install', (ev) => {
  // One by one: a missing region list (local checkout) must not break the rest.
  ev.waitUntil(caches.open(CACHE).then((c) => Promise.allSettled(SHELL.map((u) => c.add(u)))).then(() => skipWaiting()));
});

self.addEventListener('activate', (ev) => {
  ev.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k.startsWith('longcut-go-') && k !== CACHE).map((k) => caches.delete(k))))
    .then(() => clients.claim()));
});

self.addEventListener('fetch', (ev) => {
  const { request } = ev;
  const url = new URL(request.url);
  // Map ranges stay with the browser; region data has its own cache in worker.js.
  if (request.method !== 'GET' || url.origin !== location.origin || request.headers.has('range')
    || url.pathname.includes('/roads/') || url.pathname.endsWith('.pmtiles') || (url.pathname.includes('/regions/') && !url.pathname.endsWith('/index.json'))) return;
  ev.respondWith((async () => {
    const cache = await caches.open(CACHE);
    const stored = await cache.match(request, { ignoreSearch: true });
    const fresh = fetch(request);
    // Registered now, so the copy is renewed even when it arrives after the answer.
    ev.waitUntil(fresh.then((res) => (res.ok ? cache.put(request, res.clone()) : null)).catch(() => {}));
    if (!stored) return fresh;
    // With one bar of signal the stored copy answers after 4 s.
    return Promise.race([
      fresh.then((res) => (res.ok ? res : stored), () => stored),
      new Promise((ok) => setTimeout(() => ok(stored), 4000)),
    ]);
  })());
});
