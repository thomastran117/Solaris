/**
 * Reads (never verifies) a JWT's payload in the browser. Only for client-side
 * decisions such as "is this already expired" or "did the signed-in user change";
 * the backend remains the authority on every token.
 */
export interface JwtClaims {
  sub?: string;
  exp?: number;
  sid?: string;
}

export function decodeJwtPayload(token: string): JwtClaims | null {
  const part = token.split(".")[1];
  if (!part) return null;
  try {
    // JWTs use base64url without padding; atob() needs standard base64.
    const b64 = part.replace(/-/g, "+").replace(/_/g, "/");
    const padded = b64 + "=".repeat((4 - (b64.length % 4)) % 4);
    const json = decodeURIComponent(
      Array.from(
        atob(padded),
        (c) => `%${c.charCodeAt(0).toString(16).padStart(2, "0")}`
      ).join("")
    );
    const claims: unknown = JSON.parse(json);
    return claims && typeof claims === "object" ? (claims as JwtClaims) : null;
  } catch {
    return null;
  }
}

export function isJwtExpired(token: string, now = Date.now()): boolean {
  const claims = decodeJwtPayload(token);
  if (!claims) return true;
  return typeof claims.exp === "number" && claims.exp * 1000 < now;
}
