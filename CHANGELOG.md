# Changelog

[← Back to README](README.md)

## v1.0.4 — Root Captive DNS Port Conflict & Hotspot Mode Recovery

### Bug Fixes
- **Fixed `mdnsd` UDP Port `5353` Conflict (`EADDRINUSE`):** `RootHelperMain` previously hardcoded UDP `5353` for captive DNS redirection, colliding whenever Android's `mdnsd` daemon was running (`BindException: EADDRINUSE`) and causing an uncaught exit (`"Root gateway terminated unexpectedly"`). Replaced the fixed port with a dynamic non-mDNS bind (`15353`, fallback `25353` / `35353` / kernel ephemeral port `0`) and redirected `:53` via `PF_NAT_PRE` to the bound port.
- **Automatic Conflicting Hotspot Recovery (`code 3` / `ERROR_INCOMPATIBLE_MODE`):** When `startLocalOnlyHotspot` fails with `code 3` because a system SoftAp or stale local-only hotspot is active, `RootHelperMain` now stops the conflicting SoftAp (`stopLocalOnlyHotspot` + `cmd wifi stop-softap`) without touching saved hotspot credentials and retries once, plus provides clear error messages for all Android `LocalOnlyHotspot` failure codes (`1`, `3`, `4`).
- **Accurate Root Helper Diagnostics:** Caught all startup exceptions inside `RootHelperMain.main()` so errors clean up the temporary AP and emit `ERROR` messages, and captured `stderr` in `RootGatewayController` rather than misreporting root initialization failures as missing Magisk access.

## v1.0.3 — UI Polish: Card Text Wrapping & Flush Table Corners

### UI & Layout Fixes
- **Flush Table Containers & Bottom Corner Radius:** Fixed empty-state table containers (`ListEmptyComponent`) and final row borders across **Overview** and **Connected devices** so headers and rows/empty states share continuous `13px` bottom corners without a pinched middle notch.
- **Prevented Horizontal Text Overflow into Card Padding:** Added flex-shrinking constraints (`flex: 1` / `flexShrink: 1`) on card headings and key-value rows across **Authentication** (`Quick rule snippets & custom denial message`, `Local records directory`), **Portal editor** (`Custom captive portal fields`, `Template guide`), **Overview** (`Network traffic`, `Access overview`, `Connected devices`), **Settings** (`Network environment`), and **Device details**.

## v1.0.2 — Quota Controls, Instant Native User Saves, Custom Validation Rules & Fluid UI

### New Features
- **Per-User Data Cap Controls (`Reset` & `+N MB`):**
  - Added quick `+50 MB` and `Reset` usage actions directly on user cards in **Users**, plus `+10 MB`, `+50 MB`, `+100 MB`, `+500 MB`, `+1 GB`, custom `+N MB` top-ups, and **Reset usage (0 MB)** inside the Create/Edit User modal.
  - Added native `PortalHotspotModule.resetUserUsage(username)` / `GuestServer.resetUserUsage(username)` so resetting an active user clears their native byte ledger and unlocks over-quota logins immediately without restarting the hotspot.
- **Custom Captive Portal Fields & Validation Logic Editor:**
  - Added **Custom captive portal fields** in **Portal** (`PortalField`: text/number, required/optional, e.g., `roll_no`) rendered safely inside the captive login form and recorded onto connected device sessions.
  - Extended the **Authentication** policy DSL (`authorize.py` & `GuestServer`) and added per-user `user.meta` key/value attributes + optional per-user `customRule` expressions supporting `form.<field> ==/!=/~=/matches "..."`, `form.<field> == user.meta.<key>`, `form.<field> in db.<col>`, and `db.match("<col>", user)`, plus custom denial messages.
  - Added an offline **Local records directory (CSV database)** and optional upstream **External HTTP webhook verification** (`POST` JSON `{ username, ip, fields }` with optional `X-PortalForge-Secret` header and fail-open toggle).

### Performance, Fluidity & Bug Fixes
- **Instant User Save (`<5 ms` PBKDF2-HMAC-SHA256):** Moved 60,000-iteration PBKDF2 hashing off the JavaScript UI thread to a native Kotlin background thread (`PortalHotspotModule.hashPassword`) and skipped redundant `allowClient()` firewall rewrites in `configure()`.
- **Fluid 60/120fps Transitions:** Eliminated the 1-second root context ticker re-rendering the entire tree (isolated ticking to `<UptimeText>`), memoized overview cards and rows (`DeviceRow`, `Metrics`, `Hero`, `Charts`), replaced single-frame modal pops with Reanimated transitions + `AnimatedPressable` controls, and paused background polling when no hotspot session is active.
- **Resilient Root Upstream NAT Self-Healing:** Updated `RootHelperMain` to fall back across all kernel routing tables for active non-AP default routes and auto-refresh `PF_NAT_POST` / `ip rule` when the upstream Wi-Fi or cellular interface connects or changes after hotspot startup.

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
