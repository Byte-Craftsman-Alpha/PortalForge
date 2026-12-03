import React, { useState, useEffect } from "react";
import {
  View,
  FlatList,
  RefreshControl,
  useWindowDimensions,
  Pressable,
} from "react-native";
import { LinearGradient } from "expo-linear-gradient";
import { useApp } from "../lib/context";
import { Device, bytes, duration } from "../lib/model";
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
  Label,
  UptimeText,
} from "../components/ui";
import { Terrain, TrafficChart, Donut, Spark } from "../components/charts";
export function PageHead({ title, sub, action }: any) {
  const t = useT(),
    { compact } = useApp();
  return (
    <Row
      gap={14}
      style={{
        justifyContent: "space-between",
        alignItems: "center",
        marginBottom: 21,
        flexWrap: compact ? "wrap" : "nowrap",
      }}
    >
      <View style={{ flex: 1, minWidth: 200 }}>
        <T
          size={compact ? 26 : 30}
          weight="bold"
          style={{ letterSpacing: -1.25, lineHeight: 42 }}
        >
          {title}
        </T>
        <T size={13} color={t.muted} style={{ marginTop: 2 }}>
          {sub}
        </T>
      </View>
      {action}
    </Row>
  );
}
export function Status({
  auth,
  connected = true,
}: {
  auth: boolean;
  connected?: boolean;
}) {
  const t = useT();
  return (
    <Badge
      text={!connected ? "Offline" : auth ? "Authenticated" : "Awaiting login"}
      color={!connected ? t.muted : auth ? t.mint : t.gold}
      fill={
        !connected
          ? t.raised
          : auth
            ? t.mintBg
            : t.bg === "#0e1017"
              ? "#342f26"
              : "#f5eedf"
      }
    />
  );
}
export const DeviceRow = React.memo(function DeviceRow({
  d,
  full = false,
}: {
  d: Device;
  full?: boolean;
}) {
  const { show, compact, wide } = useApp();
  const t = useT();
  return (
    <Click
      label={`Inspect ${d.name}`}
      onPress={() => show({ type: "device", id: d.id })}
      style={{
        borderTopWidth: 1,
        borderTopColor: t.border,
        paddingHorizontal: compact ? 15 : 20,
        paddingVertical: 12,
      }}
    >
      <Row gap={10}>
        <Row gap={11} style={{ flex: compact ? 1 : 2.1, minWidth: 115 }}>
          <View
            style={{
              width: 32,
              height: 34,
              borderRadius: 7,
              backgroundColor: t.raised,
              alignItems: "center",
              justifyContent: "center",
            }}
          >
            <I name={d.kind} size={20} color={t.muted} />
          </View>
          <View style={{ flex: 1 }}>
            <T size={12} weight="semi">
              {d.name}
            </T>
            <T size={10} color={t.faint} mono>
              {d.ip}
            </T>
          </View>
        </Row>
        {!compact && (
          <View style={{ flex: 1.25 }}>
            <T size={12} color={t.muted}>
              {d.user || "—"}
            </T>
          </View>
        )}
        <View
          style={
            compact
              ? { flexShrink: 0, alignItems: "flex-end" }
              : { flex: 1.4 }
          }
        >
          <Status auth={!!d.user} connected={d.connected} />
        </View>
        {!compact && (
          <View style={{ flex: 0.9 }}>
            <T size={12}>{bytes(d.used)}</T>
          </View>
        )}
        {wide && (
          <View style={{ flex: 1, alignItems: "flex-start" }}>
            <Spark
              values={d.history}
              color={d.user ? t.purple : t.faint}
              width={62}
              height={20}
              fill={false}
            />
          </View>
        )}
        <I name="chevron-forward" size={14} color={t.faint} />
      </Row>
    </Click>
  );
});
export function TableHead() {
  const t = useT(),
    { compact, wide } = useApp();
  return (
    <Row
      gap={10}
      style={{
        backgroundColor: t.input,
        paddingHorizontal: compact ? 15 : 20,
        paddingVertical: 8,
        borderTopWidth: 1,
        borderColor: t.border,
      }}
    >
      {compact ? (
        <>
          <View style={{ flex: 1, minWidth: 115 }}>
            <T
              size={8}
              weight="bold"
              color={t.faint}
              style={{ letterSpacing: 1.1 }}
            >
              DEVICE
            </T>
          </View>
          <View style={{ flexShrink: 0, alignItems: "flex-end" }}>
            <T
              size={8}
              weight="bold"
              color={t.faint}
              style={{ letterSpacing: 1.1 }}
            >
              ACCESS STATUS
            </T>
          </View>
        </>
      ) : (
        [
          ["DEVICE", 2.1],
          ["USERNAME", 1.25],
          ["ACCESS STATUS", 1.4],
          ["TRANSFER", 0.9],
          ...(wide ? [["TRAFFIC", 1]] : []),
        ].map(([name, flex]) => (
          <View
            key={String(name)}
            style={{ flex: Number(flex), minWidth: name === "DEVICE" ? 115 : 0 }}
          >
            <T
              size={8}
              weight="bold"
              color={t.faint}
              style={{ letterSpacing: 1.1 }}
            >
              {name}
            </T>
          </View>
        ))
      )}
      <View style={{ width: 14 }} />
    </Row>
  );
}
export const Metrics = React.memo(function Metrics() {
  const { s, compact } = useApp(),
    t = useT();
  const ds = s.devices.filter((d) => d.connected && s.active);
  const down = ds.reduce((a, d) => a + d.down, 0),
    up = ds.reduce((a, d) => a + d.up, 0),
    total = s.devices.reduce((a, d) => a + d.used, 0);
  const downSeries =
    s.active && s.samples.length > 1
      ? s.samples.slice(-24).map((x) => x.d)
      : Array(24).fill(0);
  const upSeries =
    s.active && s.samples.length > 1
      ? s.samples.slice(-24).map((x) => x.u)
      : Array(24).fill(0);
  const devSeries = [...Array(23).fill(0), ds.length];
  const vals = [
    {
      label: "Connected devices",
      icon: "laptop-outline",
      v: String(ds.length),
      unit: "",
      color: t.purple,
      bg: t.purpleBg,
      sub: "On this network",
      arr: devSeries,
    },
    {
      label: "Download speed",
      icon: "arrow-down-outline",
      v: down.toFixed(1),
      unit: "Mbps",
      color: t.mint,
      bg: t.mintBg,
      sub: "Current throughput",
      arr: downSeries,
    },
    {
      label: "Upload speed",
      icon: "arrow-up-outline",
      v: up.toFixed(1),
      unit: "Mbps",
      color: t.blue,
      bg: t.bg === "#0e1017" ? "#252d40" : "#eaf0fa",
      sub: "Current throughput",
      arr: upSeries,
    },
    {
      label: "Total transfer",
      icon: "layers-outline",
      v: bytes(total).split(" ")[0],
      unit: bytes(total).split(" ")[1],
      color: t.gold,
      bg: t.bg === "#0e1017" ? "#35302b" : "#f4eee3",
      sub: "This session",
      arr: downSeries.map((v, idx) => v + (upSeries[idx] || 0)),
    },
  ];
  return (
    <View style={{ flexDirection: "row", gap: 12, flexWrap: "wrap" }}>
      {vals.map((v, i) => (
        <Panel
          key={v.label}
          style={{
            flex: 1,
            minWidth: compact ? "44%" : 0,
            paddingHorizontal: compact ? 13 : 16,
            paddingVertical: 14,
            overflow: "hidden",
          }}
        >
          <Row gap={8}>
            <View
              style={{
                width: 27,
                height: 27,
                alignItems: "center",
                justifyContent: "center",
                borderRadius: 7,
                backgroundColor: v.bg,
              }}
            >
              <I name={v.icon} size={15} color={v.color} />
            </View>
            <T size={11} color={t.muted} weight="semi" style={{ flex: 1 }}>
              {v.label}
            </T>
          </Row>
          <Row
            style={{
              justifyContent: "space-between",
              marginTop: 10,
              alignItems: "flex-end",
            }}
            gap={2}
          >
            <Row gap={5} style={{ alignItems: "baseline" }}>
              <T
                size={compact ? 25 : 28}
                weight="semi"
                style={{ letterSpacing: -1.4, lineHeight: 35 }}
              >
                {v.v}
              </T>
              {v.unit && (
                <T size={11} color={t.muted}>
                  {v.unit}
                </T>
              )}
            </Row>
            <Spark
              values={s.active ? v.arr : Array(24).fill(0)}
              color={v.color}
              width={compact ? 40 : 62}
              height={27}
            />
          </Row>
          <T size={10} color={t.faint} style={{ marginTop: 3 }}>
            {v.sub}
          </T>
        </Panel>
      ))}
    </View>
  );
});
export const Hero = React.memo(function Hero() {
  const { s, show, compact } = useApp();
  const active = s.active;
  return (
    <View
      style={{
        borderRadius: 12,
        overflow: "hidden",
        borderWidth: 1,
        borderColor: "#454054",
        backgroundColor: "#242538",
      }}
    >
      <LinearGradient
        colors={["#242538", "#27263c", "#332a47"]}
        start={{ x: 0, y: 0.5 }}
        end={{ x: 1, y: 0.5 }}
        style={{
          paddingHorizontal: compact ? 18 : 23,
          paddingVertical: 18,
          minHeight: compact ? 173 : 150,
          justifyContent: "space-between",
        }}
      >
        <View
          pointerEvents="none"
          style={{
            position: "absolute",
            right: 0,
            top: 0,
            bottom: 0,
            width: compact ? "63%" : "56%",
            opacity: compact ? 0.65 : 1,
          }}
        >
          <Terrain />
        </View>
        <Row style={{ justifyContent: "space-between" }}>
          <Row gap={7}>
            <I name="radio-outline" size={15} color="#c8b4fc" />
            <T
              size={9}
              weight="bold"
              color="#c8b4ed"
              style={{ letterSpacing: 1.8 }}
            >
              HOTSPOT SESSION
            </T>
          </Row>
          <Click
            label="Manage session"
            onPress={() => show({ type: "session" })}
            style={{
              width: 30,
              height: 26,
              alignItems: "center",
              justifyContent: "center",
              borderWidth: 1,
              borderColor: "#675b78",
              backgroundColor: "#302a42",
              borderRadius: 6,
            }}
          >
            <I name="ellipsis-horizontal" size={16} color="#d0c2e5" />
          </Click>
        </Row>
        <Row gap={12} wrap style={{ marginTop: 6 }}>
          <T
            size={compact ? 26 : 30}
            color="#f2f0fa"
            weight="semi"
            style={{ letterSpacing: -0.9, maxWidth: "100%" }}
          >
            {s.name}
          </T>
          <View>
            <Badge
              text={active ? "Active" : "Stopped"}
              color={active ? "#90e8c5" : "#c4bbd7"}
              fill={active ? "#293e3b" : "#383241"}
            />
          </View>
        </Row>
        <Row gap={7} wrap style={{ marginTop: 3 }}>
          <I name="wifi-outline" size={14} color="#bbb6cc" />
          <T size={11} color="#c2bed2">
            {s.mode === "gateway"
              ? "Open captive Wi-Fi"
              : "Local Wi-Fi + Proxy"}
          </T>
          <Dot size={3} color="#827991" />
          <T size={11} mono color="#c2bed2">
            {s.nativeInfo?.ssid || "Offline"}
          </T>
        </Row>
        <Row gap={compact ? 14 : 23} wrap style={{ marginTop: 17 }}>
          <Row gap={7}>
            <I name="time-outline" size={13} color="#aaa3bd" />
            <UptimeText
              since={s.since}
              active={active}
              prefix="Uptime  "
              fallback="Uptime  —"
              size={10}
              color="#c3bdd1"
            />
          </Row>
          {[
            ["cellular-outline", s.band],
            [
              "shield-checkmark-outline",
              s.nativeInfo?.security === "open"
                ? "Open Wi-Fi (Captive)"
                : s.mode === "gateway"
                  ? "Open Wi-Fi"
                  : "WPA2 + Proxy",
            ],
          ].map(([i, v]) => (
            <Row
              gap={7}
              key={i}
              style={{
                borderLeftWidth: 1,
                borderColor: "#4b465a",
                paddingLeft: compact ? 12 : 20,
              }}
            >
              <I name={i} size={13} color="#aaa3bd" />
              <T size={10} color="#c3bdd1">
                {v}
              </T>
            </Row>
          ))}
        </Row>
      </LinearGradient>
    </View>
  );
});
export const Charts = React.memo(function Charts() {
  const { s, compact, show } = useApp(),
    t = useT();
  const [range, setRange] = useState(30),
    [open, setOpen] = useState(false);
  const ds = s.devices.filter((d) => d.connected && s.active),
    a = ds.filter((d) => d.user).length;
  return (
    <View style={{ flexDirection: compact ? "column" : "row", gap: 14 }}>
      <Panel style={{ flex: 1.93, padding: 18, zIndex: 2 }}>
        <Row style={{ justifyContent: "space-between" }}>
          <Row gap={9} style={{ flex: 1, minWidth: 0 }}>
            <T size={16} weight="bold" style={{ flexShrink: 1 }}>
              Network traffic
            </T>
            <Badge
              text={s.active ? "Live" : "Paused"}
              color={s.active ? t.mint : t.muted}
              fill={s.active ? t.mintBg : t.raised}
            />
          </Row>
          <View style={{ zIndex: 3 }}>
            <Click
              label="Select traffic time range"
              onPress={() => setOpen(!open)}
              style={{
                borderWidth: 1,
                borderColor: t.border,
                paddingHorizontal: 9,
                paddingVertical: 5,
                borderRadius: 6,
              }}
            >
              <Row gap={7}>
                <T size={10} color={t.muted}>
                  Last {range} min
                </T>
                <I name="chevron-down" size={11} />
              </Row>
            </Click>
            {open && (
              <Panel
                style={{
                  position: "absolute",
                  right: 0,
                  top: 32,
                  width: 118,
                  zIndex: 9,
                  padding: 4,
                  backgroundColor: t.raised,
                }}
              >
                {[5, 15, 30].map((n) => (
                  <Click
                    key={n}
                    label={`Last ${n} minutes`}
                    onPress={() => {
                      setRange(n);
                      setOpen(false);
                    }}
                    style={{ padding: 8, borderRadius: 4 }}
                  >
                    <T size={11} color={n === range ? t.purple : t.text}>
                      Last {n} minutes
                    </T>
                  </Click>
                ))}
              </Panel>
            )}
          </View>
        </Row>
        <T size={10} color={t.faint} style={{ marginTop: 5 }}>
          Bandwidth usage · Mbps
        </T>
        <TrafficChart samples={s.samples} range={range} />
        <Row gap={15} style={{ marginTop: 12, marginLeft: 2 }}>
          {[
            ["Download", t.purple],
            ["Upload", t.mint],
          ].map(([v, c]) => (
            <Row key={v} gap={6}>
              <View
                style={{
                  width: 13,
                  height: 3,
                  borderRadius: 2,
                  backgroundColor: c,
                }}
              />
              <T size={10} color={t.muted}>
                {v}
              </T>
            </Row>
          ))}
        </Row>
      </Panel>
      <Panel style={{ flex: 1, padding: 18 }}>
        <Row style={{ justifyContent: "space-between" }}>
          <T size={16} weight="bold" style={{ flex: 1 }}>
            Access overview
          </T>
          <I name="shield-checkmark-outline" size={17} color={t.faint} />
        </Row>
        <View style={{ marginVertical: 9 }}>
          <Donut auth={a} total={ds.length} />
        </View>
        <View style={{ gap: 8 }}>
          {[
            ["Authenticated", a, t.accent],
            ["Awaiting login", ds.length - a, t.mint],
          ].map(([name, n, c]) => (
            <Row key={String(name)} style={{ justifyContent: "space-between" }}>
              <Row gap={7}>
                <Dot color={c} size={7} />
                <T size={11} color={t.muted}>
                  {name}
                </T>
              </Row>
              <Row gap={10}>
                <T size={11} weight="semi">
                  {n}
                </T>
                <T
                  size={10}
                  color={t.faint}
                  style={{ minWidth: 30, textAlign: "right" }}
                >
                  {ds.length ? Math.round((Number(n) / ds.length) * 100) : 0}%
                </T>
              </Row>
            </Row>
          ))}
        </View>
      </Panel>
    </View>
  );
});
export default function Overview() {
  const { s, show, go, compact, refresh } = useApp(),
    t = useT();
  const [refreshing, setRefreshing] = useState(false);
  const data = s.devices.filter((d) => d.connected && s.active).slice(0, 4);
  return (
    <FlatList
      contentContainerStyle={{ padding: compact ? 17 : 27, paddingBottom: 32 }}
      data={data}
      keyExtractor={(d) => d.id}
      refreshControl={
        <RefreshControl
          refreshing={refreshing}
          tintColor={t.purple}
          onRefresh={async () => {
            setRefreshing(true);
            await refresh();
            setRefreshing(false);
          }}
        />
      }
      ListHeaderComponent={
        <>
          <PageHead
            title="Network overview"
            sub="Your hotspot, devices, and network activity at a glance."
            action={
              <Button
                label="New session"
                icon="add"
                kind="primary"
                onPress={() => show({ type: "newSession" })}
              />
            }
          />
          <View style={{ gap: 15 }}>
            <Hero />
            <Metrics />
            <Charts />
          </View>
          <Panel
            style={{
              marginTop: 16,
              borderBottomLeftRadius: 0,
              borderBottomRightRadius: 0,
              borderBottomWidth: 0,
            }}
          >
            <Row
              style={{
                justifyContent: "space-between",
                paddingHorizontal: 19,
                paddingVertical: 15,
              }}
            >
              <Row gap={9} style={{ flex: 1, minWidth: 0 }}>
                <T size={16} weight="bold" style={{ flexShrink: 1 }}>
                  Connected devices
                </T>
                <Badge
                  text={String(
                    s.active ? s.devices.filter((d) => d.connected).length : 0,
                  )}
                  dot={false}
                  color={t.muted}
                  fill={t.raised}
                />
              </Row>
              <Click
                label="View all devices"
                onPress={() => go("Devices")}
                style={{ padding: 4 }}
              >
                <Row gap={6}>
                  <T size={11} color={t.purple} weight="semi">
                    View all devices
                  </T>
                  <I name="arrow-forward" size={13} color={t.purple} />
                </Row>
              </Click>
            </Row>
            <TableHead />
          </Panel>
        </>
      }
      renderItem={({ item, index }) => (
        <View
          style={{
            backgroundColor: t.panel,
            borderLeftWidth: 1,
            borderRightWidth: 1,
            borderBottomWidth: index === data.length - 1 ? 1 : 0,
            borderColor: t.border,
            borderBottomLeftRadius: index === data.length - 1 ? 13 : 0,
            borderBottomRightRadius: index === data.length - 1 ? 13 : 0,
            overflow: "hidden",
          }}
        >
          <DeviceRow d={item} />
        </View>
      )}
      ListEmptyComponent={
        <Panel style={{ borderTopLeftRadius: 0, borderTopRightRadius: 0 }}>
          <Empty
            title="No connected devices"
            detail="Start a session or join the temporary network."
          />
        </Panel>
      }
    />
  );
}
