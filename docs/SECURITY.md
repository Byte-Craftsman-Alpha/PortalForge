# Security & Privacy Model

[← Back to README](../README.md)

## Credential Storage & Verification

- Guest passwords are never stored in plaintext.
- Both TypeScript (`@noble/hashes/pbkdf2`) and Kotlin (`PBKDF2WithHmacSHA256`) use **60,000 iterations** with a random **16-byte per-user salt** and **256-bit derived key**, compared in constant time (`MessageDigest.isEqual`).
- Unknown usernames trigger a dummy PBKDF2 computation to equalize response timing.
- Session tokens are generated via `SecureRandom` (`24` bytes) and sent with `HttpOnly; SameSite=Lax` cookies, alongside IP authorization bindings tracked in memory for the current session.

## Policy & HTML Sanitization

- **HTML Portal Content:** `safeHtml()` strips `<script>`, `<style>`, `<iframe>`, `<object>`, `<embed>`, `<form>`, `<button>`, `<svg>`, `<math>`, attributes, and remote resources, retaining only safe structural/text tags (`h1`–`h3`, `p`, `b`, `strong`, `em`, `section`, `div`, `br`, `span`, `small`, `hr`, `ul`, `li`). The login `<form>` is injected strictly by `GuestServer`.
- **Python Policy Subset:** `policyParts()` (TypeScript) and `GuestServer.parseRules()` (Kotlin) accept **only** `def authorize(user, session):` with a single `return` expression joined by `and` over the documented predicates. Arbitrary Python code is never executed; invalid rules fail closed.

## Network Isolation & Fail-Closed Design

- **Saved System Hotspot Untouched:** PortalForge never modifies `WifiConfigStoreSoftAp.xml` or saved Android tethering credentials.
- **Fail-Closed Interface Identification:** If the isolated hotspot interface cannot be identified unambiguously during startup, the session aborts and closes the reservation rather than binding captive or proxy controls onto another network interface.
- **Mandatory Account Checks:** Password verification, account enablement (`user.enabled`), and data quota enforcement (`user.within_quota`) cannot be bypassed by policy rules.
- **No Remote Telemetry:** All accounts, configurations, and activity logs stay in local device storage (`AsyncStorage`).

## Signing Key Hygiene

- Release keystores (`*.jks`, `*.keystore`) and private keys (`*.p12`, `*.key`, `*.pem`) are excluded via `.gitignore`.
- Automated GitHub Releases sign APKs using encrypted GitHub Actions Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).
