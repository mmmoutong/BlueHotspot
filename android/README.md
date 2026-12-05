# Android applications

The `:server` module is the Android hotspot server. The `:client` module is the Android controller client. The current implementation is intentionally small:

- `tethering/` starts and stops the Android system-configured Wi-Fi hotspot.
- `ui/` exposes a local diagnostic screen.
- `ble/` advertises the encrypted GATT control service.
- `client/` scans for the service as a BLE central, pairs with the server, and sends hotspot commands.

The project targets Android 16 as its minimum supported platform (API 36) and compiles against Android SDK Platform 37.1. The build versions are pinned in the [version catalog](gradle/libs.versions.toml) and [Gradle Wrapper configuration](gradle/wrapper/gradle-wrapper.properties). The tethering implementation itself requires API 36+.

The programmatic `TetheringManager` path is API 36+ and may require a privileged
or system installation. Declaring `TETHER_PRIVILEGED` in the manifest does not
grant that permission to an ordinary APK.

BlueHotspot accepts Shizuku v13+ started through Root or ADB debugging. Start
Shizuku and grant BlueHotspot access when prompted. BlueHotspot checks that the
UserService matches the Shizuku server's UID and has `TETHER_PRIVILEGED`, then
uses Android's caller package for that identity. ADB mode requires the ROM to
grant the shell user that permission.

For direct Root, grant BlueHotspot superuser access in your root manager and
tap **Test again** if the previous check failed. BlueHotspot retries from a
fresh Root helper process so the BLE service can keep running.

Both privileged backends start and stop the already-configured Internet hotspot without
reading or changing its SSID or passphrase. The selected backend is used exclusively;
failure is reported instead of silently falling back.

Build from this directory with the checked-in Gradle Wrapper. On Windows run:

```powershell
.\gradlew.bat :server:assembleDebug :client:assembleDebug
```

Android Studio should use the Gradle Wrapper distribution configured in
`gradle/wrapper/gradle-wrapper.properties`.

## Sharing the server's VPN

Select and authorize the **Root** backend, connect a VPN with an IPv4 default
route and IPv4 DNS, and start the hotspot. Turn on **Share current VPN** on the
server or **Share Android VPN** in the paired Android, iOS, HarmonyOS NEXT or
Web controller. Only one
tethered Wi-Fi interface and one Android VPN are supported at a time.

Sharing is off by default and ends when the hotspot stops. It redirects
IPv4 DNS to the VPN's configured resolver and blocks IPv6 forwarding on the
hotspot interface. When the VPN disappears and the hotspot remains up, the
server keeps forwarding blocked and resumes when a usable VPN returns.
Turning sharing off restores the hotspot's regular routing.

Tethering hardware and eBPF offload can bypass firewall rules. For sharing,
the server requires the Android developer option **Tethering hardware
acceleration** to be off and the ROM's tethering BPF offload to be disabled.
The ROM controls the BPF setting separately. The server checks both in
`dumpsys tethering` and leaves the device settings to the system or ROM.
If the controller reports an offload error, check the server log for the
failed check. Leave both off while sharing is active.

If the server process is killed, its next launch attempts to clean up any
saved rules. Rebooting also clears the kernel's temporary rules.

## BLE control

When the app has Bluetooth permissions and Bluetooth is enabled, it advertises
the v1 encrypted GATT service defined in `../docs/protocol/PROTOCOL.md`. The command
characteristic accepts hotspot control, handshake and status commands and the
negotiated VPN sharing extension. Commands carry no shell text or hotspot
credentials. Android's
BLE link pairing/encryption is required before control characteristics can be
used.
