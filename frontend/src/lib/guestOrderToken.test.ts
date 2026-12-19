import { beforeEach, describe, expect, it } from "vitest";
import {
  readGuestOrderToken,
  saveGuestOrderToken,
  subscribeGuestOrderTokens,
  takeGuestOrderToken,
} from "./guestOrderToken";

beforeEach(() => {
  window.sessionStorage.clear();
  window.history.replaceState(null, "", "/guest/orders/o1");
});

describe("guest order tokens", () => {
  it("keeps a token per order for this tab", () => {
    saveGuestOrderToken("o1", "tok-1");
    expect(readGuestOrderToken("o1")).toBe("tok-1");
    expect(readGuestOrderToken("o2")).toBeNull();
  });

  it("takes the token out of the link's fragment and the address bar", () => {
    window.history.replaceState(
      null,
      "",
      "/guest/orders/o1?x=1#token=abc_DEF-123"
    );
    expect(takeGuestOrderToken("o1")).toBe("abc_DEF-123");
    expect(window.location.hash).toBe("");
    expect(window.location.search).toBe("?x=1");
    expect(readGuestOrderToken("o1")).toBe("abc_DEF-123");
  });

  it("falls back to the remembered token when the link has none", () => {
    saveGuestOrderToken("o1", "tok-1");
    expect(takeGuestOrderToken("o1")).toBe("tok-1");
  });

  it("tells subscribers when a token is saved", () => {
    let calls = 0;
    const unsubscribe = subscribeGuestOrderTokens(() => calls++);
    saveGuestOrderToken("o1", "tok-1");
    unsubscribe();
    saveGuestOrderToken("o1", "tok-2");
    expect(calls).toBe(1);
  });
});
