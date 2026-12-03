import { pbkdf2 } from "@noble/hashes/pbkdf2";
import { sha256 } from "@noble/hashes/sha256";
import { bytesToHex } from "@noble/hashes/utils";

export type HotspotEngine = "gateway" | "proxy";

export type PortalField = {
  id: string;
  key: string;
  label: string;
  placeholder: string;
  type: "text" | "number";
  required: boolean;
};

export type DirectoryRow = {
  id: string;
  values: Record<string, string>;
};

export type WebhookConfig = {
  enabled: boolean;
  url: string;
  secret: string;
  timeoutMs: number;
  failOpen: boolean;
};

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
  meta?: Record<string, string>;
  customRule?: string;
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
  fields?: Record<string, string>;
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
  portalFields?: PortalField[];
  directory?: DirectoryRow[];
  denialMessage?: string;
  webhook?: WebhookConfig;
  nativeInfo?: NativeInfo;
};

export const DEFAULT_WEBHOOK: WebhookConfig = {
  enabled: false,
  url: "",
  secret: "",
  timeoutMs: 3000,
  failOpen: false,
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

const VALID_FIELD_KEY = /^[a-zA-Z][a-zA-Z0-9_]{1,31}$/;
const SIMPLE_IDENT = "[a-zA-Z][a-zA-Z0-9_]{1,31}";
const QUOTED_VAL = `(?:\\"[^\\"]{0,128}\\"|'[^']{0,128}')`;

export function validateConditionPart(p: string): boolean {
  if (
    [
      "user.enabled",
      "user.within_quota",
      "session.active",
      "True",
      "False",
    ].includes(p)
  ) {
    return true;
  }
  if (/^user\.username (==|!=) ["'][a-zA-Z0-9_.-]{2,32}["']$/.test(p)) {
    return true;
  }
  if (/^user\.bandwidth_mbps (<=|>=|<|>) \d+(\.\d+)?$/.test(p)) {
    return true;
  }
  if (new RegExp(`^form\\.${SIMPLE_IDENT} (==|!=|~=) ${QUOTED_VAL}$`).test(p)) {
    return true;
  }
  if (new RegExp(`^form\\.${SIMPLE_IDENT} matches ${QUOTED_VAL}$`).test(p)) {
    const rawPattern = p.split(" matches ")[1].slice(1, -1);
    try {
      new RegExp(rawPattern);
      return true;
    } catch {
      return false;
    }
  }
  if (
    new RegExp(
      `^form\\.${SIMPLE_IDENT} (==|!=|~=) user\\.meta\\.${SIMPLE_IDENT}$`,
    ).test(p)
  ) {
    return true;
  }
  if (
    new RegExp(`^form\\.${SIMPLE_IDENT} (?:not )?in db\\.${SIMPLE_IDENT}$`).test(
      p,
    )
  ) {
    return true;
  }
  if (
    new RegExp(`^db\\.match\\(["']${SIMPLE_IDENT}["'](?:,\\s*user)?\\)$`).test(
      p,
    )
  ) {
    return true;
  }
  return false;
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
  const parts = lines[1]
    .slice(7)
    .split(/\s+and\s+/)
    .map((p) => p.trim())
    .filter(Boolean);
  if (!parts.length || parts.some((p) => !validateConditionPart(p)))
    throw Error(
      "Use documented user, form.<field>, user.meta.<key>, or db.* conditions joined with and.",
    );
  return parts;
}

export function parseCustomRuleParts(rule?: string): string[] {
  const cleaned = (rule || "")
    .split("\n")
    .map((v) => v.split("#")[0].trim())
    .filter(Boolean)
    .join(" and ");
  if (!cleaned) return [];
  const raw = cleaned.startsWith("return ") ? cleaned.slice(7).trim() : cleaned;
  const parts = raw
    .split(/\s+and\s+/)
    .map((p) => p.trim())
    .filter(Boolean);
  if (parts.some((p) => !validateConditionPart(p))) {
    throw Error(
      "Invalid per-user rule condition. Use form.<field>, user.meta.<key>, or db.* checks joined with and.",
    );
  }
  return parts;
}

export function parseCsvDirectory(csvText: string): DirectoryRow[] {
  const lines = csvText
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean);
  if (lines.length < 2) return [];
  const headers = lines[0]
    .split(",")
    .map((h) => h.trim().toLowerCase())
    .filter((h) => VALID_FIELD_KEY.test(h));
  if (!headers.length) return [];
  return lines.slice(1).map((line, idx) => {
    const cols = line.split(",").map((c) => c.trim());
    const values: Record<string, string> = {};
    headers.forEach((h, i) => {
      if (cols[i] !== undefined) values[h] = cols[i];
    });
    return { id: `dir-${idx}-${values[headers[0]] || "row"}`, values };
  });
}

export function directoryToCsv(rows: DirectoryRow[] = []): string {
  if (!rows.length) return "roll_no,username,department\n";
  const cols: string[] = [];
  rows.forEach((r) =>
    Object.keys(r.values).forEach((k) => {
      if (!cols.includes(k)) cols.push(k);
    }),
  );
  const body = rows.map((r) => cols.map((c) => r.values[c] ?? "").join(","));
  return [cols.join(","), ...body].join("\n");
}

export function addQuotaMB(currentQuotaGB: number, addMB: number): number {
  const base = Number.isFinite(currentQuotaGB) && currentQuotaGB > 0 ? currentQuotaGB : 0;
  const next = base + addMB / 1024;
  return Math.max(0.001, Math.round(next * 1_000_000) / 1_000_000);
}

export function fieldKeyError(key: string): string {
  if (!VALID_FIELD_KEY.test(key.trim())) {
    return "Field key must be 2–32 chars (letters, numbers, underscores, starting with a letter).";
  }
  if (["username", "password", "logout"].includes(key.trim().toLowerCase())) {
    return "That field key is reserved by the portal form.";
  }
  return "";
}

export function usage(s: Model, name: string) {
  const id = s.users.find((a) => a.name === name)?.id;
  return (
    (id ? s.usageMB?.[id] : undefined) ??
    s.devices.filter((d) => d.user === name).reduce((a, d) => a + d.used, 0)
  );
}

function evaluateParts(
  parts: string[],
  u: Account,
  fields: Record<string, string> = {},
  directory: DirectoryRow[] = [],
) {
  return parts.every((part) => {
    if (part === "False") return false;
    if (part === "True" || part === "user.enabled" || part === "user.within_quota" || part === "session.active")
      return true;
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
    const metaMatch = part.match(
      new RegExp(`^form\\.(${SIMPLE_IDENT}) (==|!=|~=) user\\.meta\\.(${SIMPLE_IDENT})$`),
    );
    if (metaMatch) {
      const [, fk, op, mk] = metaMatch;
      const submitted = (fields[fk] || "").trim();
      const expected = (u.meta?.[mk] || "").trim();
      if (!expected) return false;
      return op === "=="
        ? submitted === expected
        : op === "!="
          ? submitted !== expected
          : submitted.toLowerCase() === expected.toLowerCase();
    }
    const cmpMatch = part.match(
      new RegExp(`^form\\.(${SIMPLE_IDENT}) (==|!=|~=) ${QUOTED_VAL}$`),
    );
    if (cmpMatch) {
      const fk = cmpMatch[1];
      const op = cmpMatch[2];
      const lit = part.slice(part.indexOf(op) + op.length).trim().slice(1, -1);
      const submitted = (fields[fk] || "").trim();
      return op === "=="
        ? submitted === lit
        : op === "!="
          ? submitted !== lit
          : submitted.toLowerCase() === lit.toLowerCase();
    }
    const regexMatch = part.match(
      new RegExp(`^form\\.(${SIMPLE_IDENT}) matches ${QUOTED_VAL}$`),
    );
    if (regexMatch) {
      const fk = regexMatch[1];
      const pattern = part.split(" matches ")[1].trim().slice(1, -1);
      const submitted = (fields[fk] || "").trim();
      try {
        return new RegExp(pattern).test(submitted);
      } catch {
        return false;
      }
    }
    const inDbMatch = part.match(
      new RegExp(`^form\\.(${SIMPLE_IDENT}) (not )?in db\\.(${SIMPLE_IDENT})$`),
    );
    if (inDbMatch) {
      const [, fk, neg, col] = inDbMatch;
      const submitted = (fields[fk] || "").trim();
      const colLower = col.toLowerCase();
      const hit =
        submitted.length > 0 &&
        directory.some((r) => (r.values[colLower] || "").trim() === submitted);
      return neg ? !hit : hit;
    }
    const dbPair = part.match(
      new RegExp(`^db\\.match\\(["'](${SIMPLE_IDENT})["'](,\\s*user)?\\)$`),
    );
    if (dbPair) {
      const colLower = dbPair[1].toLowerCase();
      const bindUser = !!dbPair[2];
      const submitted = (fields[dbPair[1]] ?? fields[colLower] ?? "").trim();
      if (!submitted) return false;
      return directory.some((r) => {
        if ((r.values[colLower] || "").trim() !== submitted) return false;
        if (!bindUser) return true;
        const rowUser = (r.values.username || r.values.user || "").trim();
        return !rowUser || rowUser === u.name;
      });
    }
    return true;
  });
}

export function permits(
  code: string,
  u: Account,
  fields: Record<string, string> = {},
  directory: DirectoryRow[] = [],
) {
  const globalOk = evaluateParts(policyParts(code), u, fields, directory);
  if (!globalOk) return false;
  const userParts = parseCustomRuleParts(u.customRule);
  return userParts.length ? evaluateParts(userParts, u, fields, directory) : true;
}

export function canLogin(
  s: Model,
  name: string,
  password: string,
  fieldValues: Record<string, string> = {},
): Account {
  const u = s.users.find((a) => a.name === name.trim());
  if (!s.active) throw Error("Start a session before signing in.");
  if (!u || hashPassword(password, u.salt) !== u.hash)
    throw Error("The username or password is incorrect.");
  if (!u.enabled) throw Error("This account is paused.");
  if (usage(s, u.name) >= u.quota * 1024)
    throw Error("This account has reached its data quota.");
  for (const f of s.portalFields || []) {
    if (f.required && !(fieldValues[f.key] || "").trim()) {
      throw Error(`${f.label} is required.`);
    }
  }
  if (!permits(s.python, u, fieldValues, s.directory || []))
    throw Error(
      s.denialMessage?.trim() || "Access denied by the saved authentication policy.",
    );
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
    portalFields: [],
    directory: [],
    denialMessage: "",
    webhook: DEFAULT_WEBHOOK,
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
