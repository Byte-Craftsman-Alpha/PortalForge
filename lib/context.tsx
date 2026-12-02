import React, { createContext, useContext } from "react";
import { Model } from "./model";
export type Page =
  | "Overview"
  | "Devices"
  | "Users"
  | "Portal"
  | "Authentication"
  | "Activity"
  | "Settings";
export type Dialog = { type: string; id?: string };
export type AppCtx = {
  s: Model;
  set: React.Dispatch<React.SetStateAction<Model>>;
  show: (v: Dialog | null) => void;
  modal: Dialog | null;
  notify: (m: string) => void;
  go: (p: Page) => void;
  now: number;
  wide: boolean;
  compact: boolean;
  refresh: () => Promise<void>;
};
export const Ctx = createContext<AppCtx>(null as any);
export const useApp = () => useContext(Ctx);
export const pageNames: Record<Page, string> = {
  Overview: "Overview",
  Devices: "Connected devices",
  Users: "User management",
  Portal: "Portal editor",
  Authentication: "Authentication",
  Activity: "Activity log",
  Settings: "Settings",
};
export const pageIcons: Record<Page, string> = {
  Overview: "grid-outline",
  Devices: "laptop-outline",
  Users: "people-outline",
  Portal: "code-slash-outline",
  Authentication: "shield-checkmark-outline",
  Activity: "pulse-outline",
  Settings: "settings-outline",
};
