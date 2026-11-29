import { describe, expect, it } from "vitest";
import { decodeJwtPayload, isJwtExpired } from "./jwt";

/** Encodes like a real JWT: base64url without padding. */
function b64url(value: unknown): string {
  return btoa(
    String.fromCharCode(...new TextEncoder().encode(JSON.stringify(value)))
  )
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "");
}

const jwt = (claims: unknown) => `h.${b64url(claims)}.sig`;

describe("decodeJwtPayload", () => {
  it("reads claims from a base64url payload", () => {
    expect(decodeJwtPayload(jwt({ sub: "u1", sid: "s1" }))).toEqual({
      sub: "u1",
      sid: "s1",
    });
  });

  it("handles payloads whose encoding uses - and _ (which plain atob rejects)", () => {
    // "?>~" in a claim produces 62/63 sextets, i.e. '-' and '_' in base64url.
    const token = jwt({ sub: "u1", email: "a?>~b@example.test" });
    expect(token).toMatch(/[-_]/);
    expect(decodeJwtPayload(token)?.sub).toBe("u1");
  });

  it("decodes UTF-8 claims", () => {
    expect(decodeJwtPayload(jwt({ sub: "ü-é" }))?.sub).toBe("ü-é");
  });

  it("returns null for malformed tokens", () => {
    expect(decodeJwtPayload("not-a-jwt")).toBeNull();
    expect(decodeJwtPayload("h.%%%.s")).toBeNull();
    expect(decodeJwtPayload(`h.${b64url("string")}.s`)).toBeNull();
  });
});

describe("isJwtExpired", () => {
  it("compares exp with now", () => {
    const now = 1_700_000_000_000;
    expect(isJwtExpired(jwt({ exp: now / 1000 - 1 }), now)).toBe(true);
    expect(isJwtExpired(jwt({ exp: now / 1000 + 60 }), now)).toBe(false);
  });

  it("treats an unreadable token as expired", () => {
    expect(isJwtExpired("garbage")).toBe(true);
  });
});
