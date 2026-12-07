# BlueHotspot

BlueHotspot lets a controller device start, stop, and inspect the status of an
Android device's already-configured Wi-Fi hotspot over encrypted Bluetooth Low
Energy (BLE). It never reads, generates, stores, or transmits the hotspot SSID
or passphrase.

The Android server uses the permission method explicitly selected in its
settings: a verified Shizuku session or a KernelSU-compatible ROOT-enabled
device. It does not silently fall back from one method to the other.

<a href="https://github.com/mouse233/BlueHotspot/releases/latest"><img src="https://raw.githubusercontent.com/rubenpgrady/get-it-on-github/main/get-it-on-github.png" alt="Get it on GitHub" height="60"></a>

[Open BlueHotspot Web](https://mouse233.github.io/BlueHotspot/)

## Components and status

| Component | Role | Status |
| --- | --- | --- |
| Android server | Controls the Android system hotspot and exposes the BLE GATT service. | Implemented |
| Android client | Controls an Android server over BLE. | Implemented |
| iOS client | Controls an Android server over BLE. | Implemented; CI produces an unsigned IPA |
| Web client | Controls an Android server over Web Bluetooth. | Hosted on GitHub Pages; on-device BLE control testing is pending |
| HarmonyOS NEXT client | Native ArkTS/ArkUI BLE controller. | **Experimental**; CI builds it, but on-device BLE testing is pending |

## Use the web client

1. Run the BlueHotspot server on a nearby Android device with its hotspot and
   permission method configured.
2. Open the [web client](https://mouse233.github.io/BlueHotspot/) in Chrome or
   Edge on Windows or macOS, or Chrome on Android. On iPhone or iPad, install
   the [beacio](https://apps.apple.com/app/beacio/id6761301368) Safari extension
   (experimental). Safari needs it to connect over Web Bluetooth. Do not add the
   page to the Home Screen on iPhone or iPad: installed web apps cannot load
   Safari extensions.
3. Select **Connect device**, choose the Android server, and accept the system
   pairing prompt if it appears. You can then check, start, or stop its hotspot.

The website serves the interface. Hotspot commands travel directly over BLE.
Open the page once while online to let a browser with service worker support
cache it for later offline use. See the [Web client guide](web/README.md) for
setup details and troubleshooting.

## Requirements

### Android server

- Android 16 (API 36) or newer.
- Bluetooth permission and an enabled Bluetooth adapter.
- A Shizuku v13+ session started with Root or ADB debugging, or a rooted device
  that grants BlueHotspot direct superuser access.
- Permission for the BLE foreground service to keep running.

The `TetheringManager` route requires API 36+ and may require a privileged or
system install. Declaring `TETHER_PRIVILEGED` does not grant it to a normal APK.
When Shizuku runs through ADB debugging, the device ROM must grant the shell
user that permission.

### Controller clients

- **Android:** Android 16 (API 36)+ with Bluetooth enabled.
- **iOS:** iOS 17+ with Bluetooth permission.
- **Web:** Bluetooth enabled and a [compatible browser](#use-the-web-client).
- **HarmonyOS NEXT:** a BLE-capable HarmonyOS NEXT / OpenHarmony device, a
  compatible DevEco Studio and SDK, and Bluetooth permission. This client is
  experimental and has not yet received on-device BLE validation.

## What the protocol does

The controller discovers the Android server's encrypted GATT service, pairs at
the system level, and sends a small set of versioned commands:

`HELLO`, `GET_STATUS`, `START_HOTSPOT`, `STOP_HOTSPOT`, `GET_BATTERY`, and
`PING`.

The Android server returns status, lifecycle events, the device battery level,
and stable error names. Older servers answer `GET_BATTERY` with
`UNKNOWN_REQUEST`, so clients treat a missing level as unavailable rather than
as a failure.
BLE link encryption and bonding are the v1 authentication boundary. Full
application-level identity management, trusted-peer revocation,
challenge-response, and replay protection are deferred to a later iteration.

The canonical protocol documents are:

- [Protocol framing and commands](docs/protocol/PROTOCOL.md)
- [GATT service and characteristic UUIDs](docs/protocol/UUIDS.md)
- [Stable error codes](docs/protocol/ERROR_CODES.md)

## Build and CI

### Android

The development machine is Windows. From `android/`, use the checked-in Gradle
Wrapper:

```powershell
.\gradlew.bat test lint assembleDebug
```

GitHub Actions runs Android lint, unit tests, and debug builds. It uploads
`BlueHotspot-android-server-debug` and `BlueHotspot-android-client-debug`.
For Android implementation and privileged-backend details, see
[android/README.md](android/README.md).

### iOS

The iOS project is generated from `ios/project.yml` with XcodeGen and must be
built on macOS. The `Build iOS IPA` workflow compiles and packages an unsigned
`BlueHotspot-unsigned-ipa` artifact. It is a compile/package check only: it
cannot be installed until Apple signing certificates, provisioning profiles,
and a signing workflow are configured. See [ios/README.md](ios/README.md).

### Web

The Web client uses HTML, TypeScript, and CSS. Vite builds the static site.
With Node.js 24 and npm, run:

```sh
cd web
npm ci
npm test
npm run build
```

Use `npm run dev` for local development or `npm run preview` to preview the
production build. The [Web client and GitHub Pages workflow](.github/workflows/web-pages.yml)
tests and builds the client and publishes `web/dist` on `main`. You can also
serve that directory over HTTPS on your own host. See the
[self-hosting and fork instructions](web/README.md#develop-locally-or-self-host).

### HarmonyOS NEXT

Open `harmonyos/` with DevEco Studio and use the compatible SDK selected by the
IDE. The `HarmonyOS CI` workflow downloads a pinned command-line toolchain,
verifies its SHA-256 digest, installs dependencies, and builds unsigned HAP and
APP artifacts named `BlueHotspot-harmonyos-unsigned`.

This is build validation, not device validation: the client still needs
on-device BLE testing, and its existing Hypium tests require a
DevEco-compatible local or device test runtime. See
[HarmonyOS reference notes](docs/harmonyos/README.md).

## Package identifiers

- Android server: `io.github.mouse233.bluehotspot.server`
- Android client: `io.github.mouse233.bluehotspot.client`
- iOS client: `io.github.mouse233.bluehotspot.client.ios`
- HarmonyOS NEXT client: `io.github.mouse233.bluehotspot.client.harmonyos`

## Repository layout

```text
android/          Android server and Android controller client
ios/              SwiftUI iOS controller and XcodeGen specification
harmonyos/        ArkTS/ArkUI HarmonyOS NEXT controller (experimental)
web/              Static Web Bluetooth controller and self-hosting instructions
docs/protocol/    Platform-neutral BLE protocol specification
docs/             Architecture, platform notes, and project specification
.github/          GitHub Actions workflows and the HarmonyOS setup action
```

## Scope

BlueHotspot is intentionally limited to remote control of an already-configured
Android hotspot. Credential management, Wi-Fi configuration, SSID/password
transport or storage, and unrelated tethering workflows are outside the MVP.
