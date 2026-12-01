import { act, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const { oauthNonce } = vi.hoisted(() => ({ oauthNonce: vi.fn() }));
vi.mock("../api/auth", () => ({ authApi: { oauthNonce } }));
vi.mock("../configuration/Environment", () => ({
  default: { google_client: "client-123" },
  getFrontendUrl: () => "http://localhost:3000",
}));

const { useGoogleSignIn, GOOGLE_OAUTH_MESSAGE } =
  await import("./useGoogleSignIn");

interface FakePopup {
  location: { href: string };
  close: ReturnType<typeof vi.fn>;
}

let popup: FakePopup;
let openSpy: ReturnType<typeof vi.spyOn>;

beforeEach(() => {
  popup = { location: { href: "about:blank" }, close: vi.fn() };
  openSpy = vi
    .spyOn(window, "open")
    .mockImplementation(() => popup as unknown as Window);
  oauthNonce.mockReset();
  oauthNonce.mockResolvedValue({
    data: { nonce: "server-nonce", expiresIn: 600 },
  });
});

afterEach(() => {
  openSpy.mockRestore();
});

function stateFrom(href: string): string {
  return new URL(href).searchParams.get("state") ?? "";
}

function post(data: unknown, source: unknown = popup) {
  const event = new MessageEvent("message", {
    data,
    origin: window.location.origin,
  });
  // jsdom only accepts real windows/ports in the init dict.
  Object.defineProperty(event, "source", { value: source });
  window.dispatchEvent(event);
}

async function startSignIn(onIdToken = vi.fn(), onError = vi.fn()) {
  const { result } = renderHook(() => useGoogleSignIn(onIdToken, onError));
  act(() => result.current.start());
  await waitFor(() =>
    expect(popup.location.href).toContain("accounts.google.com")
  );
  return { onIdToken, onError, state: stateFrom(popup.location.href) };
}

describe("useGoogleSignIn", () => {
  it("opens the popup synchronously, then navigates with the server nonce and a state", async () => {
    const { state } = await startSignIn();

    expect(openSpy).toHaveBeenCalledWith(
      "about:blank",
      "GoogleLogin",
      expect.any(String)
    );
    expect(oauthNonce).toHaveBeenCalledWith("google");
    const url = new URL(popup.location.href);
    expect(url.searchParams.get("nonce")).toBe("server-nonce");
    expect(url.searchParams.get("response_type")).toBe("id_token");
    expect(url.searchParams.get("redirect_uri")).toBe(
      "http://localhost:3000/auth/google"
    );
    expect(state).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("delivers the token from its own popup with the matching state", async () => {
    const { onIdToken, state } = await startSignIn();

    post({ type: GOOGLE_OAUTH_MESSAGE, token: "id-token", state });

    expect(onIdToken).toHaveBeenCalledWith("id-token");
    expect(popup.close).toHaveBeenCalled();
  });

  it("ignores a message with the wrong state", async () => {
    const { onIdToken } = await startSignIn();

    post({ type: GOOGLE_OAUTH_MESSAGE, token: "injected", state: "forged" });

    expect(onIdToken).not.toHaveBeenCalled();
  });

  it("ignores a message from another window", async () => {
    const { onIdToken, state } = await startSignIn();

    post({ type: GOOGLE_OAUTH_MESSAGE, token: "injected", state }, window);

    expect(onIdToken).not.toHaveBeenCalled();
  });

  it("reports a blocked popup", () => {
    openSpy.mockImplementation(() => null);
    const onError = vi.fn();
    const { result } = renderHook(() => useGoogleSignIn(vi.fn(), onError));

    act(() => result.current.start());

    expect(onError).toHaveBeenCalledWith(expect.stringMatching(/blocked/i));
    expect(oauthNonce).not.toHaveBeenCalled();
  });

  it("closes the popup and reports when the nonce request fails", async () => {
    oauthNonce.mockRejectedValue(new Error("network"));
    const onError = vi.fn();
    const { result } = renderHook(() => useGoogleSignIn(vi.fn(), onError));

    act(() => result.current.start());

    await waitFor(() => expect(onError).toHaveBeenCalled());
    expect(popup.close).toHaveBeenCalled();
    expect(popup.location.href).toBe("about:blank");
  });
});
