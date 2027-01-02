<p align="center">
  <img src="assets/brand/camframe-logo-banner.png" alt="camframe" width="640" />
</p>

<h1 align="center">camframe — Multi-Camera Hub &amp; Smart Photo Frame</h1>

An always-on, self-hosted local camera hub and smart photo frame powered by [`go2rtc`](https://github.com/AlexxIT/go2rtc). Turn any spare Android tablet into a 24/7 display that:

- Automatically discovers **ONVIF / RTSP cameras** on your Wi-Fi network (works with **0, 1, 2, 3, 4, 6+** cameras — the layout adapts automatically)
- Runs **completely locally** without needing a PC left on 24/7 or Termux
- Acts as a **single hub** that re-shares camera streams to your **Android TV / Google TV** and **phone away from home**, avoiding single-session limits common on budget IP cameras
- Doubles as a **Smart Photo Frame** using either a local tablet folder (offline) or a **Google Photos shared album link**

---

## Architecture

```mermaid
flowchart LR
    C1["IP Camera 1 (RTSP / ONVIF)"] --> HUB
    C2["IP Camera 2 (RTSP / ONVIF)"] --> HUB
    CN["IP Camera N (RTSP / ONVIF)"] --> HUB
    HUB["Android Tablet Hub\n(Embedded go2rtc :1984)"] --> TAB["Tablet Display\n(Live Cameras + Photo Frame)"]
    HUB --> TV["Android TV / Google TV\n(HomeCamTV.apk)"]
    HUB --> PHONE["Phone / Browser\n(via Tailscale or VPN)"]
```

**Why one Hub matters:** Many consumer Wi-Fi cameras allow only **one** active RTSP connection at a time. The Hub pulls a single stream per camera and distributes it smoothly to every screen on your network.

---

## Features

### Live Cameras Tab
- **Automatic Discovery:** Built-in ONVIF WS-Discovery (`239.255.255.250:3702`) + multi-port RTSP probing (`554`, `5543`, `8554`, `10554`) across common stream paths.
- **Adaptive Grid:** Automatically rearranges for any number of cameras:
  | Cameras | Layout |
  | --- | --- |
  | `0` | Onboarding card with **Scan Network** / **Add Camera** |
  | `1` | Fullscreen `1×1` |
  | `2` | Side-by-side `2×1` (`1×2` in portrait) |
  | `3–4` | `2×2` grid |
  | `5–6` | `3×2` grid |
  | `7+` | Responsive `auto-fit` grid |
- **Built-in Camera Manager:** Scan network, add/edit/delete cameras, rename cards, and enter credentials inline for password-protected cameras — stored persistently in Android `SharedPreferences`.
- **Resilient 24/7 Playback:**
  - Uses HTTP fMP4 on Android WebView and remote viewers (avoids WebRTC UDP NAT issues and leaked consumers).
  - Uses WebRTC with automatic HTTP fMP4 fallback on desktop browsers.
  - Native Android hardware-accelerated **HD player** (`TextureView` + `MediaPlayer` with HLS → MPEG-TS → MP4 fallback) per camera to handle high-resolution H.265/HEVC main streams that WebView cannot decode.
  - Exponential backoff reconnect (`2.5s → 8s`), buffering indicator, `20s` stall tolerance, `PARTIAL_WAKE_LOCK`, and `WifiManager.WifiLock` (`LOW_LATENCY` / `HIGH_PERF`).
  - Automatic IP tracking: only re-scans when a saved camera stops responding, and hot-reloads only the camera whose IP changed.

### Photo Frame Tab
- **Two Sources:**
  - **Local Folder:** Pick any folder on your tablet or SD card via Android's Storage Access Framework (works 100% offline, persists across reboots).
  - **Google Photos Shared Album:** Paste any public shared album link (`https://photos.app.goo.gl/...`). Photos auto-refresh every 6 hours with no OAuth login or expiring tokens.
- **Framing Modes** *(tap to cycle)*:
  - **Smart (Default):** Displays the full uncropped photo centered over a softly blurred, color-matched ambient background — portrait photos never lose heads or edges.
  - **Fit:** Full photo with clean black letterboxing.
  - **Fill:** Edge-to-edge crop.
- **Controls** *(tap photo to show/hide; auto-hides after 7 seconds)*: Source switcher (`Local` / `Google Photos`), `Folder…`, `Album Link…`, `‹` / `Pause` / `›`, slide duration (`5s / 10s / 15s / 30s / 60s`), `Order / Shuffle`, `Smart / Fit / Fill`, and refresh (`↻`).
- Floating clock, date, optional local weather ([Open-Meteo](https://open-meteo.com/), no API key required), and a live camera status pill (`X/Y Live`) that jumps straight back to **Live Cameras**.

### Always-On Kiosk Features
- Screen kept awake (`FLAG_KEEP_SCREEN_ON` in app / Wake Lock API in browser)
- Sticky immersive fullscreen (system status & navigation bars hidden)
- **Night Dim** toggle and subtle 1–2 px burn-in pixel shift every 5 minutes
- Automatic device timezone & locale detection (no hardcoded location)

---

## Repository Layout

```text
├── assets/
│   └── brand/                # Logo banner, app icons, SVG mark & favicon
├── android/                  # Standalone Android Hub APK source (embeds go2rtc arm64)
│   ├── AndroidManifest.xml
│   ├── RepackApk.java        # Normalizes asset slashes & stores .so uncompressed (ZIP STORE)
│   ├── build-apk.ps1         # Build script (no Gradle / Android Studio needed)
│   ├── res/
│   └── src/com/homecam/dashboard/
│       ├── BootReceiver.java
│       ├── CameraRegistry.java
│       ├── Go2RtcService.java
│       ├── MainActivity.java
│       ├── PhotoLibrary.java
│       └── PhotoServer.java
├── tv/                       # Lightweight Android TV / Google TV Leanback viewer APK
│   ├── AndroidManifest.xml
│   ├── build-tv-apk.ps1
│   ├── res/
│   └── src/com/homecam/tv/
│       └── TvMainActivity.java
├── dashboard/                # Dynamic web UI (served by go2rtc static_dir)
│   ├── index.html
│   └── manifest.json
├── config/
│   └── go2rtc.example.yaml
└── scripts/
    ├── discover-cameras.py   # Cross-platform ONVIF/RTSP scanner (zero dependencies)
    ├── setup-termux.sh       # Optional Termux setup script for Android
    └── start-dashboard.bat   # Windows launcher
```

---

## Option 1: Build & Install the Standalone Android Hub APK

No Gradle or Android Studio is required — only **JDK 11+** and the **Android SDK command-line tools**.

### Prerequisites
- **JDK 11 or newer** (`javac` and `keytool`)
- **Android SDK Command-line Tools** with:
  - `platforms;android-34`
  - `build-tools;34.0.0`
- Set `ANDROID_HOME` to your SDK directory (or place the SDK at `android/sdk/`).
- Download **`go2rtc_linux_arm64`** from [AlexxIT/go2rtc Releases](https://github.com/AlexxIT/go2rtc/releases/latest).

### Build Steps (Windows PowerShell)
1. Clone this repository:
   ```powershell
   git clone https://github.com/rakshithkumarks/camframe.git
   cd camframe
   ```
2. Place `go2rtc_linux_arm64` at:
   ```text
   android/lib/arm64-v8a/libgo2rtc.so
   ```
   *(If using an `android/app/` layout, place it at `android/app/lib/arm64-v8a/libgo2rtc.so`.)*
3. Copy the web dashboard files into `android/assets/www/`:
   ```powershell
   New-Item -ItemType Directory -Force -Path android\assets\www
   Copy-Item dashboard\* android\assets\www\ -Force
   ```
4. Set a keystore password and run the build script:
   ```powershell
   $env:KEYSTORE_PASS = "your-strong-password"
   powershell -NoProfile -ExecutionPolicy Bypass -File android\build-apk.ps1
   ```
   The first run creates `android/homecam.jks` (gitignored — keep it safe and never commit it) and outputs **`android/out/HomeHub.apk`** (~5 MB, v2 + v3 signed, page-aligned).

### Install & Configure on Your Tablet
1. Install `HomeHub.apk` on your Android tablet (allow **Install unknown apps** if prompted, or install via `adb install -r android\out\HomeHub.apk`).
2. Grant the **notification permission** when prompted (keeps the embedded `go2rtc` foreground service alive).
3. **Important for 24/7 use:**
   - Open **Settings → Apps → Home Hub → Battery → Unrestricted**
   - If keeping the tablet plugged in permanently, enable battery charge limiting (80–85% protect battery mode if your tablet supports it).
4. Inside the app, tap **Scan Network** (or **Cameras → Scan Network**):
   - Open (unauthenticated) RTSP cameras start streaming automatically.
   - Password-protected cameras display **Set Credentials** — tap it and enter the camera's username/password directly on screen.
5. Tap the weather text in the footer to pick your city (optional).

---

## Option 2: Install on Android TV / Google TV (`HomeCamTV.apk`)

`tv/` builds a tiny (~17 KB) Leanback viewer that works on **both 32-bit (`armeabi-v7a`) and 64-bit** Android TVs. It does **not** connect directly to your cameras — instead it automatically discovers your running Hub on port `1984` and displays the exact same adaptive dashboard.

### Build & Install
```powershell
$env:KEYSTORE_PASS = "your-strong-password"
powershell -NoProfile -ExecutionPolicy Bypass -File tv\build-tv-apk.ps1
adb connect <TV_IP>:5555
adb install -r tv\out\HomeCamTV.apk
```
*(Uses the same SDK and keystore as `android/`.)*

### TV Remote Controls
- **D-pad / OK:** Navigate and click tabs or buttons
- **Menu:** Switch to the **Photo Frame** tab
- **Play/Pause:** Reload the dashboard
- Appears in your TV's app row with its own Leanback banner

---

## Option 3: Run on Desktop / Server (Windows, Linux, macOS)

If you prefer running `go2rtc` on a PC, Raspberry Pi, or mini-server instead of an Android tablet:

1. Download the matching `go2rtc` binary from [AlexxIT/go2rtc Releases](https://github.com/AlexxIT/go2rtc/releases/latest).
2. Auto-discover cameras and generate `go2rtc.yaml` (requires Python 3, zero external packages):
   ```bash
   python scripts/discover-cameras.py --write-config go2rtc.yaml
   ```
   *(Pass `--subnet 192.168.1` if auto-detection picks the wrong interface.)*
3. If any camera requires authentication, uncomment its lines in `go2rtc.yaml` and replace `USER:PASSWORD`. URL-encode special characters in passwords (e.g., `@` → `%40`).
4. Copy `dashboard/` to `www/` next to `go2rtc` and `go2rtc.yaml`.
5. Start `go2rtc`:
   - **Windows:** run `scripts/start-dashboard.bat`
   - **Linux/macOS:** `./go2rtc -config go2rtc.yaml`
6. Open **`http://localhost:1984/`** in any browser (or `http://<HOST_IP>:1984/` from tablets, TVs, or phones on your LAN).

---

## Option 4: Run on Android via Termux (No APK Build)

1. Install **Termux** from F-Droid (avoid outdated Play Store builds).
2. Run `scripts/setup-termux.sh` (pass your temporary file host URL as the first argument, or copy the files manually to `~/home-hub/`).
3. Start with `bash ~/home-hub/start.sh` and open **`http://127.0.0.1:1984/`** in Chrome or Fully Kiosk Browser.

---

## Viewing Cameras Away From Home (Remote Access)

Avoid exposing raw `go2rtc` (`:1984`) directly to the public internet or forwarding ports on your router.

### Recommended: Private Mesh VPN (Tailscale)
Works seamlessly even behind ISP **CGNAT** (no port forwarding, no domain, end-to-end WireGuard encrypted):
1. Install **Tailscale** on your **Hub device** (tablet/server) and on your **phone**.
2. Sign in to the same account on both devices.
3. On Android, set **Settings → Apps → Tailscale → Battery → Unrestricted**.
4. Open **`http://<HUB-TAILSCALE-IP>:1984/`** in your phone browser from anywhere on 4G/5G.

### Alternative: Public HTTPS URL with Login (Cloudflare Tunnel)
If you want browser access without installing a VPN app on your phone, point your own domain to Cloudflare, run `cloudflared` pointing to `http://127.0.0.1:1984`, and protect it behind **Cloudflare Access** (Email OTP login).

---

## Security Notes

- Keep `go2rtc.yaml`, `*.jks`, and local camera credentials private — they are already listed in `.gitignore`.
- Cameras with unauthenticated RTSP streams can be viewed by anyone on your local Wi-Fi; enable RTSP/ONVIF authentication in your camera's official app where supported.
- When using `api.listen: ":1984"`, keep access restricted to your trusted LAN / VPN (or add HTTP authentication / a reverse proxy with TLS).
- Shared Google Photos album links allow anyone with the link to view those photos — use a dedicated album containing only photos you're comfortable displaying on a wall frame.

---

## Troubleshooting

- **App opens to a blank screen or crashes immediately on Android 12–14:** Make sure you built with this repo's `MainActivity.java` (system bar hiding runs safely after `setContentView`) and `RepackApk.java` (stores `libgo2rtc.so` uncompressed with 4 KB alignment via `zipalign -p 4`, and uses forward slashes for `assets/www/`).
- **One camera disconnects when opening a second device:** Point all extra screens (TV, laptop, phone) at the Hub (`http://<HUB_IP>:1984/`), **not** directly at the camera's RTSP URL.
- **High-resolution H.265 stream won't play in WebView:** Tap the **HD** button on that camera card inside the Android Hub app to launch the native hardware-accelerated player (uses HLS/MPEG-TS/MP4 fallback).
- **Camera stops working after a router reboot:** Tap **Cameras → Scan Network** (or wait up to 5 minutes for the background watchdog). For instant recovery, set static DHCP reservations for each camera's MAC address in your router.
- **Hub keeps stopping in the background on Android:** Check that **Battery** is set to **Unrestricted** for both the Hub app and Tailscale (if used), and allow notification permission.
- **TV says "Could not find Home Hub":** Confirm the Hub app is running and serving port `1984` on the same Wi-Fi subnet.

---

## Credits

- Powered by [`AlexxIT/go2rtc`](https://github.com/AlexxIT/go2rtc)
- Weather data provided by [Open-Meteo](https://open-meteo.com/)

## License

MIT — use, modify, and share freely.
