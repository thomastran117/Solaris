import api from "../api";
import type { UserTier } from "../types/user";

/** `AuthResponse`: a signed-in session. The refresh cookie is set alongside. */
export interface AuthSession {
  token: string;
  email: string;
  usertype: string;
  userid?: string;
  tier: UserTier;
}

/** Sent instead of a session when the login comes from an unrecognised device. */
export interface DeviceVerificationRequired {
  status: "DEVICE_VERIFICATION_REQUIRED";
}

export type LoginResponse = AuthSession | DeviceVerificationRequired;

export interface Credentials {
  email: string;
  password: string;
  /** reCAPTCHA token; the backend rejects the request without one. */
  captcha: string;
}

export function needsDeviceVerification(
  response: LoginResponse
): response is DeviceVerificationRequired {
  return (
    (response as DeviceVerificationRequired).status ===
    "DEVICE_VERIFICATION_REQUIRED"
  );
}

export type OAuthProvider = "google" | "microsoft" | "apple";

/** A single-use nonce the provider must embed in the ID token it returns. */
export interface OAuthNonce {
  nonce: string;
  expiresIn: number;
}

export const authApi = {
  /** Starts a provider sign-in: the backend accepts only ID tokens carrying this nonce. */
  oauthNonce: (provider: OAuthProvider) =>
    api.post<OAuthNonce>("/auth/oauth/nonce", { provider }),

  login: (body: Credentials) => api.post<LoginResponse>("/auth/login", body),

  google: (idToken: string) =>
    api.post<LoginResponse>("/auth/google", { idToken }),

  microsoft: (idToken: string) =>
    api.post<LoginResponse>("/auth/microsoft", { idToken }),

  /** Creates the account and emails a verification link (201). */
  signup: (body: Credentials) =>
    api.post<{ message: string }>("/auth/signup", body),

  /** Consumes the single-use token from the `/verify-email` link (sent in the body, never the URL). */
  verifyEmail: (token: string) =>
    api.post<{ message: string }>("/auth/verify", { token }),

  /** Consumes the `/verify-device` link token and signs the device in. */
  verifyDevice: (token: string) =>
    api.post<LoginResponse>("/auth/verify-device", { token }),

  /** Emails a new verification link if the account is still pending. Always 202. */
  resendVerification: (body: { email: string; captcha: string }) =>
    api.post<{ message: string }>("/auth/verify/resend", body),

  /** Emails a password reset link if the account exists. Always 202. */
  forgotPassword: (body: { email: string; captcha: string }) =>
    api.post<{ message: string }>("/auth/password/forgot", body),

  /** Redeems a reset link; every session is signed out. */
  resetPassword: (body: { token: string; password: string }) =>
    api.post<{ message: string }>("/auth/password/reset", body),
};
