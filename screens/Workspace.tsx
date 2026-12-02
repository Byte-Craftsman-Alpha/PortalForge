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
} from "react-native";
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
} from "../components/ui";
import {
  log,
  bytes,
  usage,
  DEFAULT_HTML,
  DEFAULT_PY,
  policyParts,
  safeHtml,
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
      renderItem={({ item }) => (
        <View
          style={{
            backgroundColor: t.panel,
            borderColor: t.border,
            borderLeftWidth: 1,
            borderRightWidth: 1,
          }}
        >
          <DeviceRow d={item} full />
        </View>
      )}
      ListEmptyComponent={
        <Panel>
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
  const { s, compact, show, refresh } = useApp(),
    t = useT(),
    [q, Q] = useState(""),
    [r, R] = useState(false);
  const data = s.users.filter((u) =>
    (u.name + " " + u.display).toLowerCase().includes(q.toLowerCase()),
  );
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
        return (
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
                <View>
                  <T size={13} weight="bold">
                    {u.display || u.name}
                  </T>
                  <T size={11} color={t.muted}>
                    @{u.name}
                  </T>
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
                      width: `${Math.min(100, (used / (u.quota * 1024)) * 100)}%`,
                      height: 4,
                      borderRadius: 3,
                      backgroundColor: t.accent,
                    }}
                  />
                </View>
              </View>
              <Badge
                text={u.enabled ? "Enabled" : "Paused"}
                color={u.enabled ? t.mint : t.gold}
                fill={u.enabled ? t.mintBg : t.raised}
              />
              <Button
                small
                label="Edit"
                icon="create-outline"
                onPress={() => show({ type: "user", id: u.id })}
              />
            </Row>
          </Panel>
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
    [mobileTab, M] = useState("Editor");
  const dirty = original !== draft;
  const save = () => {
    try {
      if (!draft.trim()) throw Error("The editor cannot be empty.");
      if (draft.length > 24000)
        throw Error("Keep the template under 24,000 characters.");
      if (auth) policyParts(draft);
      else if (
        !safeHtml(draft)
          .replace(/<[^>]*>/g, "")
          .trim()
      )
        throw Error("Add visible content using headings or paragraphs.");
      set((old) =>
        log(
          { ...old, [auth ? "python" : "html"]: draft },
          auth ? "Authentication policy saved" : "Portal template saved",
          auth
            ? "The local access policy has been updated."
            : "Updated guest welcome content.",
        ),
      );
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
              <T weight="bold" size={14}>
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
                    <T size={12}>{line}</T>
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
                  <Button
                    label="Open sign-in preview"
                    kind="primary"
                    icon="log-in-outline"
                    onPress={() => show({ type: "login" })}
                  />
                </View>
                <T size={10} color={t.faint}>
                  Preview updates as you type. Save to publish to the local
                  portal.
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
      <Panel style={{ padding: 20, marginTop: 17, gap: 8 }}>
        <Row>
          <I
            name={auth ? "terminal-outline" : "book-outline"}
            color={t.purple}
          />
          <T size={14} weight="bold">
            {auth ? "Policy reference" : "Template guide"}
          </T>
        </Row>
        <T size={12} color={t.muted}>
          {auth
            ? 'Use user.enabled, user.within_quota, session.active, True, or False. Filter a username with user.username == "guest" or != "guest", and compare user.bandwidth_mbps with <, <=, >, or >=. Combine checks with and. Password and quota checks always apply.'
            : "Use headings, paragraphs, lists, and inline emphasis to design your welcome message. Scripts, remote resources, and custom form fields are removed. The secure username and password form is provided by PortalForge."}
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
            <Row key={a} style={{ justifyContent: "space-between" }}>
              <T color={t.muted} size={12}>
                {a}
              </T>
              <T size={12} weight="semi">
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
