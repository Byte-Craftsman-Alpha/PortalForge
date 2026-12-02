# User Guide

[← Back to README](../README.md)

## Table of Contents

- [Choosing a Mode](#choosing-a-mode)
- [Creating Guest Accounts](#creating-guest-accounts)
- [Using Open Captive Gateway (Root)](#using-open-captive-gateway-root)
- [Using Local Hotspot + Proxy (No Root)](#using-local-hotspot--proxy-no-root)
- [Customizing the Captive Portal & Policy](#customizing-the-captive-portal--policy)
- [Managing Connected Devices](#managing-connected-devices)
- [Troubleshooting](#troubleshooting)

---

## Choosing a Mode

PortalForge automatically checks for root (`su`) when you open **New session**:

- **Root ready → Open Gateway (Root):** Best experience. Creates an Open (passwordless) Wi-Fi network, triggers Android's automatic **"Sign in to Wi-Fi network"** notification, forwards full internet via NAT for authorized clients, and enforces `tc` bandwidth limits and `iptables` whole-device data caps.
- **Non-rooted → Local + Proxy (No Root):** Works on any stock non-rooted Android phone. Starts an isolated local hotspot with a scannable Wi-Fi QR code and an authenticated HTTP/HTTPS proxy (`:8888`) with real rate limits and data caps.

---

## Creating Guest Accounts

1. Open the **Users** tab and tap **Add user**.
2. Fill in:
   - **Display name:** Friendly name shown in the console.
   - **Username:** `2–32` characters (`a-z`, `A-Z`, `0-9`, `.`, `_`, `-`).
   - **Password:** Minimum `8` characters (stored locally as a salted PBKDF2-HMAC-SHA256 verifier).
   - **Bandwidth limit (Mbps):** Maximum speed per user (shared across devices signed in with that account; supports decimals such as `0.5` or `1`).
   - **Data quota (GB):** Total session transfer cap before access is revoked automatically (supports small test caps such as `0.002` GB ≈ `2 MB`).
   - **Account enabled:** Toggle off at any time to pause an account immediately.

---

## Using Open Captive Gateway (Root)

1. Make sure **PortalForge** is granted root in **Magisk → Superuser**.
2. Keep mobile data or Wi-Fi connected on the host phone for upstream internet.
3. On **Overview**, tap **New session**:
   - Enter your desired **Network SSID** (e.g., `PortalForge Wi-Fi`).
   - Keep **Open Gateway (Root)** selected and pick your **Wi-Fi band** (`Auto`, `2.4 GHz`, or `5 GHz`).
   - Tap **Start session**.
4. **On any guest device:**
   - Join the Open Wi-Fi network (no Wi-Fi password required).
   - Android/iOS/Windows automatically detects the captive portal and shows **"Sign in to Wi-Fi network"**.
   - Tap the notification, enter a PortalForge username and password, and tap **Sign in**.
   - Internet access activates immediately at the configured Mbps speed limit and stops automatically if the user hits their data quota or is revoked.

> [!TIP]
> Stopping the session removes all `PF_FWD` / `PF_NAT_*` / `tc` / `ip rule` entries and shuts down the temporary SoftAP without altering your phone's saved Android Hotspot SSID or password.

---

## Using Local Hotspot + Proxy (No Root)

1. On **Overview**, tap **New session** → select **Local + Proxy (No Root)** → tap **Start session**.
2. Grant the requested **Nearby Wi-Fi** (or **Location** on older Android) and **Notifications** permissions.
3. **Session controls** displays:
   - Temporary **SSID** and **Passphrase**
   - A **Scan to Join Wi-Fi** QR code
   - **Portal address** (e.g., `http://192.168.161.91:8080/`)
   - **HTTP Proxy** (e.g., `192.168.161.91:8888`)
4. **On the guest device:**
   - Scan the QR code (or join with the passphrase).
   - In the guest device's Wi-Fi network settings, set **Proxy → Manual** with the displayed **Hostname** and **Port (`8888`)** (or **Proxy Auto-Config** `http://<gateway-ip>:8080/proxy.pac`).
   - Open `http://<gateway-ip>:8080/` in a browser and sign in.

---

## Customizing the Captive Portal & Policy

- **Portal editor (`welcome.html`):** Customize headings (`<h1>`–`<h3>`), paragraphs (`<p>`), lists (`<ul>`, `<li>`), and inline formatting (`<b>`, `<strong>`, `<em>`). Scripts, iframes, and custom forms are stripped automatically, and PortalForge injects the secure sign-in form.
- **Authentication (`authorize.py`):** Define a restricted single-expression policy using `and`:

```python
def authorize(user, session):
    return user.enabled and user.within_quota and user.bandwidth_mbps <= 25
```

Supported conditions: `user.enabled`, `user.within_quota`, `session.active`, `True`, `False`, `user.username == "..."`, `user.username != "..."`, and `user.bandwidth_mbps < | <= | > | >= <number>`.

---

## Managing Connected Devices

Open **Devices** (or tap any row on **Overview**) to inspect a client's IP, MAC address (in Root Gateway mode), authenticated username, live download/upload Mbps, and total transfer.

- **Revoke authentication:** Immediately removes the client's internet access and returns them to the captive login gate.
- **Disconnect device:** Revokes access, drops active proxy sockets / neighbor entries, and removes the client from the active session list.

---

## Troubleshooting

- **Open Gateway shows "Non-rooted" on a Magisk device:** Android 15 can block Magisk's background Superuser prompt. Open **Magisk → Superuser**, enable **PortalForge** (or temporarily set **Automatic Response → Grant** while opening **New session** once).
- **Client stays on mobile data instead of captive Wi-Fi:** Some phones fall back to cellular data if a Wi-Fi network shows no internet before sign-in; tap the **"Sign in to Wi-Fi network"** notification or open `http://<gateway-ip>:8080/` directly.
- **Client already has Private DNS enabled (Strict mode):** Android's `NetworkMonitor` falls back to HTTP probe when port `853` receives `TCP RST`, which PortalForge sends automatically in Root Gateway mode.
