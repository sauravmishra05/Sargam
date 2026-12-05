const CACHE_NAME = 'sargam-cache-v8';
const urlsToCache = [
  './',
  './index.html',
  './css/style.css',
  './css/liquid-glass.css',
  './js/audius.js',
  './js/data.js',
  './js/app.js',
  './js/player.js',
  './js/ui.js',
  './assets/logo.svg',
  './assets/sargam-icon.png',
  './assets/sargam-icon-192.png',
  './assets/sargam-icon-512.png',
  './assets/ic_launcher-playstore.png'
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME).then((cache) => cache.addAll(urlsToCache))
  );
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((cacheNames) => {
      return Promise.all(
        cacheNames.map((cacheName) => {
          if (cacheName !== CACHE_NAME) {
            return caches.delete(cacheName);
          }
        })
      );
    })
  );
  self.clients.claim();
});

self.addEventListener('fetch', (event) => {
  if (event.request.method !== 'GET') return;

  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin || url.pathname.endsWith('.apk')) {
    return;
  }

  // Network-First so users always receive the latest website & update.json immediately
  event.respondWith(
    fetch(event.request)
      .then((response) => {
        if (response && response.status === 200) {
          const responseClone = response.clone();
          caches.open(CACHE_NAME).then((cache) => cache.put(event.request, responseClone));
        }
        return response;
      })
      .catch(() => caches.match(event.request))
  );
});
