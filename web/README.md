# BlueHotspot Web

Open the [hosted web client](https://mouse233.github.io/BlueHotspot/) to check,
start, or stop the existing Wi-Fi hotspot on a nearby Android device. The
Android server handles hotspot control. Commands travel over the encrypted BLE
connection using the [BlueHotspot v1 protocol](../docs/protocol/PROTOCOL.md).

## Use it

1. On the Android device, run the [BlueHotspot server](../android/README.md)
   with its chosen permission method configured. Leave the server running.
2. Open the web client using Chrome or Edge on Windows or macOS, or Chrome on
   Android. On iPhone or iPad, install the
   [beacio](https://apps.apple.com/app/beacio/id6761301368) Safari extension and
   use it to give Safari Web Bluetooth access.
3. Select **Connect device**, choose the nearby Android server, and accept the
   system pairing prompt if it appears. The picker may show an unnamed device.
4. Start, stop, or refresh the hotspot status. After starting it, join from
   your device's Wi-Fi settings.

If you see repeated timeouts, use a current Android server build. The server
included with the Web client change supports small GATT notification packets on
links where the browser or operating system does not negotiate a larger MTU.

Open the released page once while online to let a browser with service worker
support cache it. You can then reopen the same URL offline while the cache is
available. beacio pairing, hotspot control, and offline use have yet to be
verified on an iPhone.

## Install as an app

The web client ships a web app manifest, icons, and an offline cache, so it can
be installed like a native app. In Chrome or Edge, use the install button in
the address bar. On iPhone or iPad, open the page in a browser with Web
Bluetooth support, tap **Share**, and choose **Add to Home Screen**. Installed
copies open without browser chrome and start from the offline cache. Bluetooth
access still depends on the browser or extension you use, and hotspot control
from an installed iPhone web app has yet to be verified.

## Develop locally or self-host

From `web/` with Node.js 24 and npm:

```sh
npm ci
npm test
npm run dev
```

Open the localhost URL printed by Vite. Use `npm run build` to create `dist/`
and `npm run preview` to serve the production build locally. For remote access,
serve the contents of `dist/` over HTTPS. The build uses relative asset URLs so
it can be hosted at the root or in a subdirectory. All files in `dist/`,
including `service-worker.js`, belong in the same deployment.

## Publish a fork on GitHub Pages

In the fork's **Settings → Pages**, choose **GitHub Actions** as the source.
Run **Web client and GitHub Pages** on `main`, or push a change to `web/` on
`main`. The workflow tests, builds, and publishes `web/dist` and reports the
site URL. Update the hosted URL and source link in your fork if you redistribute
it under a different repository name or domain.
