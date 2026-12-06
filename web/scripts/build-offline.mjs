import { createHash } from 'node:crypto';
import { readdir, readFile, writeFile } from 'node:fs/promises';

const output = new URL('../dist/', import.meta.url);
const assetNames = (await readdir(new URL('assets/', output))).sort();
const iconNames = (await readdir(new URL('icons/', output))).sort();
const precache = [
  'index.html',
  'manifest.webmanifest',
  ...iconNames.map(name => `icons/${name}`),
  ...assetNames.map(name => `assets/${name}`),
];

function offlinePage(version, files) {
  const scope = self.registration.scope;
  const prefix = `bluehotspot:${scope}:`;
  const cacheName = `${prefix}${version}`;
  const index = new URL('index.html', scope).href;
  const urls = new Set(files.map(file => new URL(file, scope).href));

  self.addEventListener('install', event => {
    event.waitUntil(caches.open(cacheName).then(cache => cache.addAll([...urls])));
  });

  self.addEventListener('activate', event => {
    event.waitUntil((async () => {
      for (const key of await caches.keys()) {
        if (key.startsWith(prefix) && key !== cacheName) await caches.delete(key);
      }
      await self.clients.claim();
    })());
  });

  self.addEventListener('fetch', event => {
    const { request } = event;
    if (request.method !== 'GET') return;
    const url = new URL(request.url);
    if (request.mode === 'navigate') {
      url.search = '';
      if (url.href !== scope && url.href !== index) return;
      event.respondWith(fetch(request).catch(async () => {
        const cache = await caches.open(cacheName);
        return await cache.match(index) ?? Response.error();
      }));
    } else if (urls.has(request.url)) {
      event.respondWith(caches.open(cacheName).then(async cache =>
        await cache.match(request) ?? fetch(request)));
    }
  });
}

const source = offlinePage.toString();
const hash = createHash('sha256').update(source);
for (const file of precache) hash.update(file).update(await readFile(new URL(file, output)));
const version = hash.digest('hex').slice(0, 16);
await writeFile(new URL('service-worker.js', output), `(${source})(${JSON.stringify(version)}, ${JSON.stringify(precache)});\n`);
