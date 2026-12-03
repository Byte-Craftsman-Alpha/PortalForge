import React, { useEffect, useState, useRef, useCallback, useMemo } from "react";
import {
  View,
  Platform,
  useWindowDimensions,
  useColorScheme,
  ActivityIndicator,
  AppState,
} from "react-native";
import Reanimated, { FadeInDown, FadeOutDown } from "react-native-reanimated";
import { SafeAreaProvider, SafeAreaView } from "react-native-safe-area-context";
import { StatusBar } from "expo-status-bar";
import { useFonts } from "expo-font";
import Ionicons from "@expo/vector-icons/Ionicons";
import {
  NavigationContainer,
  createNavigationContainerRef,
  DarkTheme,
  DefaultTheme,
} from "@react-navigation/native";
import { createBottomTabNavigator } from "@react-navigation/bottom-tabs";
import AsyncStorage from "@react-native-async-storage/async-storage";
import { initial, Model, log, Device, DEFAULT_WEBHOOK } from "./lib/model";
import { Ctx, Page, pageIcons, pageNames, Dialog, useApp } from "./lib/context";
import { bridge, config } from "./lib/bridge";
import {
  T,
  I,
  Row,
  Brand,
  Panel,
  Button,
  Click,
  Badge,
  Dot,
  IconBtn,
  Label,
  Theme,
  dark,
  light,
  useT,
} from "./components/ui";
import Overview from "./screens/Overview";
import {
  Devices,
  Users,
  Portal,
  Authentication,
  Activity,
  Settings,
} from "./screens/Workspace";
import { Dialogs } from "./components/Dialogs";
const Tabs = createBottomTabNavigator(),
  ref = createNavigationContainerRef<any>();
const screens: Record<Page, React.ComponentType<any>> = {
  Overview,
  Devices,
  Users,
  Portal,
  Authentication,
  Activity,
  Settings,
};
const KEY = "portalforge.workspace.v3";
function Side({ page }: { page: Page }) {
  const { s, go, show } = useApp(),
    t = useT();
  const item = (v: Page) => (
    <Click
      key={v}
      label={pageNames[v]}
      onPress={() => go(v)}
      style={{
        borderRadius: 7,
        backgroundColor: page === v ? t.purpleBg : "transparent",
        paddingHorizontal: 13,
        paddingVertical: 11,
      }}
    >
      <Row gap={12}>
        <I
          name={v === "Overview" && page === v ? "grid" : pageIcons[v]}
          size={17}
          color={page === v ? t.purple : t.muted}
        />
        <T
          size={13}
          weight={page === v ? "bold" : "semi"}
          color={page === v ? t.purple : t.muted}
          style={{ flex: 1 }}
        >
          {v === "Devices" ? "Devices" : pageNames[v]}
        </T>
        {v === "Devices" && (
          <View
            style={{
              paddingHorizontal: 6,
              paddingVertical: 1,
              borderRadius: 4,
              backgroundColor: t.raised,
            }}
          >
            <T size={9} color={t.muted}>
              {s.active ? s.devices.filter((d) => d.connected).length : 0}
            </T>
          </View>
        )}
      </Row>
    </Click>
  );
  return (
    <View
      style={{
        width: 218,
        backgroundColor: t.side,
        borderRightWidth: 1,
        borderColor: t.border,
        paddingTop: 25,
        paddingHorizontal: 13,
        paddingBottom: 16,
      }}
    >
      <View style={{ paddingHorizontal: 11, marginBottom: 37 }}>
        <Brand />
      </View>
      <View style={{ paddingHorizontal: 13, marginBottom: 10 }}>
        <Label>WORKSPACE</Label>
      </View>
      <View style={{ gap: 3 }}>
        {(["Overview", "Devices", "Users"] as Page[]).map(item)}
      </View>
      <View style={{ paddingHorizontal: 13, marginTop: 30, marginBottom: 10 }}>
        <Label>CONFIGURATION</Label>
      </View>
      <View style={{ gap: 3 }}>
        {(["Portal", "Authentication", "Activity"] as Page[]).map(item)}
      </View>
      <View style={{ flex: 1, minHeight: 20 }} />
      <View style={{ paddingHorizontal: 8, marginBottom: 18 }}>
        <Row gap={8}>
          <View
            style={{
              width: 27,
              height: 27,
              borderRadius: 7,
              borderWidth: 1,
              borderColor: t.border,
              justifyContent: "center",
              alignItems: "center",
            }}
          >
            <I name="terminal-outline" size={14} color={t.muted} />
          </View>
          <View>
            <T size={10} weight="semi" color={t.muted}>
              Local workspace
            </T>
            <Row gap={5}>
              <Dot color={t.mint} size={4} />
              <T size={9} color={t.faint}>
                Storage online
              </T>
            </Row>
          </View>
        </Row>
      </View>
      {item("Settings")}
      <View
        style={{
          height: 1,
          backgroundColor: t.border,
          marginTop: 13,
          marginBottom: 14,
        }}
      />
      <Click
        label="Administrator profile"
        onPress={() => show({ type: "profile" })}
        style={{ paddingHorizontal: 6, paddingVertical: 4, borderRadius: 8 }}
      >
        <Row gap={10}>
          <View
            style={{
              height: 34,
              width: 34,
              backgroundColor: t.purpleBg,
              borderWidth: 1,
              borderColor: t.bg === "#0e1017" ? "#51435f" : "#d8cbe8",
              borderRadius: 12,
              alignItems: "center",
              justifyContent: "center",
            }}
          >
            <T size={12} color={t.purple} weight="bold">
              AD
            </T>
          </View>
          <View style={{ flex: 1 }}>
            <T size={12} weight="bold">
              Local admin
            </T>
            <T size={10} color={t.faint}>
              Administrator
            </T>
          </View>
          <I name="chevron-expand" size={14} />
        </Row>
      </Click>
    </View>
  );
}
function Header({ page }: { page: Page }) {
  const { s, set, show, wide, compact } = useApp(),
    t = useT(),
    narrow = useWindowDimensions().width < 365;
  return (
    <Row
      style={{
        justifyContent: "space-between",
        paddingHorizontal: compact ? 15 : 27,
        height: 58,
        borderBottomWidth: 1,
        borderColor: t.border,
        backgroundColor: t.bg,
      }}
    >
      {wide ? (
        <Row gap={11}>
          <I name="albums-outline" size={14} color={t.faint} />
          <T size={11} color={t.muted}>
            Workspace
          </T>
          <T size={12} color={t.faint}>
            /
          </T>
          <T size={11} weight="semi">
            {pageNames[page]}
          </T>
        </Row>
      ) : (
        <Brand compact={narrow} />
      )}
      <Row gap={8}>
        <Click
          label="Environment information"
          onPress={() => show({ type: "session" })}
          style={{
            borderWidth: 1,
            borderColor: t.border,
            backgroundColor: t.panel,
            paddingHorizontal: 8,
            paddingVertical: 4,
            borderRadius: 5,
          }}
        >
          <Row gap={6}>
            <Dot size={5} color={s.active ? t.mint : t.muted} />
            <T size={10} color={t.muted}>
              {s.mode === "gateway" ? "Open gateway" : "Local + Proxy"}
            </T>
          </Row>
        </Click>
        <View
          style={{
            height: 17,
            width: 1,
            backgroundColor: t.border,
            marginHorizontal: 2,
          }}
        />
        <IconBtn
          name={t === dark ? "sunny-outline" : "moon-outline"}
          label="Toggle color theme"
          onPress={() =>
            set((a) => ({ ...a, theme: t === dark ? "light" : "dark" }))
          }
        />
        <View>
          <IconBtn
            name="notifications-outline"
            label="Open notifications"
            onPress={() => show({ type: "notifications" })}
          />
          <View
            pointerEvents="none"
            style={{
              position: "absolute",
              right: 9,
              top: 7,
              width: 5,
              height: 5,
              borderRadius: 3,
              backgroundColor: t.accent,
              borderWidth: 1,
              borderColor: t.bg,
            }}
          />
        </View>
      </Row>
    </Row>
  );
}
function MobileBar({ page }: { page: Page }) {
  const { go, show } = useApp(),
    t = useT();
  return (
    <Row
      style={{
        justifyContent: "space-around",
        backgroundColor: t.side,
        borderTopWidth: 1,
        borderColor: t.border,
        paddingVertical: 5,
      }}
      gap={0}
    >
      {(["Overview", "Devices", "Users", "Portal", "More"] as const).map(
        (n) => (
          <Click
            key={n}
            label={n === "Portal" ? "Portal editor" : n}
            onPress={() => (n === "More" ? show({ type: "more" }) : go(n))}
            style={{
              alignItems: "center",
              flex: 1,
              gap: 2,
              paddingVertical: 5,
              borderRadius: 6,
            }}
          >
            <I
              name={n === "More" ? "ellipsis-horizontal" : pageIcons[n]}
              size={20}
              color={page === n ? t.purple : t.faint}
            />
            <T size={9} weight="semi" color={page === n ? t.purple : t.faint}>
              {n === "Portal" ? "Editor" : n}
            </T>
          </Click>
        ),
      )}
    </Row>
  );
}
function Root() {
  const [fonts, error] = useFonts({
    ...Ionicons.font,
    Manrope: require("./assets/fonts/Manrope-Regular.ttf"),
    ManropeSemi: require("./assets/fonts/Manrope-SemiBold.ttf"),
    ManropeBold: require("./assets/fonts/Manrope-Bold.ttf"),
  });
  const [s, set] = useState<Model | null>(null),
    [page, PageSet] = useState<Page>("Overview"),
    [modal, show] = useState<Dialog | null>(null),
    [toast, Toast] = useState(""),
    [loadError, LoadError] = useState("");
  const { width } = useWindowDimensions(),
    scheme = useColorScheme(),
    wide = width >= 1050,
    compact = width < 760;
  const toastTimer = useRef<any>(null),
    stateRef = useRef<Model | null>(null),
    persistRef = useRef<Promise<void>>(Promise.resolve());
  stateRef.current = s;
  const notify = useCallback((m: string) => {
    Toast(m);
    clearTimeout(toastTimer.current);
    toastTimer.current = setTimeout(() => Toast(""), 3500);
  }, []);
  useEffect(() => {
    let alive = true;
    (async () => {
      try {
        const raw = await AsyncStorage.getItem(KEY);
        let v: any = raw ? JSON.parse(raw) : initial();
        if (
          !v ||
          (v.version !== 3 && v.version !== 4) ||
          !Array.isArray(v.devices) ||
          !Array.isArray(v.users)
        ) {
          throw Error("Incompatible saved workspace");
        }
        if (v.version === 3 || v.mode === "sandbox" || v.mode === "android") {
          v = {
            ...initial(),
            theme: v.theme || "dark",
            html: v.html || initial().html,
            python: v.python || initial().python,
            users: v.users.filter((u: any) => u.customPassword),
            mode: "gateway",
          };
        }
        v = {
          portalFields: [],
          directory: [],
          denialMessage: "",
          webhook: DEFAULT_WEBHOOK,
          ...v,
        };
        if (!bridge || !(await bridge.isActive())) {
          v = { ...v, active: false, devices: [], nativeInfo: undefined };
        } else {
          v = { ...v, active: true, nativeInfo: await bridge.details() };
        }
        if (alive) set(v);
      } catch {
        if (alive) {
          set(initial());
          LoadError("Saved workspace could not be read. A fresh workspace is open.");
        }
      }
    })();
    return () => {
      alive = false;
    };
  }, []);
  useEffect(() => {
    if (!s) return;
    const timer = setTimeout(() => {
      const raw = JSON.stringify({ ...s, nativeInfo: undefined });
      persistRef.current = persistRef.current
        .then(() => AsyncStorage.setItem(KEY, raw))
        .catch(() =>
          notify("Local storage is unavailable. Changes will not persist."),
        );
    }, 200);
    return () => clearTimeout(timer);
  }, [s, notify]);
  const refresh = useCallback(async () => {
    const a = stateRef.current;
    if (a?.active && bridge) {
      try {
        const snap = JSON.parse(await bridge.snapshot());
        const normalizedDevices: Device[] = (snap.devices || []).map((d: any) => ({
          ...d,
          used: (Number(d.used) || 0) / 1048576,
        }));
        const totalDown = normalizedDevices.reduce(
          (r: number, d: Device) => r + d.down,
          0,
        );
        const totalUp = normalizedDevices.reduce(
          (r: number, d: Device) => r + d.up,
          0,
        );
        set((v) =>
          v
            ? {
                ...v,
                active: !!snap.active,
                devices: snap.active ? normalizedDevices : [],
                nativeInfo: snap.active ? v.nativeInfo : undefined,
                usageMB: Object.fromEntries(
                  v.users.map((u) => [
                    u.id,
                    (snap.usage?.[u.name] || 0) / 1048576,
                  ]),
                ),
                samples: snap.active
                  ? [
                      ...v.samples.slice(-180),
                      {
                        t: Date.now(),
                        d: totalDown,
                        u: totalUp,
                      },
                    ]
                  : v.samples,
              }
            : v,
        );
      } catch {
        notify("Unable to read the native hotspot status.");
      }
    } else {
      await new Promise((r) => setTimeout(r, 200));
    }
  }, [notify]);
  useEffect(() => {
    if (!s?.active) return;
    const timer = setInterval(() => {
      void refresh();
    }, 3000);
    return () => clearInterval(timer);
  }, [s?.active, refresh]);
  const cfg = s
    ? `${s.html}|${s.python}|${s.denialMessage || ""}|${JSON.stringify(s.portalFields || [])}|${JSON.stringify(s.directory || [])}|${JSON.stringify(s.webhook || {})}|${JSON.stringify(s.users)}`
    : "";
  useEffect(() => {
    const v = stateRef.current;
    if (v?.active && bridge)
      bridge
        .configure(config(v))
        .catch(() =>
          notify("The physical portal could not apply this configuration."),
        );
  }, [cfg, s?.mode, s?.active, notify]);
  useEffect(() => {
    if (loadError) notify(loadError);
  }, [loadError, notify]);
  const t =
    s?.theme === "light" || (s?.theme === "system" && scheme === "light")
      ? light
      : dark;
  const go = useCallback((p: Page) => {
    if (ref.isReady()) ref.navigate(p);
    PageSet(p);
  }, []);
  const ctxValue = useMemo(
    () => ({
      s: s as Model,
      set: set as React.Dispatch<React.SetStateAction<Model>>,
      modal,
      show,
      go,
      notify,
      wide,
      compact,
      refresh,
    }),
    [s, modal, go, notify, wide, compact, refresh],
  );
  if ((!fonts && !error) || !s)
    return (
      <View
        style={{
          flex: 1,
          backgroundColor: dark.bg,
          alignItems: "center",
          justifyContent: "center",
        }}
      >
        <ActivityIndicator color={dark.purple} />
      </View>
    );
  return (
    <Theme.Provider value={t}>
      <Ctx.Provider value={ctxValue}>
        <SafeAreaView style={{ flex: 1, backgroundColor: t.bg }}>
          <StatusBar style={t === dark ? "light" : "dark"} />
          <View style={{ flex: 1, flexDirection: "row" }}>
            {wide && <Side page={page} />}
            <View style={{ flex: 1, minWidth: 0 }}>
              <Header page={page} />
              <NavigationContainer
                ref={ref}
                onStateChange={(state) => {
                  if (state) PageSet(state.routes[state.index].name as Page);
                }}
                theme={{
                  ...(t === dark ? DarkTheme : DefaultTheme),
                  colors: {
                    ...(t === dark ? DarkTheme : DefaultTheme).colors,
                    background: t.bg,
                    card: t.panel,
                    text: t.text,
                    border: t.border,
                    primary: t.purple,
                  },
                }}
              >
                <Tabs.Navigator
                  initialRouteName="Overview"
                  tabBar={() => null}
                  screenOptions={{
                    headerShown: false,
                    lazy: true,
                    sceneStyle: { backgroundColor: t.bg },
                    animation: "fade",
                  }}
                >
                  {(Object.keys(screens) as Page[]).map((n) => (
                    <Tabs.Screen key={n} name={n} component={screens[n]} />
                  ))}
                </Tabs.Navigator>
              </NavigationContainer>
              {!wide && <MobileBar page={page} />}
            </View>
          </View>
          <Dialogs />
          {!!toast && (
            <Reanimated.View
              entering={FadeInDown.duration(160)}
              exiting={FadeOutDown.duration(140)}
              pointerEvents="none"
              style={{
                position: "absolute",
                bottom: wide ? 24 : 75,
                left: 16,
                right: 16,
                alignItems: "center",
              }}
            >
              <Panel
                style={{
                  paddingVertical: 11,
                  paddingHorizontal: 16,
                  backgroundColor: t.raised,
                  maxWidth: 500,
                  shadowColor: "#000",
                  shadowRadius: 12,
                  shadowOpacity: 0.2,
                }}
              >
                <Row>
                  <I name="checkmark-circle-outline" color={t.mint} />
                  <T size={12} style={{ flexShrink: 1 }}>
                    {toast}
                  </T>
                </Row>
              </Panel>
            </Reanimated.View>
          )}
        </SafeAreaView>
      </Ctx.Provider>
    </Theme.Provider>
  );
}
export default function App() {
  return (
    <SafeAreaProvider>
      <Root />
    </SafeAreaProvider>
  );
}
