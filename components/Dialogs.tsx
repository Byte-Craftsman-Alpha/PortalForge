import React, { useState, useEffect } from "react";
import {
  View,
  Modal,
  ScrollView,
  Pressable,
  KeyboardAvoidingView,
  Platform,
  Switch,
  ActivityIndicator,
  Keyboard,
} from "react-native";
import Reanimated, { FadeIn, FadeInDown } from "react-native-reanimated";
import {
  T,
  I,
  Row,
  Panel,
  Button,
  Click,
  Dot,
  Badge,
  useT,
  Field,
  Notice,
  IconBtn,
  Label,
  Brand,
  UptimeText,
} from "./ui";
import { useApp, Page, pageIcons, pageNames } from "../lib/context";
import {
  Model,
  HotspotEngine,
  log,
  canLogin,
  hashPassword,
  formError,
  newId,
  permits,
  bytes,
  duration,
  wifiQrString,
  usage,
  addQuotaMB,
  parseCustomRuleParts,
} from "../lib/model";
import { getRandomBytesAsync } from "expo-crypto";
import { bridge, Capabilities, startAndroid } from "../lib/bridge";
import { Segments, PortalContent } from "../screens/Workspace";
import { Status } from "../screens/Overview";
import { Spark } from "./charts";
import { QrCode } from "./QrCode";
export function Dialogs() {
  const { modal, show } = useApp(),
    t = useT();
  if (!modal) return null;
  return (
    <Modal
      transparent
      animationType="none"
      statusBarTranslucent
      visible
      onRequestClose={() => show(null)}
    >
      <KeyboardAvoidingView
        behavior={Platform.OS === "ios" ? "padding" : "height"}
        style={{
          flex: 1,
          alignItems: "center",
          justifyContent: "center",
          padding: 16,
        }}
      >
        <Reanimated.View
          entering={FadeIn.duration(130)}
          style={{
            position: "absolute",
            top: 0,
            left: 0,
            bottom: 0,
            right: 0,
            backgroundColor: "rgba(4,5,10,.76)",
          }}
        >
          <Pressable
            accessibilityLabel="Dismiss dialog"
            onPress={() => show(null)}
            style={{ flex: 1 }}
          />
        </Reanimated.View>
        <Reanimated.View
          entering={FadeInDown.springify().damping(22).stiffness(280)}
          accessibilityViewIsModal
          style={{
            width: "100%",
            maxWidth: 490,
            maxHeight: "92%",
            backgroundColor: t.panel,
            borderWidth: 1,
            borderColor: t.border,
            borderRadius: 16,
            overflow: "hidden",
            shadowColor: "#000",
            shadowOpacity: 0.35,
            shadowRadius: 30,
            shadowOffset: { width: 0, height: 12 },
          }}
        >
          <DialogContent key={modal.type + (modal.id || "")} />
        </Reanimated.View>
      </KeyboardAvoidingView>
    </Modal>
  );
}
function DialogContent() {
  const { modal, show, s, set, go, notify } = useApp(),
    t = useT();
  const type = modal!.type,
    id = modal!.id;
  const u = s.users.find((a) => a.id === id),
    d = s.devices.find((a) => a.id === id);
  const [name, N] = useState(
      type === "user"
        ? u?.name || ""
        : type === "newSession"
          ? s.name && !s.name.startsWith("AndroidShare_")
            ? s.name
            : "PortalForge Wi-Fi"
          : type === "login"
            ? s.users[0]?.name || ""
            : s.name,
    ),
    [pwd, P] = useState(""),
    [display, D] = useState(u?.display || ""),
    [bw, B] = useState(String(u?.bandwidth || 10)),
    [quota, Q] = useState(String(u?.quota || 2)),
    [addMB, setAddMB] = useState("50"),
    [metaRows, setMetaRows] = useState<Array<{ k: string; v: string }>>(() =>
      u?.meta ? Object.entries(u.meta).map(([k, v]) => ({ k, v })) : [],
    ),
    [customRule, setCustomRule] = useState(u?.customRule || ""),
    [testFields, setTestFields] = useState<Record<string, string>>({}),
    [enabled, En] = useState(u?.enabled ?? true),
    [engine, Eng] = useState<HotspotEngine>(s.mode),
    [caps, Caps] = useState<Capabilities | null>(null),
    [band, F] = useState(s.band || "Auto"),
    [err, E] = useState(""),
    [busy, S] = useState(false),
    [ok, O] = useState(false),
    [confirm, C] = useState("");
  useEffect(() => {
    if (type !== "newSession" || !bridge) return;
    let alive = true;
    bridge
      .capabilities()
      .then((c) => {
        if (!alive) return;
        Caps(c);
        Eng(c.rootAvailable ? "gateway" : "proxy");
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [type]);
  const close = () => show(null);
  const act = async (fn: () => void | Promise<void>) => {
    if (busy) return;
    S(true);
    E("");
    try {
      await fn();
    } catch (e: any) {
      E(e.message || "The operation could not be completed.");
    } finally {
      S(false);
    }
  };
  const titles: Record<string, string> = {
    newSession: "New hotspot session",
    session: "Session controls",
    user: u ? "Edit user" : "Create user",
    device: "Device details",
    login: id ? "Authenticate device" : "Test portal sign-in",
    notifications: "Notifications",
    more: "Workspace navigation",
    about: "About PortalForge",
    profile: "Local administrator",
  };
  async function start() {
    if (name.trim().length < 2 || name.trim().length > 32)
      throw Error("Enter a network SSID between 2 and 32 characters.");
    if (!bridge)
      throw Error(
        "Install the PortalForge native Android build to host a Wi-Fi captive portal.",
      );
    if (s.active)
      throw Error("Stop the current hotspot session before starting another.");
    const info = await startAndroid(s, { engine, ssid: name.trim(), band });
    const session: Partial<Model> = {
      usageMB: Object.fromEntries(s.users.map((u) => [u.id, 0])),
      name: info.ssid || name.trim(),
      active: true,
      since: Date.now(),
      mode: info.engine || engine,
      band,
      devices: [],
      samples: [],
      nativeInfo: info,
    };
    set((a) =>
      log(
        { ...a, ...session },
        "Session started",
        `${session.name} · ${session.mode === "gateway" ? "Open Wi-Fi Captive Gateway" : "Local Hotspot + Proxy"}`,
        "session",
      ),
    );
    notify(
      session.mode === "gateway"
        ? "Open Wi-Fi captive portal started."
        : "Local hotspot & proxy started.",
    );
    show({ type: "session" });
  }
  async function saveUser() {
    const n = name.trim();
    const error = formError(n, pwd, bw, quota, !!u);
    if (error) throw Error(error);
    if (display.trim().length > 64)
      throw Error("Keep the display name under 65 characters.");
    if (
      s.users.some(
        (a) => a.name.toLowerCase() === n.toLowerCase() && a.id !== u?.id,
      )
    )
      throw Error("That username is already in use.");
    parseCustomRuleParts(customRule);
    const metaObj: Record<string, string> = {};
    for (const row of metaRows) {
      const k = row.k.trim();
      const v = row.v.trim();
      if (!k && !v) continue;
      if (!/^[a-zA-Z][a-zA-Z0-9_]{1,31}$/.test(k)) {
        throw Error(
          `Attribute key "${k}" must start with a letter and use 2–32 letters, numbers, or underscores.`,
        );
      }
      metaObj[k] = v;
    }
    const salt = pwd
      ? Array.from(await getRandomBytesAsync(16))
          .map((a) => a.toString(16).padStart(2, "0"))
          .join("")
      : u!.salt;
    const hash = pwd
      ? bridge
        ? await bridge.hashPassword(pwd, salt)
        : hashPassword(pwd, salt)
      : u!.hash;
    const account = {
      id: u?.id || newId(),
      name: n,
      display: display.trim() || n,
      salt,
      hash,
      bandwidth: Number(bw),
      quota: Number(quota),
      enabled,
      customPassword: !!pwd || !!u?.customPassword,
      meta: metaObj,
      customRule: customRule.trim(),
    };
    set((a) =>
      log(
        {
          ...a,
          users: u
            ? a.users.map((x) => (x.id === u.id ? account : x))
            : [...a.users, account],
          devices: a.devices.map((v) =>
            v.user === account.name && !enabled
              ? { ...v, user: null, down: 0, up: 0 }
              : v,
          ),
        },
        u ? "User policy updated" : "User created",
        `${n} · ${bw} Mbps · ${quota} GB`,
      ),
    );
    notify(u ? "User changes saved." : "User created.");
    close();
  }
  async function resetUsage() {
    if (!u) return;
    if (s.active && bridge) {
      await bridge.resetUserUsage(u.name);
    }
    set((a) =>
      log(
        {
          ...a,
          usageMB: { ...(a.usageMB || {}), [u.id]: 0 },
        },
        "Data usage reset",
        `${u.name} usage counter reset to 0 MB (cap ${u.quota} GB).`,
      ),
    );
    notify(`Usage reset to 0 MB for ${u.name}.`);
  }
  async function login() {
    if (!pwd) throw Error("Enter your password to continue.");
    const a = canLogin(s, name, pwd, testFields);
    set((v) =>
      log(
        v,
        "Policy test passed",
        `Sign-in preview approved ${a.name}; no device access changed.`,
        "access",
      ),
    );
    O(true);
  }
  const stop = async () => {
    if (bridge) await bridge.stop();
    set((a) =>
      log(
        {
          ...a,
          active: false,
          devices: [],
          nativeInfo: undefined,
        },
        "Session stopped",
        `${s.name} was closed. Android’s saved hotspot settings were not modified.`,
        "session",
      ),
    );
    notify("Session stopped.");
    close();
  };
  return (
    <>
      <Row
        style={{
          paddingLeft: 22,
          paddingRight: 12,
          paddingVertical: 13,
          justifyContent: "space-between",
          borderBottomWidth: 1,
          borderColor: t.border,
        }}
      >
        <T size={18} weight="bold">
          {titles[type] || "Workspace"}
        </T>
        <IconBtn name="close" label="Close dialog" onPress={close} />
      </Row>
      <ScrollView
        keyboardShouldPersistTaps="handled"
        contentContainerStyle={{ padding: 22, gap: 16 }}
      >
        {type === "newSession" && (
          <>
            <T size={12} color={t.muted}>
              Launch a temporary captive-portal Wi-Fi session without modifying
              Android’s saved hotspot configuration.
            </T>
            <Field label="Network SSID" value={name} onChange={N} />
            <View style={{ gap: 7 }}>
              <Row style={{ justifyContent: "space-between" }}>
                <T size={12} weight="semi">
                  Captive engine
                </T>
                {caps && (
                  <Badge
                    text={caps.rootAvailable ? "Root ready" : "Non-rooted"}
                    color={caps.rootAvailable ? t.mint : t.gold}
                    fill={caps.rootAvailable ? t.mintBg : t.raised}
                  />
                )}
              </Row>
              <Segments
                options={["Open Gateway (Root)", "Local + Proxy (No Root)"]}
                value={
                  engine === "gateway"
                    ? "Open Gateway (Root)"
                    : "Local + Proxy (No Root)"
                }
                onChange={(v: string) =>
                  Eng(v.startsWith("Open") ? "gateway" : "proxy")
                }
              />
            </View>
            <View style={{ gap: 7 }}>
              <T size={12} weight="semi">
                Wi-Fi band
              </T>
              <Segments
                options={["Auto", "2.4 GHz", "5 GHz"]}
                value={band}
                onChange={F}
              />
            </View>
            <Notice error={engine === "gateway" && caps !== null && !caps.rootAvailable}>
              {!bridge
                ? "Install the native PortalForge Android APK to start a physical hotspot."
                : engine === "gateway"
                  ? caps && !caps.rootAvailable
                    ? "Root access (su) was not detected. Grant Superuser in Magisk for Open Gateway mode, or switch to Local + Proxy (No Root)."
                    : "Creates an Open (no password) Wi-Fi AP with automatic captive login popup, NAT internet sharing, tc bandwidth limits, and iptables data caps."
                  : "Creates a temporary local-only hotspot with QR code, built-in authenticated HTTP/HTTPS proxy (:8888), Mbps rate limiting, and data caps — works on non-rooted devices."}
            </Notice>
            <Button
              label={busy ? "Starting…" : "Start session"}
              disabled={busy}
              kind="primary"
              icon="radio-outline"
              onPress={() => act(start)}
            />
          </>
        )}
        {type === "session" && (
          <>
            <Row style={{ justifyContent: "space-between" }}>
              <T size={22} weight="bold" style={{ flex: 1 }}>
                {s.name}
              </T>
              <Badge text={s.active ? "Active" : "Stopped"} />
            </Row>
            {[
              [
                "Engine",
                s.mode === "gateway"
                  ? "Open Captive Gateway (Root)"
                  : "Local Hotspot + Proxy (No Root)",
              ],
              ["Wi-Fi band", s.band],
              [
                "Security",
                s.nativeInfo?.security === "open"
                  ? "Open (No Wi-Fi password)"
                  : "WPA2 (Temporary)",
              ],
              [
                "Internet sharing",
                s.active
                  ? s.mode === "gateway"
                    ? `NAT via ${s.nativeInfo?.upstream || "upstream"}`
                    : `Authenticated Proxy (${s.nativeInfo?.proxyHost || "host"}:${s.nativeInfo?.proxyPort || 8888})`
                  : "Stopped",
              ],
              ...(s.nativeInfo
                ? [
                    ["SSID", s.nativeInfo.ssid],
                    ...(s.nativeInfo.password
                      ? [["Passphrase", s.nativeInfo.password]]
                      : []),
                    ["Portal address", s.nativeInfo.url],
                    ...(s.nativeInfo.proxyPort
                      ? [
                          [
                            "HTTP Proxy",
                            `${s.nativeInfo.proxyHost || s.nativeInfo.gatewayIp}:${s.nativeInfo.proxyPort}`,
                          ],
                        ]
                      : []),
                  ]
                : []),
            ].map(([a, b]) => (
              <Row
                key={a}
                style={{
                  justifyContent: "space-between",
                  alignItems: "flex-start",
                }}
              >
                <T size={12} color={t.muted}>
                  {a}
                </T>
                <T
                  size={12}
                  weight="semi"
                  style={{ flexShrink: 1, textAlign: "right" }}
                >
                  {b}
                </T>
              </Row>
            ))}
            <Row style={{ justifyContent: "space-between" }}>
              <T size={12} color={t.muted}>
                Uptime
              </T>
              <UptimeText since={s.since} active={s.active} size={12} />
            </Row>
            {s.active && s.nativeInfo?.ssid && (
              <View style={{ gap: 8, alignItems: "center", paddingTop: 4 }}>
                <Label>SCAN TO JOIN WI-FI</Label>
                <QrCode
                  value={wifiQrString(
                    s.nativeInfo.ssid,
                    s.nativeInfo.password || "",
                    s.nativeInfo.security,
                  )}
                />
              </View>
            )}
            <Notice>
              {s.mode === "gateway"
                ? "Guests connect to the Open Wi-Fi without a password and receive an automatic captive-portal login prompt to unlock internet."
                : "Guests scan the QR code (or join with the temporary passphrase), configure the Wi-Fi proxy above, and sign in at the Portal address."}
            </Notice>
            {s.active ? (
              <Button
                label={
                  confirm === "stop" ? "Confirm stop session" : "Stop session"
                }
                kind="danger"
                icon="stop-circle-outline"
                onPress={() => (confirm === "stop" ? act(stop) : C("stop"))}
              />
            ) : (
              <Button
                label="Start new session"
                kind="primary"
                onPress={() => show({ type: "newSession" })}
              />
            )}
          </>
        )}
        {type === "user" && (
          <>
            <Field
              label="Display name"
              value={display}
              onChange={D}
              placeholder="e.g. Alex Morgan"
            />
            <Field
              label="Username"
              value={name}
              onChange={N}
              editable={!u}
              placeholder="e.g. alex.morgan"
            />
            <Field
              label={u ? "New password" : "Password"}
              value={pwd}
              onChange={P}
              secure
              placeholder={
                u
                  ? "Leave blank to keep current password"
                  : "At least 8 characters"
              }
            />
            <Row style={{ alignItems: "flex-start" }}>
              <View style={{ flex: 1 }}>
                <Field
                  label="Bandwidth limit (Mbps)"
                  value={bw}
                  onChange={B}
                  numeric
                />
              </View>
              <View style={{ flex: 1 }}>
                <Field
                  label="Data quota (GB)"
                  value={quota}
                  onChange={Q}
                  numeric
                  hint={`${Math.round((Number(quota) || 0) * 1024 * 10) / 10} MB`}
                />
              </View>
            </Row>
            <Panel style={{ padding: 13, gap: 10, backgroundColor: t.input }}>
              <Row style={{ justifyContent: "space-between" }}>
                <Label>QUOTA TOP-UP &amp; RESET</Label>
                {u && (
                  <T size={11} color={t.muted}>
                    Used: {bytes(usage(s, u.name))}
                  </T>
                )}
              </Row>
              <Row wrap gap={6}>
                {[10, 50, 100, 500, 1024].map((mb) => (
                  <Button
                    key={mb}
                    small
                    label={mb >= 1024 ? "+1 GB" : `+${mb} MB`}
                    onPress={() => {
                      Q(String(addQuotaMB(Number(quota) || 0, mb)));
                    }}
                  />
                ))}
              </Row>
              <Row gap={8} style={{ alignItems: "flex-end" }}>
                <View style={{ flex: 1 }}>
                  <Field
                    label="Custom increase (MB)"
                    value={addMB}
                    onChange={setAddMB}
                    numeric
                    placeholder="e.g. 25"
                  />
                </View>
                <Button
                  small
                  icon="add-circle-outline"
                  label="Add MB"
                  onPress={() => {
                    const nMb = Number(addMB);
                    if (!Number.isFinite(nMb) || nMb <= 0) {
                      E("Enter a positive MB amount to add.");
                      return;
                    }
                    E("");
                    Q(String(addQuotaMB(Number(quota) || 0, nMb)));
                  }}
                />
                {u && (
                  <Button
                    small
                    icon="refresh-outline"
                    label="Reset usage"
                    disabled={busy}
                    onPress={() => act(resetUsage)}
                  />
                )}
              </Row>
            </Panel>
            <Panel style={{ padding: 13, gap: 10, backgroundColor: t.input }}>
              <Row wrap style={{ justifyContent: "space-between", alignItems: "center" }}>
                <View style={{ flex: 1, minWidth: 130 }}>
                  <Label>USER ATTRIBUTES (USER.META)</Label>
                </View>
                <Button
                  small
                  icon="add"
                  label="Add attribute"
                  onPress={() =>
                    setMetaRows((prev) => [...prev, { k: "", v: "" }])
                  }
                />
              </Row>
              {metaRows.length === 0 ? (
                <T size={11} color={t.faint}>
                  Optional fields such as roll_no or dept used by validation
                  rules (e.g. form.roll_no == user.meta.roll_no).
                </T>
              ) : (
                metaRows.map((row, idx) => (
                  <Row key={idx} gap={6} style={{ alignItems: "center" }}>
                    <View style={{ flex: 1 }}>
                      <Field
                        label={idx === 0 ? "Key" : ""}
                        value={row.k}
                        placeholder="roll_no"
                        onChange={(val: string) =>
                          setMetaRows((prev) =>
                            prev.map((r, i) =>
                              i === idx ? { ...r, k: val } : r,
                            ),
                          )
                        }
                      />
                    </View>
                    <View style={{ flex: 1.2 }}>
                      <Field
                        label={idx === 0 ? "Value" : ""}
                        value={row.v}
                        placeholder="CS101"
                        onChange={(val: string) =>
                          setMetaRows((prev) =>
                            prev.map((r, i) =>
                              i === idx ? { ...r, v: val } : r,
                            ),
                          )
                        }
                      />
                    </View>
                    <IconBtn
                      name="trash-outline"
                      label="Remove attribute"
                      onPress={() =>
                        setMetaRows((prev) => prev.filter((_, i) => i !== idx))
                      }
                    />
                  </Row>
                ))
              )}
              <Field
                label="Custom user rule (optional)"
                value={customRule}
                onChange={setCustomRule}
                mono
                placeholder='e.g. form.roll_no == user.meta.roll_no'
                hint="Evaluated alongside global validation rules when this user signs in."
              />
            </Panel>
            <Row style={{ justifyContent: "space-between" }}>
              <View>
                <T size={13} weight="semi">
                  Account enabled
                </T>
                <T size={11} color={t.muted}>
                  Allow this user to sign in.
                </T>
              </View>
              <Switch
                accessibilityLabel="Account enabled"
                value={enabled}
                onValueChange={En}
                trackColor={{ true: t.accent, false: t.border }}
              />
            </Row>
            <Button
              label={busy ? "Saving…" : u ? "Save user" : "Create user"}
              kind="primary"
              disabled={busy}
              onPress={() => act(saveUser)}
            />
            {u && (
              <Button
                label={
                  confirm === "delete" ? "Confirm delete user" : "Delete user"
                }
                kind="danger"
                onPress={() => {
                  if (confirm !== "delete") {
                    C("delete");
                    return;
                  }
                  set((a) =>
                    log(
                      {
                        ...a,
                        users: a.users.filter((x) => x.id !== u.id),
                        devices: a.devices.map((x) =>
                          x.user === u.name
                            ? { ...x, user: null, down: 0, up: 0 }
                            : x,
                        ),
                      },
                      "User deleted",
                      `${u.name} was removed and access revoked.`,
                    ),
                  );
                  notify("User removed.");
                  close();
                }}
              />
            )}
          </>
        )}
        {type === "device" && d && (
          <>
            <Row gap={13}>
              <View
                style={{
                  padding: 13,
                  borderRadius: 10,
                  backgroundColor: t.purpleBg,
                }}
              >
                <I name={d.kind} color={t.purple} size={26} />
              </View>
              <View style={{ flex: 1 }}>
                <T size={19} weight="bold">
                  {d.name}
                </T>
                <T mono size={12} color={t.muted}>
                  {d.ip}
                </T>
              </View>
              <Status auth={!!d.user} connected={d.connected} />
            </Row>
            <Panel style={{ padding: 15, gap: 10 }}>
              <Label>DEVICE TRAFFIC</Label>
              <Row style={{ justifyContent: "space-between" }}>
                <Row>
                  <T size={23} weight="bold">
                    {(d.down + d.up).toFixed(1)}
                  </T>
                  <T size={11} color={t.muted}>
                    Mbps
                  </T>
                </Row>
                <Spark
                  values={d.history}
                  color={t.purple}
                  width={150}
                  height={42}
                />
              </Row>
              {[
                ["Download", d.down.toFixed(1) + " Mbps"],
                ["Upload", d.up.toFixed(1) + " Mbps"],
                ["Total transfer", bytes(d.used)],
              ].map(([a, b]) => (
                <Row key={a} style={{ justifyContent: "space-between" }}>
                  <T size={12} color={t.muted}>
                    {a}
                  </T>
                  <T size={12}>{b}</T>
                </Row>
              ))}
            </Panel>
            {[
              ["Username", d.user || "Not signed in"],
              ...(d.mac ? [["MAC address", d.mac]] : []),
              [
                "Internet access",
                d.user
                  ? s.mode === "gateway"
                    ? "Allowed (NAT)"
                    : "Allowed (Proxy)"
                  : "Blocked (Awaiting portal login)",
              ],
              [
                "Bandwidth policy",
                d.user
                  ? `${s.users.find((x) => x.name === d.user)?.bandwidth || 0} Mbps`
                  : "Captive only",
              ],
              ...Object.entries(d.fields || {}).map(([fk, fv]) => [
                `Field: ${fk}`,
                fv,
              ]),
            ].map(([a, b]) => (
              <Row
                key={a}
                wrap
                style={{
                  justifyContent: "space-between",
                  alignItems: "flex-start",
                }}
              >
                <T size={12} color={t.muted}>
                  {a}
                </T>
                <T
                  size={12}
                  style={{ flexShrink: 1, textAlign: "right" }}
                >
                  {b}
                </T>
              </Row>
            ))}
            {bridge && (
              <>
                {d.user && (
                  <Button
                    label="Revoke authentication"
                    icon="key-outline"
                    disabled={busy}
                    onPress={() =>
                      act(async () => {
                        await bridge!.revokeDevice(d.ip);
                        set((a) =>
                          log(
                            {
                              ...a,
                              devices: a.devices.map((x) =>
                                x.id === d.id
                                  ? { ...x, user: null, down: 0, up: 0 }
                                  : x,
                              ),
                            },
                            "Access revoked",
                            `${d.name} (${d.ip}) returned to captive login.`,
                            "access",
                          ),
                        );
                        notify("Authentication revoked.");
                      })
                    }
                  />
                )}
                <Button
                  label={
                    confirm === "disconnect"
                      ? "Confirm disconnect"
                      : "Disconnect device"
                  }
                  kind="danger"
                  disabled={busy}
                  onPress={() => {
                    if (confirm !== "disconnect") {
                      C("disconnect");
                      return;
                    }
                    void act(async () => {
                      await bridge!.kickDevice(d.ip);
                      set((a) =>
                        log(
                          {
                            ...a,
                            devices: a.devices.filter((x) => x.id !== d.id),
                          },
                          "Device disconnected",
                          `${d.name} (${d.ip})`,
                          "access",
                        ),
                      );
                      close();
                      notify("Device disconnected.");
                    });
                  }}
                />
              </>
            )}
          </>
        )}
        {type === "login" &&
          (ok ? (
            <>
              <View style={{ alignItems: "center", padding: 15, gap: 10 }}>
                <I name="checkmark-circle" size={46} color={t.mint} />
                <T weight="bold" size={20}>
                  Access granted
                </T>
                <T size={12} color={t.muted} style={{ textAlign: "center" }}>
                  The saved policy accepted {name}. This preview does not change
                  any device’s access.
                </T>
              </View>
              <Button label="Done" kind="primary" onPress={close} />
            </>
          ) : (
            <>
              <PortalContent html={s.html} />
              <Field label="Portal username" value={name} onChange={N} />
              <Field label="Portal password" value={pwd} onChange={P} secure />
              {(s.portalFields || []).map((f) => (
                <Field
                  key={f.id}
                  label={`${f.label}${f.required ? " *" : ""}`}
                  value={testFields[f.key] || ""}
                  numeric={f.type === "number"}
                  placeholder={f.placeholder || f.label}
                  onChange={(val: string) =>
                    setTestFields((prev) => ({ ...prev, [f.key]: val }))
                  }
                />
              ))}
              <Notice>
                Policy check preview only. On a live hotspot, guests sign in
                from the captive portal page.
              </Notice>
              <Button
                label="Sign in"
                icon="log-in-outline"
                kind="primary"
                disabled={busy}
                onPress={() => act(login)}
              />
            </>
          ))}
        {type === "notifications" && (
          <>
            <T size={12} color={t.muted}>
              Recent events in your local workspace.
            </T>
            {s.logs.slice(0, 4).map((l) => (
              <Row
                key={l.id}
                style={{
                  alignItems: "flex-start",
                  borderBottomWidth: 1,
                  borderColor: t.border,
                  paddingBottom: 12,
                }}
              >
                <I
                  name={
                    l.kind === "access"
                      ? "shield-checkmark-outline"
                      : "radio-outline"
                  }
                  color={t.purple}
                />
                <View style={{ flex: 1 }}>
                  <T size={13} weight="semi">
                    {l.title}
                  </T>
                  <T size={11} color={t.muted}>
                    {l.detail}
                  </T>
                </View>
              </Row>
            ))}
            <Button
              label="Open activity log"
              icon="arrow-forward-outline"
              onPress={() => {
                close();
                go("Activity");
              }}
            />
          </>
        )}
        {type === "more" &&
          Object.entries(pageNames).map(([p, n]) => (
            <Click
              key={p}
              label={n}
              onPress={() => {
                close();
                go(p as Page);
              }}
              style={{ padding: 10, borderRadius: 6 }}
            >
              <Row>
                <I name={pageIcons[p as Page]} color={t.purple} />
                <T weight="semi">{n}</T>
              </Row>
            </Click>
          ))}
        {(type === "about" || type === "profile") && (
          <>
            <Brand />
            <T size={16} weight="bold">
              {type === "about" ? "Local network console" : "Local admin"}
            </T>
            <T color={t.muted} size={13}>
              {type === "about"
                ? "PortalForge 1.0 · A private, on-device workspace for temporary hotspot sessions, guest portals, and user policies."
                : "This console is managed by the owner of this device. Portal guest accounts are separate from the local administrator."}
            </T>
            <Notice>
              Your configurations and password verifiers are stored locally.
              Only accounts you create are accepted on the captive portal.
            </Notice>
            <Button
              label="Open settings"
              onPress={() => {
                close();
                go("Settings");
              }}
            />
          </>
        )}
        {!!err && <Notice error>{err}</Notice>}
        {busy && <ActivityIndicator color={t.purple} />}
      </ScrollView>
    </>
  );
}
