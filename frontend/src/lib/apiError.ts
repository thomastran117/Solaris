import type { ApiError } from "../types/api";

/**
 * Helpers for errors thrown by the axios client in `src/api.ts`, which attaches
 * the backend envelope's `apiError` and `apiMessage` to rejected requests.
 */
interface ClientError {
  apiError?: ApiError | null;
  apiMessage?: string;
  response?: {
    status?: number;
    data?: { message?: string; error?: ApiError | null };
  };
  code?: string;
  isAxiosError?: boolean;
}

function asClientError(error: unknown): ClientError | null {
  return typeof error === "object" && error !== null
    ? (error as ClientError)
    : null;
}

/** HTTP status of a failed request, or `null` when no response arrived. */
export function apiErrorStatus(error: unknown): number | null {
  return asClientError(error)?.response?.status ?? null;
}

/** The backend's stable error code (e.g. `RATE_LIMITED`), when present. */
export function apiErrorCode(error: unknown): string | null {
  const e = asClientError(error);
  return e?.apiError?.code ?? e?.response?.data?.error?.code ?? null;
}

/** Envelope `error.details`, for structured failures such as validation. */
export function apiErrorDetails(
  error: unknown
): Record<string, unknown> | null {
  const e = asClientError(error);
  return e?.apiError?.details ?? e?.response?.data?.error?.details ?? null;
}

/**
 * True when the request never got a response (offline, DNS, timeout), so its
 * outcome on the server is unknown.
 */
export function isNetworkError(error: unknown): boolean {
  const e = asClientError(error);
  return !!e?.isAxiosError && !e.response;
}

/**
 * Envelope messages that only restate the HTTP status. When the backend sends one
 * of these, the useful text is in `error.details.detail` (or the caller's fallback).
 */
const GENERIC_MESSAGES = new Set([
  "Bad request",
  "Unauthorized",
  "Forbidden",
  "Requested resoure is not found",
  "Conflict",
  "Too many requests",
  "Request rejected",
  "An unexpected error occurred.",
]);

/** Seconds until a rate limit or lockout lifts, when the backend says. */
export function apiErrorRetryAfter(error: unknown): number | null {
  const value = apiErrorDetails(error)?.retryAfterSeconds;
  return typeof value === "number" && value > 0 ? value : null;
}

/** "in 3 minutes" / "in 45 seconds" for a retry-after value. */
export function retryAfterPhrase(seconds: number): string {
  if (seconds >= 90) return `in ${Math.ceil(seconds / 60)} minutes`;
  if (seconds > 60) return "in about a minute";
  return `in ${seconds} seconds`;
}

/** A message safe to show the user, preferring the backend's own wording. */
export function apiErrorMessage(error: unknown, fallback: string): string {
  const e = asClientError(error);
  if (!e) return fallback;
  if (isNetworkError(error)) {
    return "We couldn't reach the server. Check your connection and try again.";
  }
  const message = e.apiMessage || e.response?.data?.message;
  if (message && !GENERIC_MESSAGES.has(message)) return message;
  if (e.response?.status === 429) {
    const retry = apiErrorRetryAfter(error);
    return retry
      ? `Too many attempts. Try again ${retryAfterPhrase(retry)}.`
      : "Too many attempts. Please wait a moment and try again.";
  }
  const detail = apiErrorDetails(error)?.detail;
  if (typeof detail === "string" && detail.trim()) return detail;
  return fallback;
}
