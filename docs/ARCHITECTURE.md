# System Architecture

[← Back to README](../README.md)

## Table of Contents

- [High-Level Overview](#high-level-overview)
- [React Native & Native Bridge](#react-native--native-bridge)
- [Rooted Open Captive Gateway](#rooted-open-captive-gateway)
- [Non-Rooted Local Hotspot + Proxy](#non-rooted-local-hotspot--proxy)
- [HTTP Captive Portal Server](#http-captive-portal-server)
- [Foreground Service Lifecycle](#foreground-service-lifecycle)

---

## High-Level Overview

PortalForge consists of an Expo / React Native management console (`App.tsx`, `screens/`, `components/`, `lib/`) coupled via an Expo native module (`modules/portal-hotspot`) to Kotlin networking services running directly on Android.

```mermaid
flowchart TB
  UI["React Native Console (App.tsx / Dialogs / Overview / Workspace)"]
  Bridge["lib/bridge.ts <-> PortalHotspotModule.kt"]
  Service["PortalService (ForegroundService + WakeLock + WifiLock)"]
  HTTP["GuestServer (:8080 NanoHTTPD) - Auth, Probes, /capport, Policy"]
  RootCtrl["RootGatewayController <-> RootHelperMain (su app_process)"]
  Proxy["GuestProxyServer (:8888) - HTTP/CONNECT + Token Bucket"]

  UI --> Bridge
  Bridge --> Service
  Bridge --> HTTP
  Bridge --> RootCtrl
  Bridge --> Proxy
```

---

## React Native & Native Bridge

- **`lib/model.ts`:** Stores workspace configuration, user accounts (salted PBKDF2-HMAC-SHA256 hashes), restricted Python policy parser (`policyParts`), HTML sanitizer (`safeHtml`), and Wi-Fi QR formatter (`wifiQrString`).
- **`lib/bridge.ts`:** Exposes `capabilities()`, `start()`, `stop()`, `isActive()`, `details()`, `snapshot()`, `configure()`, `revokeDevice()`, and `kickDevice()` over `requireOptionalNativeModule("PortalHotspot")`.
- **`App.tsx`:** Polls `bridge.snapshot()` every `3` seconds while a session is active, converting native byte totals into MB and appending real-time download/upload samples to the charts.

---

## Rooted Open Captive Gateway

Implemented across [`RootGatewayController.kt`](../modules/portal-hotspot/android/src/main/java/expo/modules/portalhotspot/RootGatewayController.kt) and [`RootHelperMain.kt`](../modules/portal-hotspot/android/src/main/java/expo/modules/portalhotspot/RootHelperMain.kt):

1. **Privileged Daemon Launch:** `RootGatewayController` runs `su -c "exec /system/bin/env CLASSPATH='<apkPath>' /system/bin/app_process /system/bin expo.modules.portalhotspot.RootHelperMain ..."` and exchanges JSON-line events/commands over `stdin`/`stdout`.
2. **Open SoftAP Creation:** `RootHelperMain` uses reflection against `IWifiManager.startLocalOnlyHotspot` with a `SoftApConfiguration` (`SECURITY_TYPE_OPEN = 0`, requested SSID and band) and holds the `ILocalOnlyHotspotCallback` Binder alive for the session. Because it uses the local-only hotspot path, Android's saved `WifiConfigStoreSoftAp.xml` is never altered.
3. **Captive DNS Server (`UDP 5353`):**
   - `PF_NAT_PRE` redirects all DNS (`UDP/TCP 53`) arriving on the AP interface (`wlan1` / `ap0`) to port `5353`.
   - Unauthenticated clients receive the gateway IP (`TTL = 0`) for `A` queries and empty `NOERROR` responses for `AAAA`/`HTTPS` queries.
   - Authenticated clients have their DNS packets forwarded directly to upstream DNS (`8.8.8.8`).
4. **HTTP Redirect & Fast-Fail Captive Firewall (`PF_NAT_PRE` & `PF_FWD`):**
   - Unauthenticated clients have TCP port `80` redirected to `GuestServer` (`:8080`), while TCP `443`/`853` and UDP `443` receive immediate `REJECT` (`tcp-reset` / `icmp-port-unreachable`) so Android `NetworkMonitor` avoids stalls and immediately triggers the captive portal notification.
   - Authenticated client IPs are inserted into `PF_NAT_PRE` (`RETURN` before port 80 redirect) and `PF_FWD` (`ACCEPT` upload `-i <ap_iface> -s <ip>` and `ACCEPT` established download `-o <ap_iface> -d <ip>`).
5. **Policy Routing & NAT (`PF_NAT_POST`):**
   - Detects the active upstream interface and routing table via `ip route get 8.8.8.8`, adds `ip rule add iif <ap_iface> lookup <upstream_table> pref 11500`, enables `net.ipv4.ip_forward=1`, and applies `MASQUERADE` on outbound packets.
6. **Bandwidth Shaping (`tc`) & Byte Accounting:**
   - Configures an `htb` root qdisc (`1:`) on `<ap_iface>` with per-client `1:<slot>` classes (`rate <mbps> ceil <mbps>`) matched by `u32` destination IP filters, plus `ingress` policing on source IP for uploads.
   - Polls `iptables -L PF_FWD -v -n -x` and `/proc/net/arp` every second, streaming deltas to `GuestServer.recordExternalTraffic()`. When any user's ledger reaches `quotaGB * GB`, `RootHelperMain` immediately removes the client's `PF_FWD`/`PF_NAT_PRE`/`tc` rules.

---

## Non-Rooted Local Hotspot + Proxy

Implemented in [`PortalHotspotModule.kt`](../modules/portal-hotspot/android/src/main/java/expo/modules/portalhotspot/PortalHotspotModule.kt) and [`GuestProxyServer.kt`](../modules/portal-hotspot/android/src/main/java/expo/modules/portalhotspot/GuestProxyServer.kt):

1. Starts `WifiManager.startLocalOnlyHotspot()` on the main Looper and polls `ipv4Interfaces()` up to `25 × 150 ms` to identify the newly assigned AP interface IPv4 address (failing closed if ambiguous).
2. Starts `GuestServer` on `:8080` and `GuestProxyServer` on `:8888`, binding outbound proxy sockets to the host's active upstream `ConnectivityManager` `Network.socketFactory`.
3. Enforces portal authentication (`302` redirect on HTTP, `403` on `CONNECT` when unauthenticated), per-username shared `TokenBucket` rate limiting, and real-time bidirectional byte counting with immediate socket closure on quota exhaustion or revocation.

---

## HTTP Captive Portal Server

[`GuestServer.kt`](../modules/portal-hotspot/android/src/main/java/expo/modules/portalhotspot/GuestServer.kt) is pure JVM Kotlin + NanoHTTPD + `org.json` (zero `android.*` imports), enabling identical execution in Android and the JVM test suite (`tools/native-test`):

- `GET /`, `POST /login`, `POST /logout`
- `GET /capport`, `GET /capport-api` (RFC 8908 `application/captive+json`)
- `GET /proxy.pac` (PAC script for Proxy mode)
- Captive portal probe paths (`/generate_204`, `/gen_204`, `/hotspot-detect.html`, `/connecttest.txt`, `/ncsi.txt`, etc.) + foreign `Host` redirects when unauthenticated.

---

## Foreground Service Lifecycle

[`PortalService.kt`](../modules/portal-hotspot/android/src/main/java/expo/modules/portalhotspot/PortalService.kt) runs with `foregroundServiceType="dataSync"`, holding a `PARTIAL_WAKE_LOCK` and `WIFI_MODE_FULL_LOW_LATENCY` lock, and displays an ongoing status notification with a **Stop** action.
