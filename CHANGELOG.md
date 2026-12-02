# Changelog

[← Back to README](README.md)

## v1.0.1 — Multi-Device Quota Revocation & Device Recognition

### Bug Fixes
- **Shared Username Quota Revocation Across All Connected Devices:**
  - Fixed `GuestServer.recordExternalTraffic`, `authorizeClient`, `handlePage`, `update`, and `finalize` so exceeding a username's shared data cap (or pausing/removing an account) invokes `onClientRevoked` for **every** IP logged in under that username rather than only the single IP whose packet crossed the threshold.
  - Added kernel firewall reconciliation inside `RootGatewayController.handleTrafficEvent` against `GuestServer.isIpAuthorized` so `PF_FWD`, `PF_NAT_PRE`, and `tc` rules cannot drift out of sync for secondary devices.
  - Synchronized firewall and counter updates with `fwLock` / `ConcurrentHashMap` in `RootHelperMain`, added TCP port 80 fast-reset on revocation, and cleaned `conntrack` state when revoking an IP.
- **Accurate Android vs. Linux Device Identification:**
  - Fixed AOSP `NetworkMonitor` `/generate_204` connectivity probes (which send `X11; Linux x86_64`) from permanently locking Android phones as `"Linux device"`.
  - Added confidence-scored device classification (`classifySignal`) prioritizing `Android` over `Linux`, extracting hardware device models (while ignoring Chromium's frozen `"K"` placeholder), requesting HTTP Client-Hints (`Accept-CH: Sec-CH-UA-Platform, Sec-CH-UA-Model, Sec-CH-UA-Mobile`), and collecting backup telemetry from the captive portal (`POST /client-info` + login form hidden fields + proxy headers).
- **Tests:** Expanded `GuestServerExtraTest` (`20/20` checks) covering multi-device shared-username revocation and captive-probe vs. portal User-Agent/Client-Hints device recognition.

## v1.0.0 — Dual-Mode Captive Portal Release

### Highlights
- **Dual-Mode Hotspot Engine:**
  - **Open Captive Gateway (Root):** Launches an unencrypted Open Wi-Fi AP (`SECURITY_TYPE_OPEN`) without touching Android's saved hotspot settings, with captive DNS (`:5353`), HTTP port `80` → `:8080` redirection, RFC 8908 `/capport` API, automatic Android `"Sign in to Wi-Fi network"` notifications, `MASQUERADE` NAT internet sharing, `tc` HTB/ingress bandwidth shaping, and real-time kernel `iptables` data caps.
  - **Local Hotspot + Proxy (No Root):** Works on non-rooted Android devices via `WifiManager.startLocalOnlyHotspot()`, displays a scannable **Wi-Fi QR code**, and runs `GuestProxyServer` (`:8888`) bound to the host's active upstream network with per-user Mbps token-bucket throttling and exact byte quotas.
- **Removed Sandbox Mode:** Replaced simulated clients and demo passwords with live dual-mode hardware management, live traffic sparklines, and real device **Revoke** / **Disconnect** actions.
- **Background Reliability:** Added `PortalService` foreground service with `PARTIAL_WAKE_LOCK` and `WifiLock`.
- **Unit & Hardware Verification:**
  - `13/13` JS model/policy/QR tests (`npm test`) and clean TypeScript typecheck (`tsc --noEmit`).
  - `27/27` JVM integration tests (`guestTest` + `guestExtraTest`) covering auth, policies, captive probes, `/capport`, proxy rate limits, and quota cutoff.
  - End-to-end physical hardware testing across **Redmi Note 8** (Android 15 host) and **Samsung Galaxy A21s** (client) in both Rooted Open Gateway and Non-Rooted Proxy modes.
