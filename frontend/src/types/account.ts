/** `ProfileResponse` from `GET /profile`. */
export interface Profile {
  id: string;
  email: string;
  firstName: string | null;
  lastName: string | null;
  phoneNumber: string | null;
  address: string | null;
  tier: string | null;
}

/** `PATCH /profile` body; omitted fields are left unchanged. */
export interface ProfileUpdate {
  firstName?: string;
  lastName?: string;
  phoneNumber?: string;
  address?: string;
}

/** `SessionResponse` from `GET /auth/sessions`. */
export interface AccountSession {
  id: string;
  browser: string;
  os: string;
  deviceType: string;
  ipAddress: string | null;
  createdAt: string;
  lastUsedAt: string;
  /** The session that made the request (this browser). */
  current: boolean;
}

/** `DeviceResponse` from `GET /auth/devices`: a device approved by email. */
export interface TrustedDevice {
  id: string;
  fingerprint: string;
  deviceType: string;
  browser: string;
  os: string;
  lastIp: string | null;
  createdAt: string;
  lastSeenAt: string;
}

/** `GET /users/me/preferences`. */
export interface UserPreferences {
  trackingOptOut: boolean;
}

/** Stable backend codes for one-time links (verification, device, password reset). */
export type OneTimeLinkError = "TOKEN_EXPIRED" | "TOKEN_USED" | "TOKEN_INVALID";
