import { pbkdf2 } from "@noble/hashes/pbkdf2";
import { sha256 } from "@noble/hashes/sha256";
import { bytesToHex } from "@noble/hashes/utils";

export type HotspotEngine = "gateway" | "proxy";

export type Account = {
  id: string;
  name: string;
  display: string;
  salt: string;
  hash: string;
  bandwidth: number;
  quota: number;
  enabled: boolean;
  customPassword: boolean;
};

export type Device = {
  id: string;
  name: string;
  ip: string;
  mac?: string;
  kind: string;
  user: string | null;
  down: number;
  up: number;
  used: number;
  history: number[];
  connected: boolean;
};

export type Entry = {
  id: string;
  title: string;
  detail: string;
  kind: "session" | "access" | "config";
  at: number;
};

export type Sample = { d: number; u: number; t: number };

export type NativeInfo = {
  ssid: string;
  password: string;
  url: string;
  engine: HotspotEngine;
  security: "open" | "wpa2";
  gatewayIp?: string;
  proxyHost?: string;
  proxyPort?: number;
  upstream?: string;
};

export type Model = {
  usageMB?: Record<string, number>;
  version: number;
  name: string;
  active: boolean;
  since: number;
  mode: HotspotEngine;
  band: string;
  theme: "dark" | "light" | "system";
  users: Account[];
  devices: Device[];
  logs: Entry[];
  samples: Sample[];
  html: string;
  python: string;
  nativeInfo?: NativeInfo;
};

export const DEFAULT_HTML = `<section class="welcome">\n  <p class="eyebrow">GUEST NETWORK</p>\n  <h1>Welcome to PortalForge</h1>\n  <p>Sign in with your guest account to unlock internet access.</p>\n</section>`;
export const DEFAULT_PY = `# PortalForge access policy\n# Passwords are always verified before this rule.\ndef authorize(user, session):\n    return user.enabled and user.within_quota`;

export const hashPassword = (password: string, salt: string) =>
  bytesToHex(pbkdf2(sha256, password, salt, { c: 60000, dkLen: 32 }));

export function newId() {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
}

export function log(
  s: Model,
  title: string,
  detail: string,
  kind: Entry["kind"] = "config",
): Model {
  return {
    ...s,
    logs: [
      { id: newId(), title, detail, kind, at: Date.now() },
      ...s.logs,
    ].slice(0, 200),
  };
}

export function policyParts(code: string): string[] {
  const lines = code
    .split("\n")
    .map((v) => v.split("#")[0].trim())
    .filter(Boolean);
  if (
    lines.length !== 2 ||
    lines[0] !== "def authorize(user, session):" ||
    !lines[1].startsWith("return ")
  )
    throw Error("Use def authorize(user, session): with one return statement.");
  const parts = lines[1].slice(7).split(/\s+and\s+/);
  if (
    parts.some(
      (p) =>
        ![
          "user.enabled",
          "user.within_quota",
          "session.active",
          "True",
          "False",
        ].includes(p) &&
        !/^user\.username (==|!=) ["'][a-zA-Z0-9_.-]{2,32}["']$/.test(p) &&
        !/^user\.bandwidth_mbps (<=|>=|<|>) \d+(\.\d+)?$/.test(p),
    )
  )
    throw Error(
      "Use documented user conditions, username comparisons, or bandwidth comparisons joined with and.",
    );
  return parts;
}

export function usage(s: Model, name: string) {
  const id = s.users.find((a) => a.name === name)?.id;
  return (
    (id ? s.usageMB?.[id] : undefined) ??
    s.devices.filter((d) => d.user === name).reduce((a, d) => a + d.used, 0)
  );
}

export function permits(code: string, u: Account) {
  return policyParts(code).every((part) => {
    if (part === "False") return false;
    if (part.startsWith("user.username ")) {
      const [, op, v] = part.split(" ");
      return op === "=="
        ? u.name === v.slice(1, -1)
        : u.name !== v.slice(1, -1);
    }
    if (part.startsWith("user.bandwidth_mbps ")) {
      const [, op, v] = part.split(" "),
        n = Number(v);
      return op === "<"
        ? u.bandwidth < n
        : op === ">"
          ? u.bandwidth > n
          : op === "<="
            ? u.bandwidth <= n
            : u.bandwidth >= n;
    }
    return true;
  });
}

export function canLogin(s: Model, name: string, password: string): Account {
  const u = s.users.find((a) => a.name === name.trim());
  if (!s.active) throw Error("Start a session before signing in.");
  if (!u || hashPassword(password, u.salt) !== u.hash)
    throw Error("The username or password is incorrect.");
  if (!u.enabled) throw Error("This account is paused.");
  if (usage(s, u.name) >= u.quota * 1024)
    throw Error("This account has reached its data quota.");
  if (!permits(s.python, u))
    throw Error("Access denied by the saved authentication policy.");
  return u;
}

export function initial(): Model {
  return {
    usageMB: {},
    version: 4,
    name: "PortalForge Wi-Fi",
    active: false,
    since: Date.now(),
    mode: "gateway",
    band: "Auto",
    theme: "dark",
    users: [],
    devices: [],
    logs: [],
    samples: [],
    html: DEFAULT_HTML,
    python: DEFAULT_PY,
  };
}

export const bytes = (mb: number) => {
  if (mb >= 1024) return `${(mb / 1024).toFixed(2)} GB`;
  if (mb > 0 && mb < 0.1) return `${Math.max(1, Math.round(mb * 1024))} KB`;
  return `${mb.toFixed(1)} MB`;
};

export const duration = (ms: number) => {
  const sec = Math.max(0, Math.floor(ms / 1000));
  return [Math.floor(sec / 3600), Math.floor(sec / 60) % 60, sec % 60]
    .map((a) => String(a).padStart(2, "0"))
    .join(":");
};

export function safeHtml(html: string) {
  const allowed = new Set([
    "h1",
    "h2",
    "h3",
    "p",
    "b",
    "strong",
    "em",
    "section",
    "div",
    "br",
    "span",
    "small",
    "hr",
    "ul",
    "li",
  ]);
  const content = html.replace(
    /<(script|style|iframe|object|embed|form|button|svg|math)\b[^>]*>[\s\S]*?<\/\1\s*>/gi,
    "",
  );
  return (content.match(/<\/?[a-zA-Z][^>]*>|[^<]+|</g) || [])
    .map((token) => {
      const tag = token.match(/^<(\/?)([a-zA-Z][\w-]*)\b[^>]*>$/);
      if (tag)
        return allowed.has(tag[2].toLowerCase())
          ? `<${tag[1]}${tag[2].toLowerCase()}>`
          : "";
      return token
        .replace(
          /&(?!(?:amp|lt|gt|quot|apos|nbsp|#\d+|#x[\da-f]+);)/gi,
          "&amp;",
        )
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;");
    })
    .join("");
}

export function formError(
  name: string,
  pwd: string,
  bw: string,
  quota: string,
  editing: boolean,
) {
  if (!/^[a-zA-Z0-9_.-]{2,32}$/.test(name.trim()))
    return "Use a username of 2–32 letters, numbers, dots, dashes, or underscores.";
  if ((!editing || pwd.length > 0) && (pwd.length < 8 || pwd.length > 256))
    return "Use a password between 8 and 256 characters.";
  if (!Number.isFinite(+bw) || +bw < 0.001 || +bw > 10000)
    return "Bandwidth must be between 0.001 and 10,000 Mbps.";
  if (!Number.isFinite(+quota) || +quota < 0.001 || +quota > 100000)
    return "Enter a data quota between 0.001 and 100,000 GB.";
  return "";
}

export function wifiQrString(ssid: string, password: string, security: "open" | "wpa2") {
  const esc = (v: string) => v.replace(/([\\;,:"])/g, "\\$1");
  return security === "open"
    ? `WIFI:T:nopass;S:${esc(ssid)};;`
    : `WIFI:T:WPA;S:${esc(ssid)};P:${esc(password)};;`;
}
