# Privacy Policy — BroCode Linux (`dev.brocode.terminal`)

**Last updated:** 2026-12-07

BroCode Linux is a local-first, open-source Linux container and developer terminal for Android.

## Data Collection & Telemetry
- **No analytics, ads, crash-reporting SDKs, or user tracking** are included in the app or the companion PC plugin.
- **No personal data is uploaded** to any server operated by the BroCode Linux authors.

## Network Requests Made by the App
The app only makes outbound network requests in the following explicit cases:
1. **First-launch Ubuntu Rootfs Download:** Downloads the unmodified official Canonical `ubuntu-base-24.04.5-base-arm64.tar.gz` image over HTTPS from Canonical (`cdimage.ubuntu.com/ubuntu-base/releases/24.04.5/release/`) and verifies its pinned SHA-256 digest before extraction.
2. **Linux Package & Optional CLI Installation:** Runs standard `apt-get` against Ubuntu repositories and (optionally) installs developer tools inside the local Ubuntu container.
3. **Update Check (User-Initiated):** Opening *About* checks GitHub Releases (`api.github.com`) for a newer version number.

## Local Permissions & Hardware Access
Hardware permissions (microphone, camera, location, sensors, storage) are requested only when used and remain strictly on-device. The local Android bridge binds exclusively to `127.0.0.1:14321` (loopback) and is never exposed to the LAN unless explicitly forwarded by the user over ADB.

## Contact
Privacy questions can be opened at: https://github.com/localhost-server/brocode-linux/issues
