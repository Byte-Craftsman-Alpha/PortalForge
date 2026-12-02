<div align="center">
  <img src="assets/icon.png" alt="PortalForge Icon" width="108" height="108" />
  <h1>PortalForge</h1>
  <p>
    <strong>A Dual-Mode Captive Portal Wi-Fi Hotspot Console for Android — Open Wi-Fi, Automatic Sign-In Prompts, Internet Sharing, Bandwidth Shaping &amp; Data Caps without modifying Android's saved hotspot settings.</strong>
  </p>

  <p>
    <a href="https://github.com/Byte-Craftsman-Alpha/PortalForge/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Byte-Craftsman-Alpha/PortalForge/ci.yml?branch=main&style=flat-square&logo=githubactions&logoColor=white&label=CI" alt="CI Status"></a>
    <a href="https://github.com/Byte-Craftsman-Alpha/PortalForge/releases/latest"><img src="https://img.shields.io/github/v/release/Byte-Craftsman-Alpha/PortalForge?style=flat-square&color=78d8ba&logo=android&logoColor=white" alt="Latest Release"></a>
    <a href="https://byte-craftsman-alpha.github.io/PortalForge/"><img src="https://img.shields.io/badge/Docs-GitHub%20Pages-b6a3f5?style=flat-square&logo=githubpages&logoColor=white" alt="Documentation Website"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue?style=flat-square" alt="License"></a>
    <img src="https://img.shields.io/badge/Android-7.0%20%E2%80%93%2015%2B-3ddc84?style=flat-square&logo=android&logoColor=white" alt="Android 7.0+">
    <img src="https://img.shields.io/badge/Mode-Root%20Open%20Gateway%20%7C%20No--Root%20Proxy-9e83f0?style=flat-square" alt="Dual Mode">
  </p>

  <p>
    <a href="#overview">Overview</a> •
    <a href="#visual-tour">Visual Tour</a> •
    <a href="#dual-mode-architecture">Dual-Mode Architecture</a> •
    <a href="#key-features">Key Features</a> •
    <a href="#installation--quick-start">Quick Start</a> •
    <a href="#building--testing">Build &amp; Test</a> •
    <a href="#documentation">Documentation</a> •
    <a href="#owner--maintainer">Maintainer</a>
  </p>
</div>

---

## Table of Contents

- [Overview](#overview)
- [Visual Tour](#visual-tour)
- [Dual-Mode Architecture](#dual-mode-architecture)
  - [Mode Comparison](#mode-comparison)
  - [Packet & Portal Flow](#packet--portal-flow)
- [Key Features](#key-features)
- [Installation & Quick Start](#installation--quick-start)
  - [1. Download & Install APK](#1-download--install-apk)
  - [2. Rooted Host Setup (Open Captive Gateway)](#2-rooted-host-setup-open-captive-gateway)
  - [3. Non-Rooted Host Setup (Local Hotspot + Proxy)](#3-non-rooted-host-setup-local-hotspot--proxy)
- [Building & Testing](#building--testing)
- [Documentation](#documentation)
- [Project Structure](#project-structure)
- [Contributing](#contributing)
- [Changelog](#changelog)
- [License](#license)
- [Owner & Maintainer](#owner--maintainer)

---

## Overview

**PortalForge** turns an Android device into a self-contained **Captive Portal Wi-Fi console** without overwriting or interfering with Android's built-in system hotspot configuration (`Settings → Hotspot & Tethering`).

Standard Android `LocalOnlyHotspot` apps suffer from major platform limitations: they force a random WPA2 password, offer no automatic captive-portal login prompt, provide zero internet sharing, and enforce no whole-device bandwidth or data limits. **PortalForge** solves this with a clean **Dual-Mode Engine**:

1. **Open Captive Gateway (Root):** Uses privileged `IWifiManager.startLocalOnlyHotspot` with a custom `SECURITY_TYPE_OPEN` configuration (zero Wi-Fi password, zero edits to saved hotspot settings), combined with a captive DNS forwarder, `iptables` NAT + HTTP port-80 interception + RFC 8908 `/capport` API, `tc` HTB/ingress bandwidth shaping, and real-time kernel byte-counter data caps.
2. **Local Hotspot + Authenticated Proxy (No Root):** Works out of the box on stock, non-rooted Android phones using `LocalOnlyHotspot` + a scannable **Wi-Fi QR code** + an authenticated HTTP/HTTPS `CONNECT` proxy (`:8888`) bound to the host's active upstream network, enforcing per-user Mbps throttling and exact byte quotas.

> [!NOTE]
> **Only the host device needs root for Open Gateway mode.** Guest/client phones, tablets, and laptops connect completely unmodified — no root or companion app required on client devices.

---

## Visual Tour

<div align="center">
  <table>
    <tr>
      <td align="center" width="25%">
        <img src="docs/assets/new-session.png" alt="New Hotspot Session" width="210" />
        <br /><sub><b>Dual-Mode Launcher</b><br />Auto-detects root readiness</sub>
      </td>
      <td align="center" width="25%">
        <img src="docs/assets/session-open-gateway.png" alt="Open Gateway Controls" width="210" />
        <br /><sub><b>Open Captive Gateway</b><br />Unencrypted SSID + NAT</sub>
      </td>
      <td align="center" width="25%">
        <img src="docs/assets/overview-live.png" alt="Live Network Overview" width="210" />
        <br /><sub><b>Live Telemetry</b><br />Throughput &amp; byte accounting</sub>
      </td>
      <td align="center" width="25%">
        <img src="docs/assets/session-proxy-qr.png" alt="Non-Rooted Proxy & QR" width="210" />
        <br /><sub><b>No-Root Local + Proxy</b><br />1-scan Wi-Fi QR &amp; proxy info</sub>
      </td>
    </tr>
  </table>
</div>

---

## Dual-Mode Architecture

### Mode Comparison

| Capability | Open Captive Gateway (`Root`) | Local Hotspot + Proxy (`No Root`) |
| --- | --- | --- |
| **System Hotspot Settings** | Untouched (`WifiConfigStoreSoftAp.xml` preserved) | Untouched (`LocalOnlyHotspot`) |
| **Wi-Fi Encryption** | **Open (No Wi-Fi password)** + custom SSID | Temporary WPA2 + **Wi-Fi QR Code** |
| **Captive Login Popup** | **Automatic** (`"Sign in to Wi-Fi network"` via DNS + HTTP `302` + `/capport`) | Manual portal URL (`http://<host-ip>:8080/`) |
| **Unauthenticated Access** | All internet blocked (`FORWARD DROP`, `443`/`853` fast `REJECT`) | Direct internet unavailable; proxy redirects HTTP / blocks `CONNECT` |
| **Internet Sharing** | **Full transparent NAT** (`MASQUERADE` + policy `ip rule`) for all apps | **Authenticated HTTP/HTTPS `CONNECT` proxy** (`:8888`) |
| **Bandwidth Control** | Kernel **`tc` HTB** (download) + **ingress policing** (upload) | Shared per-user **token-bucket rate limiter** in proxy |
| **Data Usage Cap** | Exact kernel **`iptables` byte counters** + auto-cutoff & re-captive | Exact **bidirectional proxy byte ledger** + instant tunnel close |

### Packet & Portal Flow

```mermaid
flowchart LR
  Client["Guest Device (Unrooted)"] -->|"1. Joins Open Wi-Fi / QR"| AP["PortalForge SoftAP (wlan1)"]
  AP -->|"Unauthenticated"| Gate["DNS :5353 + HTTP :80 -> :8080"]
  Gate -->|"302 Found + /capport"| Login["Captive Login Prompt"]
  Login -->|"POST /login (PBKDF2 + Policy)"| Auth{"Authorized?"}
  Auth -->|"Yes (Root Gateway)"| NAT["PF_FWD + tc HTB + MASQUERADE -> Upstream"]
  Auth -->|"Yes (No-Root Proxy)"| Proxy["GuestProxyServer :8888 (Token Bucket + Quota)"]
  Auth -->|"Quota Hit / Revoked"| Gate
```

---

## Key Features

- **Zero Interference with Saved Hotspot Config:** Never reads, modifies, or overwrites Android's saved hotspot SSID or passphrase.
- **Open Wi-Fi Captive Network (Root):** Broadcasts a passwordless Open Wi-Fi network with custom SSID and band (`Auto`, `2.4 GHz`, `5 GHz`).
- **Automatic Captive Portal Detection:** Handles Android/iOS/Windows/Linux probes (`/generate_204`, `/gen_204`, `/hotspot-detect.html`, `/connecttest.txt`, `/ncsi.txt`), serves RFC 8908 `application/captive+json` on `/capport`, intercepts DNS on `:5353`, and redirects HTTP port `80` to `:8080`.
- **Real Internet Sharing & Gating:** Forwards upstream traffic over Wi-Fi (`wlan0` concurrent STA+AP) or Mobile Data (`rmnet_data*`) only after portal login.
- **Per-User Bandwidth & Data Quotas:** Enforces Mbps rate limits and GB data caps (supports fractional caps down to `0.001 GB` / `1 MB`) with instant session revocation when exhausted.
- **Editable Welcome Page & Python Policy:** Live HTML welcome template editor (sanitized) and restricted `def authorize(user, session):` policy interpreter enforced identically on the portal server.
- **Live Device Monitoring & Controls:** Real-time connected device list, MAC/IP inspection, per-device Mbps sparklines, and one-tap **Revoke authentication** or **Disconnect device**.
- **Background Foreground Service:** Runs `PortalService` with wake and low-latency Wi-Fi locks so active sessions stay alive when the screen turns off.

---

## Installation & Quick Start

### 1. Download & Install APK

1. Open the [Latest GitHub Release](https://github.com/Byte-Craftsman-Alpha/PortalForge/releases/latest).
2. Download **`PortalForge-<version>-arm64-v8a.apk`** (recommended for modern 64-bit Android devices) or **`PortalForge-<version>-universal.apk`**.
3. Install the APK on your host Android phone.
4. Open **PortalForge** → **Users** → **Add user** and create at least one enabled guest account with a password, Mbps limit, and GB quota.

### 2. Rooted Host Setup (Open Captive Gateway)

1. Ensure your host device has **Magisk** (or compatible `su`) installed.
2. Open **Magisk → Superuser** and grant root access to **PortalForge** (`app.portalforge.console`).
   - *Tip for Android 15+: If Android blocks Magisk's background popup, temporarily set Magisk **Settings → Superuser → Automatic Response** to **Grant**, open **PortalForge → New session** once, then switch it back to **Prompt**.*
3. In PortalForge, tap **New session**, verify the **Root ready** badge, confirm **Open Gateway (Root)**, set your **Network SSID**, and tap **Start session**.
4. Guest devices can now join the Open Wi-Fi without a password and will receive the **"Sign in to Wi-Fi network"** prompt automatically.

### 3. Non-Rooted Host Setup (Local Hotspot + Proxy)

1. Tap **New session** → select **Local + Proxy (No Root)** → tap **Start session** and grant Nearby Wi-Fi / Location permission.
2. Share the **Wi-Fi QR code** (or temporary passphrase) displayed in **Session controls**.
3. On the guest device's Wi-Fi settings, set **HTTP Proxy** to the displayed host IP and port (`<gateway-ip>:8888`) — or use `http://<gateway-ip>:8080/proxy.pac`.
4. Open `http://<gateway-ip>:8080/` in the guest browser and sign in to unlock internet access through the proxy.

For detailed walkthroughs and troubleshooting, read the [User Guide](docs/USER_GUIDE.md).

---

## Building & Testing

### Prerequisites
- **Node.js 22+**
- **JDK 17**
- **Android SDK** (`compileSdk` 36, `build-tools` 36.0.0, `ndk` 27.1.12297006)

### Run Tests Locally

```bash
# Install dependencies
npm ci --legacy-peer-deps

# 1. JavaScript/TypeScript model & QR contract tests (13 tests)
npm test

# 2. TypeScript strict typecheck
npm run typecheck

# 3. Native Kotlin server & proxy integration tests (27 tests over real HTTP/Proxy sockets)
npx expo prebuild -p android --no-install
./android/gradlew -p tools/native-test verifyAll

# 4. Build release APK (arm64-v8a)
./android/gradlew -p android :app:assembleRelease -PreactNativeArchitectures=arm64-v8a
```

---

## Documentation

All documentation files are automatically published as static web pages via GitHub Pages at **[byte-craftsman-alpha.github.io/PortalForge](https://byte-craftsman-alpha.github.io/PortalForge/)**:

- **[User Guide](docs/USER_GUIDE.md)** — Complete setup, rooted/non-rooted walkthroughs, policy examples, and troubleshooting.
- **[Architecture](docs/ARCHITECTURE.md)** — Deep dive into `RootHelperMain`, Binder `startLocalOnlyHotspot`, `iptables`/`tc`, `GuestDnsServer`, `GuestProxyServer`, and `GuestServer`.
- **[Security](docs/SECURITY.md)** — PBKDF2-HMAC-SHA256 verification, HTML sanitization, restricted Python policy parser, and threat boundaries.
- **[Changelog](CHANGELOG.md)** — Release history and hardware verification notes.
- **[Contributing](CONTRIBUTING.md)** — Development setup, testing requirements, and pull request guidelines.

---

## Project Structure

```text
PortalForge/
├── App.tsx                             # Root app shell, navigation & live telemetry polling
├── app.json                            # Expo & Android permissions configuration
├── lib/
│   ├── bridge.ts                       # TypeScript native bridge (capabilities, start/stop, revoke/kick)
│   ├── context.tsx                     # App state context & route definitions
│   └── model.ts                        # Users, PBKDF2, restricted policy parser, QR string & formatters
├── components/
│   ├── Dialogs.tsx                     # Dual-mode session launcher, controls, user & device modals
│   ├── QrCode.tsx                      # Self-contained SVG QR code generator (ISO/IEC 18004)
│   ├── charts.tsx                      # Live throughput & access donut charts
│   └── ui.tsx                          # Design tokens & reusable UI primitives
├── screens/
│   ├── Overview.tsx                    # Network overview hero, metrics & live traffic
│   └── Workspace.tsx                   # Devices, Users, Portal HTML, Python Policy, Activity & Settings
├── modules/portal-hotspot/             # Local Expo Android native module
│   └── android/src/main/java/expo/modules/portalhotspot/
│       ├── PortalHotspotModule.kt      # Dual-mode orchestrator (Root Gateway & Local Proxy)
│       ├── RootGatewayController.kt    # Privileged helper supervisor & kernel counter sync
│       ├── RootHelperMain.kt           # Root daemon: Open SoftAP, DNS :5353, iptables NAT, tc HTB
│       ├── GuestServer.kt              # NanoHTTPD captive portal, /capport, probes & accounting
│       ├── GuestProxyServer.kt         # Authenticated HTTP/HTTPS proxy with token-bucket & quota
│       └── PortalService.kt            # Android foreground service with WakeLock & WifiLock
├── tests/                              # JS model tests & Kotlin GuestServer contract tests
├── tools/native-test/                  # Standalone JVM Gradle harness for GuestServer + GuestProxyServer
├── docs/                               # Architecture, User Guide, Security docs & screenshots
├── scripts/build_pages.py              # Markdown-to-static-site generator & link verifier
└── .github/workflows/                  # CI validation, APK release & GitHub Pages deployment
```

---

## Contributing

Contributions, bug reports, and feature suggestions are welcome! Please review [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request.

---

## Changelog

See [CHANGELOG.md](CHANGELOG.md) for the full release timeline and hardware verification log.

---

## License

Distributed under the **MIT License**. See [LICENSE](LICENSE) for details.

---

## Owner & Maintainer

<div align="center">
  <a href="https://github.com/Byte-Craftsman-Alpha">
    <img src="https://avatars.githubusercontent.com/u/87667895?v=4" alt="Aditya Chaudhari" width="96" height="96" style="border-radius: 50%;" />
  </a>
  <h3>Aditya Chaudhari</h3>
  <p>
    <strong>Owner &amp; Lead Maintainer</strong> · <a href="https://github.com/Byte-Craftsman-Alpha">@Byte-Craftsman-Alpha</a>
  </p>
  <p>
    <sub>Crafted &amp; Maintained by <b><a href="https://github.com/Byte-Craftsman-Alpha">Byte-Craftsman-Alpha (Aditya Chaudhari)</a></b> • PortalForge Android Captive Network</sub>
  </p>
</div>
