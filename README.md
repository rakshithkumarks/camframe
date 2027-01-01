# Home Hub — Generic Multi-Camera Dashboard & Smart Photo Frame

An always-on, zero-dependency local camera hub and smart photo frame powered by [`go2rtc`](https://github.com/AlexxIT/go2rtc). Works with **any number of ONVIF / RTSP cameras** (0, 1, 2, 3, 4, 6+ — the grid adapts automatically) with no hardcoded brands, IPs, or passwords.

## Architecture

- **Android Hub APK (`android/`)** — embeds `go2rtc` (`arm64-v8a`) in a Foreground Service with `PARTIAL_WAKE_LOCK` + `WifiLock`, keeps the screen always on, serves `:1984` to the local network and VPN clients (e.g. Tailscale), and includes a built-in **ONVIF / RTSP LAN scanner** + **Camera Manager** modal.
- **Android TV Viewer APK (`tv/`)** — lightweight (~17 KB) Leanback viewer compatible with 32-bit `armeabi-v7a` and 64-bit Android TVs. Auto-discovers the Hub on port `1984` so one Hub shares streams to every screen without hitting single-session camera limits.
- **Dynamic Web Dashboard (`dashboard/`)** — automatically reads `GET /api/streams` (and the Android `CameraRegistry`) and adapts its layout:
  - `0` cameras → onboarding card with **Scan Network** / **Add Camera**
  - `1` camera → `1×1` fullscreen
  - `2` cameras → `2×1` side-by-side (`1×2` portrait)
  - `3–4` cameras → `2×2` grid
  - `5–6` cameras → `3×2` grid
  - `7+` cameras → responsive `auto-fit` grid
- **Photo Frame Tab** — full-bleed ambient slideshow from a **local tablet folder** (offline, Storage Access Framework) or a **Google Photos shared album link** (`https://photos.app.goo.gl/...`, auto-refreshes every 6 hours) with **Smart** ambient-blur framing (`Smart → Fit → Fill`).
- **Cross-Platform CLI Scanner (`scripts/discover-cameras.py`)** — discovers ONVIF / RTSP cameras on any `/24` subnet and writes a ready-to-use `go2rtc.yaml`.

## Quick Start

### Option 1: Scan Cameras on Any Computer (Windows / Linux / macOS / Termux)
```bash
python scripts/discover-cameras.py --write-config go2rtc.yaml
```
If a camera requires credentials, fill in `USER:PASSWORD` and uncomment its entry in `go2rtc.yaml`. Start `go2rtc` serving `dashboard/` as `www/`, then open `http://localhost:1984/`.

### Option 2: Build the Standalone Android Hub APK (No Gradle / Android Studio)
Requires **JDK 11+** and Android SDK `commandlinetools` (`platforms;android-34`, `build-tools;34.0.0`).
1. Download `go2rtc_linux_arm64` from [AlexxIT/go2rtc Releases](https://github.com/AlexxIT/go2rtc/releases/latest) to `android/app/lib/arm64-v8a/libgo2rtc.so`.
2. Copy `dashboard/*` into `android/app/assets/www/`.
3. Set your own keystore password in `android/build-apk.ps1` (never commit `.jks` files).
4. Run `android/build-apk.ps1` to compile, repack (`RepackApk.java`, true ZIP `STORE` + forward-slash paths), align (`zipalign -p 4`), and sign (`v2` + `v3`).
5. On the tablet, install the APK, grant notification permission, and set **Battery → Unrestricted**.
6. Open the app, tap **Scan Network**, and enter credentials for any locked camera directly on screen.

### Option 3: Build the Android TV Viewer APK
Run `tv/build-tv-apk.ps1` (uses the same Android SDK tools & keystore) and install `HomeCamTV.apk` on your Android TV / Google TV.
- Remote shortcuts: **Menu** → Photo Frame tab, **Play/Pause** → reload, **D-pad** → navigate controls.

### Remote Viewing Away From Home
Because the Hub binds `:1984` and serves remote-friendly HTTP MP4 streams, install a private mesh VPN such as **Tailscale** on both the Hub tablet and your phone (same account) and open `http://<HUB-VPN-IP>:1984/` from anywhere — no router port forwarding required.
