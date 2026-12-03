import React, { useEffect, useState } from "react";
import {
  View,
  FlatList,
  TextInput,
  RefreshControl,
  Platform,
  useWindowDimensions,
  KeyboardAvoidingView,
  Linking,
  Switch,
} from "react-native";
import Reanimated, { FadeIn, LinearTransition } from "react-native-reanimated";
import { useApp } from "../lib/context";
import { PageHead, DeviceRow, TableHead } from "./Overview";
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
  Empty,
  Field,
  Notice,
  Label,
  IconBtn,
} from "../components/ui";
import {
  log,
  bytes,
  usage,
  DEFAULT_HTML,
  DEFAULT_PY,
  DEFAULT_WEBHOOK,
  policyParts,
  safeHtml,
  addQuotaMB,
  newId,
  fieldKeyError,
  parseCsvDirectory,
  directoryToCsv,
  PortalField,
} from "../lib/model";
import { bridge } from "../lib/bridge";
export function Shell({ children }: any) {
  const { compact, refresh } = useApp(),
    [busy, setBusy] = useState(false),
    t = useT();
  return (
    <FlatList
      keyboardShouldPersistTaps="handled"
      data={[1]}
      keyExtractor={() => "surface"}
      refreshControl={
        <RefreshControl
          refreshing={busy}
          tintColor={t.purple}
          onRefresh={async () => {
            setBusy(true);
            await refresh();
            setBusy(false);
          }}
        />
      }
      contentContainerStyle={{ padding: compact ? 17 : 27, paddingBottom: 40 }}
      renderItem={() => <View>{children}</View>}
    />
  );
}
function Search({ query, setQuery, placeholder }: any) {
  const t = useT();
  return (
    <Row
      gap={8}
      style={{
        backgroundColor: t.input,
        borderWidth: 1,
        borderColor: t.border,
        borderRadius: 7,
        paddingHorizontal: 11,
        minHeight: 38,
        minWidth: 150,
        flex: 1,
        maxWidth: 300,
      }}
    >
      <I name="search-outline" size={16} />
      <TextInput
        accessibilityLabel={placeholder}
        value={query}
        onChangeText={setQuery}
        placeholder={placeholder}
        placeholderTextColor={t.faint}
        autoCapitalize="none"
        returnKeyType="search"
        style={{
          flex: 1,
          fontFamily: "Manrope",
          fontSize: 12,
          color: t.text,
          paddingVertical: 8,
          minWidth: 0,
        }}
      />
      {!!query && (
        <Click label="Clear search" onPress={() => setQuery("")}>
          <I name="close-circle" size={16} />
        </Click>
      )}
    </Row>
  );
}
export function Segments({ options, value, onChange }: any) {
  const t = useT();
  return (
    <Row
      gap={2}
      wrap
      style={{
        alignSelf: "flex-start",
        backgroundColor: t.input,
        borderRadius: 8,
        padding: 3,
        borderColor: t.border,
        borderWidth: 1,
      }}
    >
      {options.map((v: string) => (
        <Click
          key={v}
          label={v}
          onPress={() => onChange(v)}
          style={{
            backgroundColor: v === value ? t.purpleBg : "transparent",
            borderRadius: 5,
            paddingHorizontal: 11,
            paddingVertical: 7,
          }}
        >
          <T
            size={11}
            color={v === value ? t.purple : t.muted}
            weight={v === value ? "bold" : "regular"}
          >
            {v}
          </T>
        </Click>
      ))}
    </Row>
  );
}
export function Devices() {
  const { s, compact, refresh, show } = useApp(),
    t = useT();
  const [q, Q] = useState(""),
    [filter, F] = useState("All devices"),
    [r, R] = useState(false);
  const data = s.devices.filter(
    (d) =>
      d.connected &&
      s.active &&
      (filter === "All devices" ||
        (filter === "Authenticated" ? !!d.user : !d.user)) &&
      [d.name, d.ip, d.user].join(" ").toLowerCase().includes(q.toLowerCase()),
  );
  return (
    <FlatList
      data={data}
      keyExtractor={(d) => d.id}
      contentContainerStyle={{ padding: compact ? 17 : 27, paddingBottom: 40 }}
      refreshControl={
        <RefreshControl
          refreshing={r}
          onRefresh={async () => {
            R(true);
            await refresh();
            R(false);
          }}
        />
      }
      ListHeaderComponent={
        <>
          <PageHead
            title="Connected devices"
            sub={
              s.mode === "gateway"
                ? "Live Wi-Fi clients, captive authentication status, and internet traffic."
                : "Portal and proxy clients on your local hotspot."
            }
          />
          <Panel style={{ padding: 16, marginBottom: 17 }}>
            <Row wrap style={{ justifyContent: "space-between" }}>
              <Segments
                options={["All devices", "Authenticated", "Awaiting login"]}
                value={filter}
                onChange={F}
              />
              <Search
                query={q}
                setQuery={Q}
                placeholder="Search devices or IP…"
              />
            </Row>
          </Panel>
          <Panel
            style={{
              borderBottomLeftRadius: 0,
              borderBottomRightRadius: 0,
              borderBottomWidth: 0,
            }}
          >
            <Row style={{ padding: 17 }}>
              <T size={15} weight="bold">
                Device directory
              </T>
              <Badge
                text={String(data.length)}
                dot={false}
                fill={t.raised}
                color={t.muted}
              />
            </Row>
            <TableHead />
          </Panel>
        </>
      }
      renderItem={({ item, index }) => (
        <View
          style={{
            backgroundColor: t.panel,
            borderColor: t.border,
            borderLeftWidth: 1,
            borderRightWidth: 1,
            borderBottomWidth: index === data.length - 1 ? 1 : 0,
            borderBottomLeftRadius: index === data.length - 1 ? 13 : 0,
            borderBottomRightRadius: index === data.length - 1 ? 13 : 0,
            overflow: "hidden",
          }}
        >
          <DeviceRow d={item} full />
        </View>
      )}
      ListEmptyComponent={
        <Panel style={{ borderTopLeftRadius: 0, borderTopRightRadius: 0 }}>
          <Empty
            icon="search-outline"
            title="No devices found"
            detail="Try another filter or connect a device to your session."
          />
        </Panel>
      }
    />
  );
}
export function Users() {
  const { s, set, notify, compact, show, refresh } = useApp(),
    t = useT(),
    [q, Q] = useState(""),
    [r, R] = useState(false);
  const data = s.users.filter((u) =>
    (u.name + " " + u.display).toLowerCase().includes(q.toLowerCase()),
  );
  const quickTopUp = (uId: string, uName: string, currentQuota: number, addMB: number) => {
    const nextQuota = addQuotaMB(currentQuota, addMB);
    set((a) =>
      log(
        {
          ...a,
          users: a.users.map((x) =>
            x.id === uId ? { ...x, quota: nextQuota } : x,
          ),
        },
        "Quota topped up",
        `+${addMB} MB added for ${uName} (new cap ${nextQuota} GB).`,
      ),
    );
    notify(`Added +${addMB} MB to ${uName}.`);
  };
  const quickReset = async (uId: string, uName: string, quotaGB: number) => {
    if (s.active && bridge) {
      await bridge.resetUserUsage(uName).catch(() => {});
    }
    set((a) =>
      log(
        {
          ...a,
          usageMB: { ...(a.usageMB || {}), [uId]: 0 },
        },
        "Data usage reset",
        `${uName} usage counter reset to 0 MB (cap ${quotaGB} GB).`,
      ),
    );
    notify(`Reset usage to 0 MB for ${uName}.`);
  };
  return (
    <FlatList
      contentContainerStyle={{ padding: compact ? 17 : 27, paddingBottom: 32 }}
      keyExtractor={(u) => u.id}
      data={data}
      refreshControl={
        <RefreshControl
          refreshing={r}
          onRefresh={async () => {
            R(true);
            await refresh();
            R(false);
          }}
        />
      }
      ListHeaderComponent={
        <>
          <PageHead
            title="User management"
            sub="Manage access credentials, bandwidth limits, and per-user data quotas."
            action={
              <Button
                label="Add user"
                kind="primary"
                icon="person-add-outline"
                onPress={() => show({ type: "user" })}
              />
            }
          />
          <Panel style={{ padding: 17, marginBottom: 16 }}>
            <Row wrap style={{ justifyContent: "space-between" }}>
              <Row>
                <I name="people-outline" color={t.purple} />
                <T weight="semi">Local accounts</T>
                <Badge
                  text={String(s.users.length)}
                  fill={t.purpleBg}
                  color={t.purple}
                  dot={false}
                />
              </Row>
              <Search query={q} setQuery={Q} placeholder="Search users…" />
            </Row>
          </Panel>
        </>
      }
      renderItem={({ item: u, index }) => {
        const used = usage(s, u.name);
        const pct = Math.min(100, (used / Math.max(0.0001, u.quota * 1024)) * 100);
        const metaEntries = Object.entries(u.meta || {});
        return (
          <Reanimated.View
            entering={FadeIn.duration(160)}
            layout={LinearTransition.springify().damping(20).stiffness(240)}
          >
            <Panel style={{ marginBottom: 10, padding: compact ? 14 : 18 }}>
              <Row wrap gap={16}>
                <Row style={{ flex: 1.7, minWidth: 170 }} gap={12}>
                  <View
                    style={{
                      width: 38,
                      height: 38,
                      borderRadius: 12,
                      backgroundColor: index % 2 ? t.mintBg : t.purpleBg,
                      alignItems: "center",
                      justifyContent: "center",
                    }}
                  >
                    <T
                      size={13}
                      weight="bold"
                      color={index % 2 ? t.mint : t.purple}
                    >
                      {(u.display || u.name)
                        .split(/[ .]/)
                        .map((v) => v[0])
                        .slice(0, 2)
                        .join("")
                        .toUpperCase()}
                    </T>
                  </View>
                  <View style={{ flex: 1 }}>
                    <T size={13} weight="bold">
                      {u.display || u.name}
                    </T>
                    <T size={11} color={t.muted}>
                      @{u.name}
                    </T>
                    {(metaEntries.length > 0 || !!u.customRule) && (
                      <Row wrap gap={4} style={{ marginTop: 4 }}>
                        {metaEntries.map(([k, v]) => (
                          <Badge
                            key={k}
                            dot={false}
                            text={`${k}: ${v}`}
                            fill={t.raised}
                            color={t.muted}
                          />
                        ))}
                        {!!u.customRule && (
                          <Badge
                            dot={false}
                            text="Custom rule"
                            fill={t.purpleBg}
                            color={t.purple}
                          />
                        )}
                      </Row>
                    )}
                  </View>
                </Row>
                <View style={{ flex: 1, minWidth: 95, gap: 4 }}>
                  <Label>BANDWIDTH</Label>
                  <T size={13}>{u.bandwidth} Mbps</T>
                </View>
                <View style={{ flex: 1.4, minWidth: 125, gap: 5 }}>
                  <Label>DATA QUOTA</Label>
                  <T size={11} color={t.muted}>
                    {bytes(used)} / {u.quota} GB
                  </T>
                  <View
                    style={{
                      height: 4,
                      backgroundColor: t.raised,
                      borderRadius: 3,
                    }}
                  >
                    <View
                      style={{
                        width: `${pct}%`,
                        height: 4,
                        borderRadius: 3,
                        backgroundColor: pct >= 100 ? t.gold : t.accent,
                      }}
                    />
                  </View>
                </View>
                <Badge
                  text={u.enabled ? "Enabled" : "Paused"}
                  color={u.enabled ? t.mint : t.gold}
                  fill={u.enabled ? t.mintBg : t.raised}
                />
                <Row wrap gap={6}>
                  <Button
                    small
                    label="+50 MB"
                    icon="add-circle-outline"
                    onPress={() => quickTopUp(u.id, u.name, u.quota, 50)}
                  />
                  <Button
                    small
                    label="Reset"
                    icon="refresh-outline"
                    onPress={() => void quickReset(u.id, u.name, u.quota)}
                  />
                  <Button
                    small
                    label="Edit"
                    icon="create-outline"
                    onPress={() => show({ type: "user", id: u.id })}
                  />
                </Row>
              </Row>
            </Panel>
          </Reanimated.View>
        );
      }}
      ListEmptyComponent={
        <Empty
          title="No matching users"
          detail="Try a different username or add a new account."
        />
      }
    />
  );
}
export function PortalContent({ html }: { html: string }) {
  const t = useT();
  const out = safeHtml(html);
  if (Platform.OS === "web") {
    const css = `*{box-sizing:border-box}body{margin:0;padding:0;color:${t.text};font:13px/1.6 system-ui,sans-serif}h1,h2,h3{letter-spacing:-1px;line-height:1.3;margin:9px 0 7px}h1{font-size:28px}p{margin:0 0 8px;color:${t.muted}}section>p:first-child{color:${t.purple};font-size:9px;letter-spacing:1.8px;font-weight:700}`;
    return React.createElement("iframe", {
      title: "Rendered portal HTML",
      sandbox: "",
      srcDoc: `<!doctype html><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'"><style>${css}</style>${out}`,
      style: {
        width: "100%",
        height: 132,
        border: 0,
        background: "transparent",
      },
    });
  }
  return (
    <View style={{ gap: 6, paddingVertical: 8 }}>
      {(out.match(/<(h[123]|p|li|b|strong|em)>[\s\S]*?<\/\1>/gi) || [out]).map(
        (a, i) => (
          <T
            key={i}
            size={a.startsWith("<h") ? 23 : 12}
            weight={a.startsWith("<h") ? "bold" : "regular"}
          >
            {a.replace(/<[^>]*>/g, "")}
          </T>
        ),
      )}
    </View>
  );
}
export function Editor({ auth = false }: { auth?: boolean }) {
  const { s, set, notify, show, compact } = useApp(),
    t = useT();
  const original = auth ? s.python : s.html;
  const [draft, D] = useState(original),
    [err, E] = useState(""),
    [mobileTab, M] = useState("Editor"),
    [fieldsDraft, setFieldsDraft] = useState<PortalField[]>(
      () => s.portalFields || [],
    ),
    [newKey, setNewKey] = useState(""),
    [newLabel, setNewLabel] = useState(""),
    [newType, setNewType] = useState<"text" | "number">("text"),
    [newReq, setNewReq] = useState(true),
    [denialMsg, setDenialMsg] = useState(s.denialMessage || ""),
    [csvDraft, setCsvDraft] = useState(() =>
      directoryToCsv(s.directory || []),
    ),
    [whEnabled, setWhEnabled] = useState(!!s.webhook?.enabled),
    [whUrl, setWhUrl] = useState(s.webhook?.url || ""),
    [whSecret, setWhSecret] = useState(s.webhook?.secret || ""),
    [whFailOpen, setWhFailOpen] = useState(!!s.webhook?.failOpen);

  const parsedCsv = parseCsvDirectory(csvDraft);
  const dirty = auth
    ? original !== draft ||
      (s.denialMessage || "") !== denialMsg ||
      directoryToCsv(s.directory || []) !== csvDraft ||
      JSON.stringify(s.webhook || DEFAULT_WEBHOOK) !==
        JSON.stringify({
          enabled: whEnabled,
          url: whUrl.trim(),
          secret: whSecret,
          timeoutMs: s.webhook?.timeoutMs || 3000,
          failOpen: whFailOpen,
        })
    : original !== draft ||
      JSON.stringify(s.portalFields || []) !== JSON.stringify(fieldsDraft);

  const appendCondition = (snippet: string) => {
    const lines = draft.split("\n");
    const retIdx = lines.findIndex((l) => l.trim().startsWith("return "));
    if (retIdx >= 0) {
      lines[retIdx] = `${lines[retIdx].trimEnd()} and ${snippet}`;
      D(lines.join("\n"));
    } else {
      D(`${draft.trimEnd()}\n    return user.enabled and user.within_quota and ${snippet}`);
    }
    E("");
  };

  const addPortalField = () => {
    const kErr = fieldKeyError(newKey);
    if (kErr) {
      E(kErr);
      return;
    }
    const cleanKey = newKey.trim();
    if (fieldsDraft.some((f) => f.key.toLowerCase() === cleanKey.toLowerCase())) {
      E(`Field "${cleanKey}" already exists.`);
      return;
    }
    setFieldsDraft((prev) => [
      ...prev,
      {
        id: newId(),
        key: cleanKey,
        label: newLabel.trim() || cleanKey,
        placeholder: `Enter ${newLabel.trim() || cleanKey}`,
        type: newType,
        required: newReq,
      },
    ]);
    setNewKey("");
    setNewLabel("");
    E("");
  };

  const save = () => {
    try {
      if (!draft.trim()) throw Error("The editor cannot be empty.");
      if (draft.length > 24000)
        throw Error("Keep the template under 24,000 characters.");
      if (auth) {
        policyParts(draft);
        if (whEnabled && !/^https?:\/\/.+/.test(whUrl.trim())) {
          throw Error("Webhook URL must start with http:// or https://");
        }
        set((old) =>
          log(
            {
              ...old,
              python: draft,
              denialMessage: denialMsg.trim(),
              directory: parsedCsv,
              webhook: {
                enabled: whEnabled,
                url: whUrl.trim(),
                secret: whSecret,
                timeoutMs: old.webhook?.timeoutMs || 3000,
                failOpen: whFailOpen,
              },
            },
            "Validation & access policy saved",
            `Updated login rules (${parsedCsv.length} directory records${whEnabled ? ", webhook enabled" : ""}).`,
          ),
        );
      } else {
        if (
          !safeHtml(draft)
            .replace(/<[^>]*>/g, "")
            .trim()
        )
          throw Error("Add visible content using headings or paragraphs.");
        set((old) =>
          log(
            { ...old, html: draft, portalFields: fieldsDraft },
            "Portal template saved",
            `Updated welcome HTML and ${fieldsDraft.length} custom form field${fieldsDraft.length === 1 ? "" : "s"}.`,
          ),
        );
      }
      E("");
      notify("Changes saved to this workspace.");
    } catch (e: any) {
      E(e.message);
    }
  };
  return (
    <Shell>
      <PageHead
        title={auth ? "Authentication" : "Portal editor"}
        sub={
          auth
            ? "Define and test your local access policy."
            : "Customize the welcome page your guests see before signing in."
        }
        action={
          <Button
            kind="primary"
            label="Save changes"
            icon="checkmark-outline"
            disabled={!dirty}
            onPress={save}
          />
        }
      />
      {compact && (
        <View style={{ marginBottom: 12 }}>
          <Segments
            options={["Editor", "Preview"]}
            value={mobileTab}
            onChange={M}
          />
        </View>
      )}
      <View
        style={{
          flexDirection: compact ? "column" : "row",
          alignItems: "stretch",
          gap: 15,
        }}
      >
        {(!compact || mobileTab === "Editor") && (
          <Panel style={{ flex: 1.35, overflow: "hidden" }}>
            <Row
              style={{
                padding: 15,
                backgroundColor: t.raised,
                justifyContent: "space-between",
              }}
            >
              <Row>
                <I name="code-slash-outline" color={t.purple} />
                <T size={12} mono>
                  {auth ? "authorize.py" : "welcome.html"}
                </T>
              </Row>
              <Badge
                text={dirty ? "Unsaved" : "Saved"}
                color={dirty ? t.gold : t.mint}
                fill={dirty ? t.raised : t.mintBg}
              />
            </Row>
            <View
              style={{
                padding: 15,
                flexDirection: "row",
                gap: 12,
                backgroundColor: t.input,
                minHeight: 300,
              }}
            >
              <View style={{ paddingTop: 1 }}>
                {Array.from(
                  { length: Math.max(12, draft.split("\n").length) },
                  (_, i) => (
                    <T
                      key={i}
                      mono
                      color={t.faint}
                      size={11}
                      style={{ lineHeight: 22, textAlign: "right" }}
                    >
                      {i + 1}
                    </T>
                  ),
                )}
              </View>
              <TextInput
                accessibilityLabel={
                  auth ? "Python policy code" : "HTML template code"
                }
                value={draft}
                onChangeText={(v) => {
                  D(v);
                  E("");
                }}
                multiline
                autoCorrect={false}
                autoCapitalize="none"
                spellCheck={false}
                style={{
                  color: t.purple,
                  fontFamily: "monospace",
                  fontSize: 12,
                  lineHeight: 22,
                  flex: 1,
                  textAlignVertical: "top",
                  padding: 0,
                  minHeight: 290,
                }}
              />
            </View>
            <Row
              wrap
              style={{
                padding: 12,
                borderTopWidth: 1,
                borderColor: t.border,
                justifyContent: "space-between",
              }}
            >
              <T size={10} color={t.faint}>
                {auth ? "Python · restricted policy" : "HTML · safe content"} /
                UTF-8
              </T>
              <Click
                label="Restore default template"
                onPress={() => {
                  D(auth ? DEFAULT_PY : DEFAULT_HTML);
                  E("");
                  notify("Default restored in editor. Save to apply.");
                }}
                style={{ padding: 5 }}
              >
                <T size={11} color={t.purple}>
                  Restore default
                </T>
              </Click>
            </Row>
          </Panel>
        )}
        {(!compact || mobileTab === "Preview") && (
          <Panel style={{ flex: 1, padding: 19, gap: 14 }}>
            <Row style={{ justifyContent: "space-between" }}>
              <T weight="bold" size={14} style={{ flex: 1 }}>
                {auth ? "Policy inspector" : "Live preview"}
              </T>
              <I
                name={auth ? "shield-checkmark-outline" : "eye-outline"}
                size={17}
                color={t.purple}
              />
            </Row>
            {auth ? (
              <>
                <Label>REQUIRED CHECKS</Label>
                {[
                  "Username and password match",
                  "Account is enabled",
                  "Data quota has not been reached",
                ].map((line) => (
                  <Row key={line}>
                    <I
                      name="checkmark-circle-outline"
                      color={t.mint}
                      size={17}
                    />
                    <T size={12} style={{ flex: 1 }}>
                      {line}
                    </T>
                  </Row>
                ))}
                <Notice>
                  The policy interpreter supports boolean return values and the
                  documented conditions joined with and. Arbitrary Python is not
                  executed.
                </Notice>
                <Button
                  label="Test saved policy"
                  icon="flask-outline"
                  onPress={() => show({ type: "login" })}
                />
              </>
            ) : (
              <>
                <View
                  style={{
                    padding: 15,
                    paddingTop: 20,
                    borderColor: t.border,
                    borderWidth: 1,
                    borderRadius: 9,
                    backgroundColor: t.input,
                    gap: 7,
                  }}
                >
                  <View
                    style={{
                      width: 36,
                      height: 36,
                      backgroundColor: t.purpleBg,
                      borderRadius: 10,
                      alignItems: "center",
                      justifyContent: "center",
                      marginBottom: 8,
                    }}
                  >
                    <I name="wifi" color={t.purple} />
                  </View>
                  <PortalContent html={draft} />
                  {fieldsDraft.map((f) => (
                    <View
                      key={f.id}
                      style={{
                        borderWidth: 1,
                        borderColor: t.border,
                        backgroundColor: t.panel,
                        borderRadius: 7,
                        paddingHorizontal: 10,
                        paddingVertical: 8,
                      }}
                    >
                      <T size={11} color={t.faint}>
                        {f.label}
                        {f.required ? " *" : ""} ({f.key})
                      </T>
                    </View>
                  ))}
                  <Button
                    label="Open sign-in preview"
                    kind="primary"
                    icon="log-in-outline"
                    onPress={() => show({ type: "login" })}
                  />
                </View>
                <T size={10} color={t.faint}>
                  Preview updates live. Save to publish welcome content and
                  custom login fields.
                </T>
              </>
            )}
          </Panel>
        )}
      </View>
      {!!err && (
        <View style={{ marginTop: 14 }}>
          <Notice error>{err}</Notice>
        </View>
      )}
      {auth ? (
        <>
          <Panel style={{ padding: 20, marginTop: 17, gap: 12 }}>
            <Row style={{ flex: 1, minWidth: 0 }}>
              <I name="flash-outline" color={t.purple} />
              <T size={14} weight="bold" style={{ flex: 1 }}>
                Quick rule snippets &amp; custom denial message
              </T>
            </Row>
            <Row wrap gap={6}>
              {[
                ['Match directory', 'db.match("roll_no", user)'],
                ['In DB list', 'form.roll_no in db.roll_no'],
                ['Match user meta', 'form.roll_no == user.meta.roll_no'],
                ['Regex pattern', 'form.roll_no matches "^[A-Z0-9-]{3,16}$"'],
              ].map(([lbl, snip]) => (
                <Button
                  key={lbl}
                  small
                  icon="add"
                  label={lbl}
                  onPress={() => appendCondition(snip)}
                />
              ))}
            </Row>
            <Field
              label="Custom denial message (optional)"
              value={denialMsg}
              onChange={setDenialMsg}
              placeholder="e.g. Invalid Roll Number or unauthorized user."
              hint="Shown on the captive portal whenever a custom or database check denies sign-in."
            />
          </Panel>
          <Panel style={{ padding: 20, marginTop: 15, gap: 12 }}>
            <Row wrap style={{ justifyContent: "space-between", alignItems: "center" }}>
              <Row style={{ flex: 1, minWidth: 140 }}>
                <I name="server-outline" color={t.purple} />
                <T size={14} weight="bold" style={{ flex: 1 }}>
                  Local records directory (CSV database)
                </T>
              </Row>
              <Badge
                dot={false}
                text={`${parsedCsv.length} record${parsedCsv.length === 1 ? "" : "s"}`}
                fill={t.purpleBg}
                color={t.purple}
              />
            </Row>
            <Field
              label="CSV rows (first line = column names)"
              value={csvDraft}
              onChange={setCsvDraft}
              multi
              mono
              placeholder={"roll_no,username,department\nCS101,Sher,CSE"}
              hint='Use `form.<col> in db.<col>` or `db.match("<col>", user)` to verify against this offline table.'
            />
          </Panel>
          <Panel style={{ padding: 20, marginTop: 15, gap: 12 }}>
            <Row style={{ justifyContent: "space-between", alignItems: "center" }}>
              <Row style={{ flex: 1, minWidth: 0 }}>
                <I name="cloud-upload-outline" color={t.purple} />
                <T size={14} weight="bold" style={{ flex: 1 }}>
                  External HTTP webhook verification (optional)
                </T>
              </Row>
              <Switch
                accessibilityLabel="Enable external webhook"
                value={whEnabled}
                onValueChange={setWhEnabled}
                trackColor={{ true: t.accent, false: t.border }}
              />
            </Row>
            {whEnabled && (
              <>
                <Field
                  label="Verification endpoint URL"
                  value={whUrl}
                  onChange={setWhUrl}
                  mono
                  placeholder="https://api.example.com/portal/verify"
                  hint='Receives POST JSON {"username","ip","fields"} and expects {"allowed":true/false,"message":"..."}.'
                />
                <Field
                  label="Shared secret header (X-PortalForge-Secret)"
                  value={whSecret}
                  onChange={setWhSecret}
                  secure
                  placeholder="Optional verification token"
                />
                <Row style={{ justifyContent: "space-between" }}>
                  <View style={{ flex: 1 }}>
                    <T size={13} weight="semi">
                      Fail-open if server unreachable
                    </T>
                    <T size={11} color={t.muted}>
                      Allow login if upstream internet cannot reach your webhook.
                    </T>
                  </View>
                  <Switch
                    accessibilityLabel="Fail open webhook"
                    value={whFailOpen}
                    onValueChange={setWhFailOpen}
                    trackColor={{ true: t.accent, false: t.border }}
                  />
                </Row>
              </>
            )}
          </Panel>
        </>
      ) : (
        <Panel style={{ padding: 20, marginTop: 17, gap: 12 }}>
          <Row wrap style={{ justifyContent: "space-between", alignItems: "center" }}>
            <Row style={{ flex: 1, minWidth: 0 }}>
              <I name="list-outline" color={t.purple} />
              <T size={14} weight="bold" style={{ flex: 1 }}>
                Custom captive portal fields
              </T>
            </Row>
            <Badge
              dot={false}
              text={`${fieldsDraft.length} custom`}
              fill={t.purpleBg}
              color={t.purple}
            />
          </Row>
          <T size={12} color={t.muted}>
            Add extra inputs (such as roll_no or phone) rendered inside the
            captive login form for validation rules.
          </T>
          {fieldsDraft.map((f) => (
            <Row
              key={f.id}
              style={{
                padding: 10,
                borderRadius: 8,
                backgroundColor: t.input,
                borderWidth: 1,
                borderColor: t.border,
                justifyContent: "space-between",
              }}
            >
              <View style={{ flex: 1 }}>
                <T size={13} weight="semi">
                  {f.label} {f.required ? "*" : ""}
                </T>
                <T size={11} color={t.muted} mono>
                  form.{f.key} ({f.type})
                </T>
              </View>
              <IconBtn
                name="trash-outline"
                label={`Remove ${f.label}`}
                onPress={() =>
                  setFieldsDraft((prev) => prev.filter((x) => x.id !== f.id))
                }
              />
            </Row>
          ))}
          <Row wrap gap={8} style={{ alignItems: "flex-end" }}>
            <View style={{ flex: 1, minWidth: 120 }}>
              <Field
                label="Field key"
                value={newKey}
                onChange={setNewKey}
                mono
                placeholder="roll_no"
              />
            </View>
            <View style={{ flex: 1.2, minWidth: 140 }}>
              <Field
                label="Input label"
                value={newLabel}
                onChange={setNewLabel}
                placeholder="Roll Number"
              />
            </View>
          </Row>
          <Row wrap gap={10} style={{ justifyContent: "space-between" }}>
            <Segments
              options={["Text", "Number"]}
              value={newType === "number" ? "Number" : "Text"}
              onChange={(v: string) =>
                setNewType(v === "Number" ? "number" : "text")
              }
            />
            <Row gap={6}>
              <T size={12} color={t.muted}>
                Required
              </T>
              <Switch
                accessibilityLabel="Field required"
                value={newReq}
                onValueChange={setNewReq}
                trackColor={{ true: t.accent, false: t.border }}
              />
            </Row>
            <Button
              small
              icon="add-circle-outline"
              label="Add field"
              onPress={addPortalField}
            />
          </Row>
        </Panel>
      )}
      <Panel style={{ padding: 20, marginTop: 15, gap: 8 }}>
        <Row>
          <I
            name={auth ? "terminal-outline" : "book-outline"}
            color={t.purple}
          />
          <T size={14} weight="bold" style={{ flex: 1 }}>
            {auth ? "Policy reference" : "Template guide"}
          </T>
        </Row>
        <T size={12} color={t.muted}>
          {auth
            ? 'Supports user.enabled, user.within_quota, user.username == "...", user.bandwidth_mbps, form.<field> ==/!=/~=/matches "...", form.<field> == user.meta.<key>, form.<field> in db.<col>, and db.match("<col>", user) joined with and.'
            : "Use headings, paragraphs, lists, and inline emphasis to design your welcome message. Custom login inputs defined above are safely injected into the portal form alongside username and password."}
        </T>
      </Panel>
    </Shell>
  );
}
export const Portal = () => <Editor />;
export const Authentication = () => <Editor auth />;
export function Activity() {
  const { s, compact, refresh } = useApp(),
    t = useT();
  const [f, F] = useState("All events"),
    [r, R] = useState(false);
  const data = s.logs.filter(
    (l) =>
      f === "All events" ||
      l.kind ===
        (f === "Access" ? "access" : f === "Sessions" ? "session" : "config"),
  );
  return (
    <FlatList
      contentContainerStyle={{ padding: compact ? 17 : 27, paddingBottom: 40 }}
      data={data}
      keyExtractor={(l) => l.id}
      refreshControl={
        <RefreshControl
          refreshing={r}
          onRefresh={async () => {
            R(true);
            await refresh();
            R(false);
          }}
        />
      }
      ListHeaderComponent={
        <>
          <PageHead
            title="Activity log"
            sub="A local audit trail of session events, access decisions, and configuration changes."
          />
          <View style={{ marginBottom: 17 }}>
            <Segments
              options={["All events", "Access", "Sessions", "Configuration"]}
              value={f}
              onChange={F}
            />
          </View>
        </>
      }
      renderItem={({ item: l }) => (
        <Panel style={{ padding: 16, marginBottom: 9 }}>
          <Row gap={12} style={{ alignItems: "flex-start" }}>
            <View
              style={{
                width: 34,
                height: 34,
                alignItems: "center",
                justifyContent: "center",
                backgroundColor: l.kind === "access" ? t.mintBg : t.purpleBg,
                borderRadius: 9,
              }}
            >
              <I
                name={
                  l.kind === "access"
                    ? "shield-checkmark-outline"
                    : l.kind === "session"
                      ? "radio-outline"
                      : "options-outline"
                }
                color={l.kind === "access" ? t.mint : t.purple}
                size={17}
              />
            </View>
            <View style={{ flex: 1 }}>
              <T weight="semi" size={13}>
                {l.title}
              </T>
              <T color={t.muted} size={12}>
                {l.detail}
              </T>
              <T color={t.faint} size={10} style={{ marginTop: 6 }}>
                {new Date(l.at).toLocaleString()}
              </T>
            </View>
          </Row>
        </Panel>
      )}
      ListEmptyComponent={
        <Empty
          title="No events yet"
          detail="Matching activity will appear here."
        />
      }
    />
  );
}
export function Settings() {
  const { s, set, show, notify } = useApp(),
    t = useT();
  return (
    <Shell>
      <PageHead
        title="Workspace settings"
        sub="Personalize your console and review this environment’s capabilities."
      />
      <View style={{ gap: 15 }}>
        <Panel style={{ padding: 20, gap: 12 }}>
          <Row>
            <I name="color-palette-outline" color={t.purple} />
            <T size={16} weight="bold">
              Appearance
            </T>
          </Row>
          <T color={t.muted} size={12}>
            Choose a color theme for this workspace.
          </T>
          <Segments
            options={["Dark", "Light", "System"]}
            value={s.theme.charAt(0).toUpperCase() + s.theme.slice(1)}
            onChange={(v: string) => {
              set((a) => ({ ...a, theme: v.toLowerCase() as any }));
              notify("Workspace appearance updated.");
            }}
          />
        </Panel>
        <Panel style={{ padding: 20, gap: 14 }}>
          <Row>
            <I name="hardware-chip-outline" color={t.purple} />
            <T size={16} weight="bold">
              Network environment
            </T>
          </Row>
          {[
            [
              "Runtime",
              Platform.OS === "web"
                ? "Browser preview"
                : bridge
                  ? "Android native build"
                  : "Expo preview",
            ],
            [
              "Active engine",
              s.mode === "gateway"
                ? "Open Captive Gateway (Root)"
                : "Local Hotspot + Proxy (No Root)",
            ],
            ["Storage", "Local to this device"],
            [
              "Internet gateway",
              s.active
                ? s.nativeInfo?.upstream ||
                  (s.mode === "proxy" ? "App Proxy (:8888)" : "Active")
                : "Idle",
            ],
          ].map(([a, b]) => (
            <Row
              key={a}
              wrap
              style={{ justifyContent: "space-between", alignItems: "flex-start" }}
            >
              <T color={t.muted} size={12}>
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
          <Notice>
            Dual-Mode hotspot: on rooted devices, PortalForge creates an Open
            Wi-Fi captive network with automatic login prompts, NAT internet
            sharing, tc bandwidth shaping, and iptables data caps without
            touching Android’s saved hotspot settings. On non-rooted devices, it
            runs a local-only hotspot with an authenticated HTTP/HTTPS proxy
            (:8888) enforcing rate limits and data caps.
          </Notice>
        </Panel>
        <Panel style={{ padding: 20, gap: 12 }}>
          <T size={15} weight="bold">
            Access and traffic enforcement
          </T>
          <T size={12} color={t.muted}>
            Unauthenticated guests are blocked from internet access. Signing in
            through the captive portal unlocks internet sharing subject to each
            account’s Mbps rate limit, GB data cap, and Python access policy.
          </T>
          <Row wrap>
            <Button
              label="Session details"
              icon="radio-outline"
              onPress={() => show({ type: "session" })}
            />
            <Button
              label="About PortalForge"
              icon="information-circle-outline"
              onPress={() => show({ type: "about" })}
            />
          </Row>
        </Panel>
      </View>
    </Shell>
  );
}
