/**
 * Header the backend's `@CsrfGuarded` endpoints (`/auth/refresh`, `/auth/logout`, …)
 * require. A cross-site page cannot add a custom header without a CORS preflight, which
 * the backend only grants to its configured origins. Sent on every API request so new
 * cookie-authenticated endpoints are covered automatically.
 */
export const CSRF_HEADER_NAME = "X-Requested-With";
export const CSRF_HEADER_VALUE = "XMLHttpRequest";
export const CSRF_HEADERS = { [CSRF_HEADER_NAME]: CSRF_HEADER_VALUE } as const;
