import React, { createContext, useContext, useEffect, useState } from "react";
import {
  View,
  Text,
  Pressable,
  TextInput,
  ViewStyle,
  TextStyle,
  Platform,
  ActivityIndicator,
} from "react-native";
import Ionicons from "@expo/vector-icons/Ionicons";
import Svg, { Path } from "react-native-svg";
import Animated, {
  useSharedValue,
  useAnimatedStyle,
  withTiming,
  withSpring,
  ReduceMotion,
} from "react-native-reanimated";
import { duration } from "../lib/model";
const AnimatedPressable = Animated.createAnimatedComponent(Pressable);
export const dark = {
  bg: "#0e1017",
  side: "#12151e",
  panel: "#171a25",
  raised: "#1d202e",
  border: "#2a2d3a",
  text: "#f1f1f8",
  muted: "#a1a5b6",
  faint: "#878da0",
  purple: "#b6a3f5",
  accent: "#9e83f0",
  purpleBg: "#302a45",
  mint: "#78d8ba",
  mintBg: "#203832",
  blue: "#83b3ef",
  gold: "#dab780",
  input: "#11141d",
  hover: "#202430",
};
export const light: typeof dark = {
  bg: "#f4f5f9",
  side: "#fff",
  panel: "#fff",
  raised: "#f0eff6",
  border: "#dedfe8",
  text: "#272935",
  muted: "#656b7b",
  faint: "#757a87",
  purple: "#7654b7",
  accent: "#9975db",
  purpleBg: "#eeE8fa",
  mint: "#237e68",
  mintBg: "#e3f2ec",
  blue: "#4d77b2",
  gold: "#8f672e",
  input: "#f7f7fb",
  hover: "#f1eff7",
};
export const Theme = createContext(dark);
export const useT = () => useContext(Theme);
export function T({
  children,
  size = 14,
  color,
  weight = "regular",
  style,
  lines,
  mono = false,
}: any) {
  const t = useT();
  return (
    <Text
      numberOfLines={lines}
      style={[
        {
          fontFamily: mono
            ? Platform.select({
                web: "monospace",
                android: "monospace",
                ios: "Menlo",
              })
            : weight === "bold"
              ? "ManropeBold"
              : weight === "semi"
                ? "ManropeSemi"
                : "Manrope",
          fontSize: size,
          color: color || t.text,
          letterSpacing: mono ? 0.1 : 0,
          lineHeight: Math.round(size * 1.45),
        },
        style,
      ]}
    >
      {children}
    </Text>
  );
}
export function I({ name, size = 18, color, style }: any) {
  const t = useT();
  return (
    <Ionicons name={name} size={size} color={color || t.muted} style={style} />
  );
}
export function Row({ children, style, gap = 8, wrap = false }: any) {
  return (
    <View
      style={[
        {
          flexDirection: "row",
          alignItems: "center",
          gap,
          flexWrap: wrap ? "wrap" : "nowrap",
        },
        style,
      ]}
    >
      {children}
    </View>
  );
}
export function Panel({ children, style }: any) {
  const t = useT();
  return (
    <View
      style={[
        {
          backgroundColor: t.panel,
          borderWidth: 1,
          borderColor: t.border,
          borderRadius: 13,
        },
        style,
      ]}
    >
      {children}
    </View>
  );
}
export function Click({
  children,
  onPress,
  style,
  label,
  disabled = false,
}: any) {
  const t = useT();
  const scale = useSharedValue(1);
  const pressed = useSharedValue(0);
  const hovered = useSharedValue(0);
  const hoverBg = t.hover;
  const motion = useAnimatedStyle(() => ({
    transform: [{ scale: scale.value }],
    opacity: disabled ? 0.45 : pressed.value ? 0.8 : 1,
    ...(hovered.value ? { backgroundColor: hoverBg } : {}),
  }));
  return (
    <AnimatedPressable
      hitSlop={4}
      accessibilityRole="button"
      accessibilityLabel={label}
      disabled={disabled}
      onHoverIn={() => {
        hovered.value = 1;
      }}
      onHoverOut={() => {
        hovered.value = 0;
      }}
      onPressIn={() => {
        pressed.value = 1;
        scale.value = withTiming(0.985, {
          duration: 75,
          reduceMotion: ReduceMotion.System,
        });
      }}
      onPressOut={() => {
        pressed.value = 0;
        scale.value = withSpring(1, {
          damping: 18,
          stiffness: 380,
          reduceMotion: ReduceMotion.System,
        });
      }}
      onPress={onPress}
      style={[style, motion]}
    >
      {children}
    </AnimatedPressable>
  );
}
export function UptimeText({
  since,
  active,
  prefix = "",
  fallback = "Stopped",
  size = 12,
  color,
}: {
  since: number;
  active: boolean;
  prefix?: string;
  fallback?: string;
  size?: number;
  color?: string;
}) {
  const [tick, setTick] = useState(() => Date.now());
  useEffect(() => {
    if (!active) return;
    setTick(Date.now());
    const id = setInterval(() => setTick(Date.now()), 1000);
    return () => clearInterval(id);
  }, [active, since]);
  return (
    <T size={size} color={color}>
      {active ? `${prefix}${duration(tick - since)}` : fallback}
    </T>
  );
}
export function Button({
  label,
  icon,
  onPress,
  kind = "secondary",
  small = false,
  disabled = false,
  style,
}: any) {
  const t = useT();
  const scale = useSharedValue(1);
  const pressed = useSharedValue(0);
  const hovered = useSharedValue(0);
  let primary = kind === "primary",
    danger = kind === "danger";
  let col = primary ? "#21182e" : danger ? "#efa1ac" : t.text;
  const hoverBorder = primary ? "#e1d4ff" : t.faint;
  const motion = useAnimatedStyle(() => ({
    transform: [{ scale: scale.value }],
    opacity: disabled ? 0.45 : pressed.value ? 0.75 : 1,
    ...(hovered.value ? { borderColor: hoverBorder } : {}),
  }));
  return (
    <AnimatedPressable
      hitSlop={4}
      accessibilityRole="button"
      accessibilityLabel={label}
      disabled={disabled}
      onHoverIn={() => {
        hovered.value = 1;
      }}
      onHoverOut={() => {
        hovered.value = 0;
      }}
      onPressIn={() => {
        pressed.value = 1;
        scale.value = withTiming(0.97, {
          duration: 70,
          reduceMotion: ReduceMotion.System,
        });
      }}
      onPressOut={() => {
        pressed.value = 0;
        scale.value = withSpring(1, {
          damping: 16,
          stiffness: 400,
          reduceMotion: ReduceMotion.System,
        });
      }}
      onPress={onPress}
      style={[
        {
          flexDirection: "row",
          alignItems: "center",
          justifyContent: "center",
          gap: 8,
          borderRadius: 7,
          paddingHorizontal: small ? 12 : 16,
          minHeight: small ? 33 : 40,
          paddingVertical: 7,
          backgroundColor: primary
            ? "#b7a1ee"
            : danger
              ? "#40252e"
              : t.raised,
          borderWidth: 1,
          borderColor: primary ? "#c5b2ef" : danger ? "#63404a" : t.border,
        },
        style,
        motion,
      ]}
    >
      {icon && <I name={icon} size={small ? 14 : 16} color={col} />}
      <T size={small ? 11 : 12} weight="bold" color={col}>
        {label}
      </T>
    </AnimatedPressable>
  );
}
export function IconBtn({ name, onPress, label, filled = false }: any) {
  const t = useT();
  return (
    <Click
      label={label}
      onPress={onPress}
      style={{
        width: 37,
        height: 37,
        borderRadius: 8,
        alignItems: "center",
        justifyContent: "center",
        backgroundColor: filled ? t.raised : undefined,
      }}
    >
      <I name={name} size={18} />
    </Click>
  );
}
export function Dot({ color, size = 6 }: any) {
  return (
    <View
      style={{
        width: size,
        height: size,
        borderRadius: size,
        backgroundColor: color,
      }}
    />
  );
}
export function Badge({ text, color, fill, dot = true, icon }: any) {
  const t = useT();
  return (
    <Row
      gap={6}
      style={{
        alignSelf: "flex-start",
        paddingHorizontal: 8,
        paddingVertical: 3,
        backgroundColor: fill || t.mintBg,
        borderRadius: 5,
      }}
    >
      {icon ? (
        <I name={icon} size={12} color={color || t.mint} />
      ) : dot ? (
        <Dot color={color || t.mint} size={5} />
      ) : null}
      <T size={10} color={color || t.mint} weight="semi">
        {text}
      </T>
    </Row>
  );
}
export function Brand({ compact = false }: any) {
  const t = useT();
  return (
    <Row gap={10}>
      <Svg width={34} height={38} viewBox="0 0 34 38">
        <Path
          d="M3 10 17 2 31 10 31 26 24 30 24 14 17 10 10 14 10 31 3 27Z"
          fill="#b59bf5"
        />
        <Path d="M13 16 20.5 11.7 20.5 31.6 13 36Z" fill="#8872cf" />
        <Path d="M3 10 17 2 31 10 24 14 17 10 10 14Z" fill="#c9b7fa" />
      </Svg>
      {!compact && (
        <T size={23} weight="bold" style={{ letterSpacing: -1.1 }}>
          PortalForge
        </T>
      )}
    </Row>
  );
}
export function Label({ children }: any) {
  const t = useT();
  return (
    <T size={9} weight="bold" color={t.faint} style={{ letterSpacing: 1.7 }}>
      {children}
    </T>
  );
}
export function Field({
  label,
  value,
  onChange,
  placeholder,
  secure = false,
  numeric = false,
  multi = false,
  mono = false,
  editable = true,
  hint,
}: any) {
  const t = useT();
  return (
    <View style={{ gap: 7 }}>
      <T size={12} weight="semi">
        {label}
      </T>
      <TextInput
        accessibilityLabel={label}
        value={value}
        onChangeText={onChange}
        placeholder={placeholder}
        placeholderTextColor={t.faint}
        secureTextEntry={secure}
        keyboardType={numeric ? "decimal-pad" : "default"}
        autoCapitalize="none"
        autoCorrect={false}
        editable={editable}
        returnKeyType={multi ? "default" : "done"}
        multiline={multi}
        style={{
          backgroundColor: t.input,
          color: t.text,
          borderColor: t.border,
          borderWidth: 1,
          borderRadius: 7,
          padding: 12,
          minHeight: multi ? 170 : 44,
          fontSize: 13,
          fontFamily: mono ? "monospace" : "Manrope",
          textAlignVertical: multi ? "top" : "center",
          opacity: editable ? 1 : 0.65,
        }}
      />
      {hint && (
        <T color={t.faint} size={11}>
          {hint}
        </T>
      )}
    </View>
  );
}
export function Notice({ children, error = false }: any) {
  const t = useT();
  return (
    <Row
      style={{
        backgroundColor: error ? "#3f2630" : t.purpleBg,
        borderRadius: 8,
        padding: 12,
        alignItems: "flex-start",
      }}
    >
      <I
        name={error ? "alert-circle-outline" : "information-circle-outline"}
        color={error ? "#ffb8bd" : t.purple}
        size={17}
      />
      <T style={{ flex: 1 }} color={error ? "#ffb8bd" : t.purple} size={12}>
        {children}
      </T>
    </Row>
  );
}
export function Empty({ icon = "layers-outline", title, detail }: any) {
  const t = useT();
  return (
    <View style={{ alignItems: "center", padding: 36, gap: 8 }}>
      <I name={icon} size={29} color={t.faint} />
      <T weight="semi">{title}</T>
      <T color={t.muted} size={12} style={{ textAlign: "center" }}>
        {detail}
      </T>
    </View>
  );
}
export function Loading() {
  const t = useT();
  return (
    <View
      style={{
        flex: 1,
        justifyContent: "center",
        alignItems: "center",
        backgroundColor: t.bg,
      }}
    >
      <ActivityIndicator color={t.purple} />
    </View>
  );
}
