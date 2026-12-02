import React, { useMemo, useId } from "react";
import { View } from "react-native";
import Svg, {
  Path,
  Line,
  Defs,
  LinearGradient,
  Stop,
  Circle,
  Rect,
  G,
  RadialGradient,
  Mask,
} from "react-native-svg";
import { T, Row, useT, Dot } from "./ui";
import { Sample } from "../lib/model";
function smooth(pts: number[][]) {
  if (!pts.length) return "";
  let d = `M ${pts[0][0]} ${pts[0][1]}`;
  for (let i = 1; i < pts.length; i++) {
    const p = pts[i - 1],
      q = pts[i],
      m = (p[0] + q[0]) / 2;
    d += ` C ${m} ${p[1]}, ${m} ${q[1]}, ${q[0]} ${q[1]}`;
  }
  return d;
}
export function Spark({
  values,
  color,
  width = 77,
  height = 31,
  fill = true,
}: {
  values: number[];
  color: string;
  width?: number;
  height?: number;
  fill?: boolean;
}) {
  const id = useId().replace(/:/g, "");
  const max = Math.max(...values, 1),
    min = Math.min(...values);
  const points = values.map((v, i) => [
    (i / (values.length - 1)) * width,
    height - 3 - ((v - min) / (max - min || 1)) * (height - 7),
  ]);
  const d = smooth(points);
  return (
    <Svg width={width} height={height} viewBox={`0 0 ${width} ${height}`}>
      <Defs>
        <LinearGradient id={id} x1="0" y1="0" x2="0%" y2="100%">
          <Stop offset="0" stopColor={color} stopOpacity={0.24} />
          <Stop offset="1" stopColor={color} stopOpacity={0} />
        </LinearGradient>
      </Defs>
      {fill && (
        <Path
          d={d + ` L${width} ${height} L0 ${height} Z`}
          fill={`url(#${id})`}
        />
      )}
      <Path d={d} fill="none" stroke={color} strokeWidth={1.5} />
    </Svg>
  );
}
export const Terrain = React.memo(function Terrain() {
  const paths = useMemo(() => {
    function pt(u: number, v: number) {
      const x = u * 660 + (v - 0.5) * 112;
      const peak =
        79 * Math.exp(-Math.pow((u - 0.61 - v * 0.055) / 0.165, 2)) +
        63 * Math.exp(-Math.pow((u - 0.96 + v * 0.04) / 0.19, 2));
      const y =
        119 +
        v * 93 -
        peak * (1 + 0.34 * Math.cos(v * 4.5)) +
        Math.sin(u * 15 + v * 4) * 18 +
        Math.sin(u * 24 + v * 1.2) * 6;
      return `${x.toFixed(1)},${y.toFixed(1)}`;
    }
    const a = [];
    for (let i = 0; i < 38; i++) {
      let p = "";
      for (let j = 0; j <= 96; j++) p += (j ? " L" : "M") + pt(j / 96, i / 37);
      a.push(
        <Path
          key={"a" + i}
          d={p}
          stroke={`rgba(199,167,255,${0.34 + 0.2 * Math.sin((i / 37) * 3)})`}
          strokeWidth={0.85}
          fill="none"
        />,
      );
    }
    for (let j = 0; j < 85; j++) {
      let p = "";
      for (let i = 0; i <= 32; i++) p += (i ? " L" : "M") + pt(j / 84, i / 32);
      a.push(
        <Path
          key={"b" + j}
          d={p}
          stroke="#b197e6"
          strokeOpacity={0.22}
          strokeWidth={0.7}
          fill="none"
        />,
      );
    }
    return a;
  }, []);
  return (
    <Svg
      width="100%"
      height="100%"
      viewBox="0 0 640 180"
      preserveAspectRatio="none"
    >
      <Defs>
        <RadialGradient id="hglow" cx="65%" cy="55%" rx="55%" ry="70%">
          <Stop offset="0" stopColor="#9c78da" stopOpacity={0.14} />
          <Stop offset="1" stopColor="#9c78da" stopOpacity={0} />
        </RadialGradient>
        <LinearGradient id="hfade" x1="0%" y1="0%" x2="100%" y2="0%">
          <Stop offset="0" stopColor="white" stopOpacity={0} />
          <Stop offset=".18" stopColor="white" stopOpacity={0.38} />
          <Stop offset=".48" stopColor="white" stopOpacity={1} />
        </LinearGradient>
        <Mask
          id="meshmask"
          x="0"
          y="0"
          width="660"
          height="200"
          maskUnits="userSpaceOnUse"
        >
          <Rect width="660" height="200" fill="url(#hfade)" />
        </Mask>
      </Defs>
      <Rect width="640" height="180" fill="url(#hglow)" />
      {Array.from({ length: 33 }, (_, i) => (
        <Circle
          key={i}
          cx={(i * 97 + 23) % 640}
          cy={(i * 43 + 9) % 160}
          r={i % 5 === 0 ? 1.1 : 0.65}
          fill="#c2abea"
          opacity={0.34}
        />
      ))}
      <G mask="url(#meshmask)">{paths}</G>
    </Svg>
  );
});
export function TrafficChart({
  samples,
  range = 30,
  active = true,
}: {
  samples: Sample[];
  range?: number;
  active?: boolean;
}) {
  const t = useT(),
    id = useId().replace(/:/g, "");
  const end = samples[samples.length - 1]?.t || Date.now(),
    start = end - range * 60000;
  let data = samples.filter((a) => a.t >= start);
  if (!data.length)
    data = [
      { d: 0, u: 0, t: start },
      { d: 0, u: 0, t: end },
    ];
  const max = Math.max(
    40,
    Math.ceil(Math.max(...data.map((a) => Math.max(a.d, a.u))) / 10) * 10,
  );
  const w = 680,
    h = 125;
  const points = (key: "d" | "u") =>
    data.map((a) => [
      ((a.t - start) / (range * 60000)) * w,
      h - 4 - (a[key] / max) * (h - 8),
    ]);
  const down = smooth(points("d")),
    up = smooth(points("u"));
  return (
    <View style={{ marginTop: 15 }}>
      <View style={{ height: 131, flexDirection: "row", gap: 9 }}>
        <View
          style={{
            width: 24,
            justifyContent: "space-between",
            paddingVertical: 0,
          }}
        >
          {[4, 3, 2, 1, 0].map((n) => (
            <T key={n} size={9} color={t.faint} style={{ textAlign: "right" }}>
              {(max * n) / 4}
            </T>
          ))}
        </View>
        <View style={{ flex: 1, paddingVertical: 6 }}>
          <Svg
            width="100%"
            height="100%"
            viewBox={`0 0 ${w} ${h}`}
            preserveAspectRatio="none"
          >
            <Defs>
              {[
                ["D", t.accent],
                ["U", t.mint],
              ].map(([k, c]) => (
                <LinearGradient
                  key={k}
                  id={id + k}
                  x1="0"
                  y1="0"
                  x2="0%"
                  y2="100%"
                >
                  <Stop offset="0" stopColor={c} stopOpacity={0.36} />
                  <Stop offset="1" stopColor={c} stopOpacity={0.025} />
                </LinearGradient>
              ))}
            </Defs>
            {[0, 1, 2, 3, 4].map((v) => (
              <Line
                key={v}
                x1="0"
                x2={w}
                y1={(v * (h - 2)) / 4 + 1}
                y2={(v * (h - 2)) / 4 + 1}
                stroke={t.border}
                strokeWidth={1}
                strokeDasharray="4 5"
              />
            ))}
            {[
              [down, "D", t.purple],
              [up, "U", t.mint],
            ].map(([p, k, c]) => (
              <G key={k}>
                <Path
                  d={`${p} L ${w} ${h} L ${points("d")[0][0]} ${h} Z`}
                  fill={`url(#${id + k})`}
                />
                <Path
                  d={p}
                  fill="none"
                  stroke={c}
                  strokeWidth={2.3}
                  vectorEffect="non-scaling-stroke"
                />
              </G>
            ))}
          </Svg>
        </View>
      </View>
      <Row
        style={{
          marginLeft: 33,
          justifyContent: "space-between",
          marginTop: 5,
        }}
      >
        {[0, 1, 2, 3, 4, 5, 6].map((n) => (
          <T key={n} size={9} color={t.faint}>
            {n === 6 ? "Now" : `−${Math.round(range * (1 - n / 6))}m`}
          </T>
        ))}
      </Row>
    </View>
  );
}
export function Donut({ auth, total }: { auth: number; total: number }) {
  const t = useT(),
    r = 53,
    c = 2 * Math.PI * r,
    p = total ? auth / total : 0;
  return (
    <View
      style={{
        width: 133,
        height: 133,
        alignItems: "center",
        justifyContent: "center",
        alignSelf: "center",
      }}
    >
      <Svg
        width={133}
        height={133}
        viewBox="0 0 133 133"
        style={{ position: "absolute" }}
      >
        <Circle
          cx={66.5}
          cy={66.5}
          r={r}
          stroke={t.border}
          strokeWidth={12}
          fill="none"
        />
        {total > 0 && (
          <>
            <Circle
              cx={66.5}
              cy={66.5}
              r={r}
              stroke={t.mint}
              strokeWidth={12}
              fill="none"
            />
            <Circle
              cx={66.5}
              cy={66.5}
              r={r}
              stroke={t.accent}
              strokeWidth={12}
              strokeDasharray={`${c * p} ${c * (1 - p)}`}
              rotation={-90}
              origin="66.5,66.5"
              fill="none"
            />
            {p > 0 &&
              p < 1 &&
              [0, p].map((v) => {
                const a = v * 2 * Math.PI - Math.PI / 2;
                return (
                  <Line
                    key={v}
                    x1={66.5 + 46 * Math.cos(a)}
                    x2={66.5 + 60 * Math.cos(a)}
                    y1={66.5 + 46 * Math.sin(a)}
                    y2={66.5 + 60 * Math.sin(a)}
                    stroke={t.panel}
                    strokeWidth={4}
                  />
                );
              })}
          </>
        )}
      </Svg>
      <T
        size={32}
        weight="semi"
        style={{ lineHeight: 39, letterSpacing: -1.5 }}
      >
        {total}
      </T>
      <T size={10} color={t.muted}>
        Total devices
      </T>
    </View>
  );
}
