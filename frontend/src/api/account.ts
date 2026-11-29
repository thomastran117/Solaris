import api from "../api";
import type {
  AccountSession,
  Profile,
  ProfileUpdate,
  TrustedDevice,
  UserPreferences,
} from "../types/account";

/** Signed-in account settings: profile, password, sessions, devices, privacy. */
export const accountApi = {
  profile: () => api.get<Profile>("/profile").then((r) => r.data),

  updateProfile: (body: ProfileUpdate) =>
    api.patch<Profile>("/profile", body).then((r) => r.data),

  /** Signs out every other session; this one stays signed in. */
  changePassword: (body: { currentPassword: string; newPassword: string }) =>
    api.post<{ message: string }>("/auth/password/change", body),

  sessions: () =>
    api.get<AccountSession[]>("/auth/sessions").then((r) => r.data),

  revokeSession: (id: string) =>
    api.delete(`/auth/sessions/${encodeURIComponent(id)}`),

  revokeOtherSessions: () => api.post("/auth/sessions/revoke-others"),

  devices: () => api.get<TrustedDevice[]>("/auth/devices").then((r) => r.data),

  /** Forgets the device and signs out its sessions. */
  removeDevice: (id: string) =>
    api.delete(`/auth/devices/${encodeURIComponent(id)}`),

  preferences: () =>
    api.get<UserPreferences>("/users/me/preferences").then((r) => r.data),

  setTrackingOptOut: (optOut: boolean) =>
    api.put("/users/me/preferences/tracking", { optOut }),
};
