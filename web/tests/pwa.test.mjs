import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile, stat } from 'node:fs/promises';

const root = new URL('../', import.meta.url);

test('the web app manifest declares an installable app', async () => {
  const manifest = JSON.parse(await readFile(new URL('public/manifest.webmanifest', root), 'utf8'));

  assert.equal(manifest.display, 'standalone');
  assert.equal(manifest.start_url, './');
  assert.equal(manifest.scope, './');
  assert.ok(manifest.name);

  const sizes = manifest.icons.map(icon => icon.sizes);
  assert.ok(sizes.includes('192x192'), 'has a 192px icon');
  assert.ok(sizes.includes('512x512'), 'has a 512px icon');
  assert.ok(manifest.icons.some(icon => icon.purpose === 'maskable'), 'has a maskable icon');

  for (const icon of manifest.icons) {
    const file = new URL(`public/${icon.src}`, root);
    assert.ok((await stat(file)).size > 0, `${icon.src} exists`);
  }
});

test('the page links the manifest and the iOS home screen metadata', async () => {
  const html = await readFile(new URL('index.html', root), 'utf8');

  assert.match(html, /rel="manifest" href="\.\/manifest\.webmanifest"/);
  assert.match(html, /rel="apple-touch-icon" href="\.\/icons\/apple-touch-icon\.png"/);
  assert.match(html, /name="apple-mobile-web-app-capable" content="yes"/);
  assert.match(html, /name="theme-color"/);
});
