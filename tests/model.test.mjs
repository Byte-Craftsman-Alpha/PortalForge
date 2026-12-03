import test from "node:test";
import assert from "node:assert/strict";
import { pbkdf2Sync } from "node:crypto";
import {
  initial,
  hashPassword,
  canLogin,
  usage,
  permits,
  policyParts,
  formError,
  safeHtml,
  log,
  duration,
  bytes,
  wifiQrString,
  addQuotaMB,
  parseCsvDirectory,
  directoryToCsv,
  parseCustomRuleParts,
  fieldKeyError,
} from "../lib/model.ts";

function withUser() {
  const s = initial();
  const salt = "0123456789abcdef";
  s.active = true;
  s.users = [
    {
      id: "u1",
      name: "guest",
      display: "Guest User",
      salt,
      hash: hashPassword("portal1234", salt),
      bandwidth: 8,
      quota: 2,
      enabled: true,
      customPassword: true,
    },
    {
      id: "u2",
      name: "alex.morgan",
      display: "Alex Morgan",
      salt,
      hash: hashPassword("alex-pass-1", salt),
      bandwidth: 25,
      quota: 5,
      enabled: true,
      customPassword: true,
    },
  ];
  s.usageMB = { u1: 0, u2: 0 };
  return s;
}

test("initial state has no sandbox demo devices or active session", () => {
  const s = initial();
  assert.equal(s.version, 4);
  assert.equal(s.active, false);
  assert.equal(s.mode, "gateway");
  assert.equal(s.devices.length, 0);
  assert.equal(s.users.length, 0);
  assert.equal(s.samples.length, 0);
  assert.equal(duration(8052000), "02:14:12");
});

test("PBKDF2 verifier interoperates with the platform implementation", () => {
  assert.equal(
    hashPassword("local-password", "0123456789abcdef"),
    pbkdf2Sync(
      "local-password",
      "0123456789abcdef",
      60000,
      32,
      "sha256",
    ).toString("hex"),
  );
});

test("guest password succeeds, wrong or unknown credentials fail", () => {
  const s = withUser();
  assert.equal(canLogin(s, "guest", "portal1234").name, "guest");
  assert.throws(() => canLogin(s, "guest", "incorrect"), /incorrect/);
  assert.throws(() => canLogin(s, "unknown", "portal1234"), /incorrect/);
});

test("stopping the session prevents sign-in", () => {
  const s = withUser();
  s.active = false;
  assert.throws(() => canLogin(s, "guest", "portal1234"), /Start a session/);
});

test("paused accounts and over-quota accounts are blocked", () => {
  const s = withUser();
  s.users[0].enabled = false;
  assert.throws(() => canLogin(s, "guest", "portal1234"), /paused/);
  s.users[0].enabled = true;
  s.usageMB = { u1: 2048, u2: 0 };
  assert.throws(() => canLogin(s, "guest", "portal1234"), /quota/);
});

test("usage sums device usage when usageMB entry is absent", () => {
  const s = withUser();
  delete s.usageMB;
  s.devices = [
    {
      id: "d1",
      name: "Android phone",
      ip: "192.168.49.10",
      kind: "phone-portrait-outline",
      user: "guest",
      down: 1.2,
      up: 0.4,
      used: 512,
      history: [1.6],
      connected: true,
    },
  ];
  assert.equal(usage(s, "guest"), 512);
  assert.equal(bytes(1884.16), "1.84 GB");
  assert.equal(bytes(0.05), "51 KB");
});

test("Python policy evaluates username and numerical comparisons", () => {
  const s = withUser();
  s.python =
    'def authorize(user, session):\n    return user.username == "guest" and user.bandwidth_mbps <= 8';
  assert.equal(permits(s.python, s.users[0]), true);
  assert.equal(permits(s.python, s.users[1]), false);
  s.python = "def authorize(user, session):\n    return user.enabled and False";
  assert.throws(() => canLogin(s, "guest", "portal1234"), /policy/);
});

test("unsupported Python never executes and invalid source is rejected", () => {
  for (const code of [
    "",
    "import os",
    'def authorize(user, session):\n    return open("file")',
    "def authorize(user, session):\n    return user.enabled or True",
  ])
    assert.throws(() => policyParts(code));
});

test("HTML preview removes active content and retains allowed formatting", () => {
  const html = safeHtml(
    '<h1 title="welcome">Hello</h1><script>ignore()</script><p>Guest portal</p><img src="remote.png">',
  );
  assert.equal(html, "<h1>Hello</h1><p>Guest portal</p>");
});

test("invalid user fields never reach the database", () => {
  for (const args of [
    ["a", "password", "1", "1"],
    ["with space", "password", "1", "1"],
    ["guest", "short", "10", "1"],
    ["guest", "password", "Infinity", "1"],
    ["guest", "password", "1", "-1"],
    ["guest", "password", "0", "1"],
    ["guest", "password", "1", ".0001"],
  ])
    assert.ok(formError(...args, false));
  assert.equal(formError("new.user", "safe-password", "10", "0.5", false), "");
  assert.equal(formError("guest", "", "2", "1", true), "");
});

test("Wi-Fi QR string formats open and WPA2 credentials", () => {
  assert.equal(
    wifiQrString("Cafe Free", "", "open"),
    "WIFI:T:nopass;S:Cafe Free;;",
  );
  assert.equal(
    wifiQrString("Cafe;Hotspot", "pass:1234", "wpa2"),
    "WIFI:T:WPA;S:Cafe\\;Hotspot;P:pass\\:1234;;",
  );
});

test("audit events are ordered and bounded", () => {
  let s = initial();
  for (let i = 0; i < 210; i++) s = log(s, `Event ${i}`, "test");
  assert.equal(s.logs.length, 200);
  assert.equal(s.logs[0].title, "Event 209");
});

test("workspace survives a JSON storage round trip", () => {
  const s = withUser();
  assert.deepEqual(JSON.parse(JSON.stringify(s)), s);
});

test("quota top-up math and CSV directory helpers work accurately", () => {
  const raised = addQuotaMB(0.01, 50); // 10.24 MB + 50 MB = 60.24 MB
  assert.ok(Math.abs(raised - (0.01 + 50 / 1024)) < 1e-5);
  const rows = parseCsvDirectory("roll_no,username,department\nCS101,guest,CSE\nCS102,other,ECE");
  assert.equal(rows.length, 2);
  assert.equal(rows[0].values.roll_no, "CS101");
  assert.equal(rows[0].values.username, "guest");
  assert.ok(directoryToCsv(rows).includes("CS101,guest,CSE"));
  assert.ok(fieldKeyError("username"));
  assert.equal(fieldKeyError("roll_no"), "");
});

test("custom portal fields, per-user rules, and local directory validation enforce access", () => {
  const s = withUser();
  s.portalFields = [
    {
      id: "f1",
      key: "roll_no",
      label: "Roll Number",
      placeholder: "CS101",
      type: "text",
      required: true,
    },
  ];
  s.directory = parseCsvDirectory("roll_no,username\nCS101,guest\nCS202,vip");
  s.users[0].meta = { roll_no: "CS101" };
  s.users[0].customRule = 'form.roll_no == user.meta.roll_no';
  s.python =
    'def authorize(user, session):\n    return user.enabled and user.within_quota and form.roll_no matches "^CS[0-9]{3}$" and db.match("roll_no", user)';
  s.denialMessage = "Roll number mismatch";

  assert.throws(() => canLogin(s, "guest", "portal1234", {}), /Roll Number is required/);
  assert.throws(
    () => canLogin(s, "guest", "portal1234", { roll_no: "CS202" }),
    /Roll number mismatch/,
  );
  assert.throws(
    () => canLogin(s, "guest", "portal1234", { roll_no: "BAD" }),
    /Roll number mismatch/,
  );
  const authed = canLogin(s, "guest", "portal1234", { roll_no: "CS101" });
  assert.equal(authed.name, "guest");
  assert.throws(() => parseCustomRuleParts("import os"));
});
