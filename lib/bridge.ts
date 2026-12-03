import { requireOptionalNativeModule } from "expo-modules-core";
import { PermissionsAndroid, Platform } from "react-native";
import {
  HotspotEngine,
  Model,
  NativeInfo,
  parseCustomRuleParts,
  policyParts,
  safeHtml,
} from "./model";

export type Capabilities = {
  rootAvailable: boolean;
  openHotspotSupported: boolean;
  kernelTcSupported: boolean;
  upstreamInterface: string | null;
};

const native =
  Platform.OS === "android"
    ? requireOptionalNativeModule("PortalHotspot")
    : null;

export const bridge = native
  ? {
      capabilities: async (): Promise<Capabilities> =>
        JSON.parse(await native.capabilities()),
      start: async (configJson: string): Promise<NativeInfo> =>
        JSON.parse(await native.start(configJson)),
      stop: async (): Promise<void> => native.stop(),
      isActive: async (): Promise<boolean> => native.isActive(),
      details: async (): Promise<NativeInfo> => JSON.parse(await native.details()),
      snapshot: async (): Promise<string> => native.snapshot(),
      configure: async (configJson: string): Promise<void> =>
        native.configure(configJson),
      revokeDevice: async (ip: string): Promise<void> =>
        native.revokeDevice(ip),
      kickDevice: async (ip: string): Promise<void> => native.kickDevice(ip),
      resetUserUsage: async (username: string): Promise<void> =>
        native.resetUserUsage(username),
      hashPassword: async (password: string, salt: string): Promise<string> =>
        native.hashPassword(password, salt),
    }
  : null;

export function config(
  s: Model,
  override?: { engine?: HotspotEngine; ssid?: string; band?: string },
) {
  const engine = override?.engine ?? s.mode;
  const ssid = (override?.ssid ?? s.name).trim() || "PortalForge Wi-Fi";
  const band = override?.band ?? s.band;
  return JSON.stringify({
    ssid,
    engine,
    band,
    html: safeHtml(s.html),
    rules: policyParts(s.python),
    denialMessage: s.denialMessage?.trim() || "",
    fields: (s.portalFields || []).map((f) => ({
      key: f.key,
      label: f.label,
      placeholder: f.placeholder || "",
      type: f.type === "number" ? "number" : "text",
      required: !!f.required,
    })),
    directory: (s.directory || []).map((r) => r.values),
    webhook: s.webhook?.enabled && s.webhook.url.trim()
      ? {
          enabled: true,
          url: s.webhook.url.trim(),
          secret: s.webhook.secret || "",
          timeoutMs: s.webhook.timeoutMs || 3000,
          failOpen: !!s.webhook.failOpen,
        }
      : { enabled: false },
    users: s.users
      .filter((v) => v.customPassword)
      .map((u) => ({
        name: u.name,
        salt: u.salt,
        hash: u.hash,
        enabled: u.enabled,
        quota: u.quota,
        bandwidth: u.bandwidth,
        meta: u.meta || {},
        customRule: (() => {
          try {
            return parseCustomRuleParts(u.customRule);
          } catch {
            return [];
          }
        })(),
      })),
  });
}

export async function startAndroid(
  s: Model,
  opts?: { engine?: HotspotEngine; ssid?: string; band?: string },
): Promise<NativeInfo> {
  if (!bridge) {
    throw Error(
      "Install the PortalForge Android native build to host a Wi-Fi captive portal.",
    );
  }
  if (!s.users.some((a) => a.enabled && a.customPassword)) {
    throw Error(
      "Create an enabled user with a password in User management first.",
    );
  }
  const sdk = Number(Platform.Version);
  const perms: string[] = [];
  if (sdk >= 33) {
    perms.push(PermissionsAndroid.PERMISSIONS.NEARBY_WIFI_DEVICES);
    if (PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS) {
      perms.push(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
    }
  } else {
    perms.push(PermissionsAndroid.PERMISSIONS.ACCESS_FINE_LOCATION);
  }
  const results = await PermissionsAndroid.requestMultiple(perms as any);
  const wifiPerm =
    sdk >= 33
      ? PermissionsAndroid.PERMISSIONS.NEARBY_WIFI_DEVICES
      : PermissionsAndroid.PERMISSIONS.ACCESS_FINE_LOCATION;
  if (results[wifiPerm as keyof typeof results] !== "granted") {
    throw Error(
      "Nearby Wi-Fi permission is required to create the captive portal network.",
    );
  }
  return await bridge.start(config(s, opts));
}
