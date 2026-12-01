import { act, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const { oauthNonce } = vi.hoisted(() => ({ oauthNonce: vi.fn() }));
vi.mock("../api/auth", () => ({ authApi: { oauthNonce } }));
vi.mock("../configuration/Environment", () => ({
  default: {
    google_client: "google-client",
    ms_client: "ms-client",
    msal_authority: "https://login.microsoftonline.com/tenant-1/",
  },
  getFrontendUrl: () => "http://localhost:3000",
}));

const { useOAuthPopup, OAUTH_CALLBACK_MESSAGE } =
  await import("./useOAuthPopup");
type Provider = "google" | "microsoft";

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

function post(data: unknown, source: unknown = popup) {
  const event = new MessageEvent("message", {
    data,
    origin: window.location.origin,
  });
  // jsdom only accepts real windows/ports in the init dict.
  Object.defineProperty(event, "source", { value: source });
  window.dispatchEvent(event);
}

async function startSignIn(provider: Provider = "google") {
  const onIdToken = vi.fn();
  const onError = vi.fn();
  const { result } = renderHook(() =>
    useOAuthPopup(provider, onIdToken, onError)
  );
  act(() => result.current.start());
  await waitFor(() => expect(popup.location.href).not.toBe("about:blank"));
  const url = new URL(popup.location.href);
  return {
    onIdToken,
    onError,
    url,
    state: url.searchParams.get("state") ?? "",
  };
}

const message = (overrides: Record<string, unknown>) => ({
  type: OAUTH_CALLBACK_MESSAGE,
  provider: "google",
  token: "id-token",
  ...overrides,
});

describe("useOAuthPopup", () => {
  it("opens the popup synchronously, then navigates to Google with the server nonce and a state", async () => {
    const { url, state } = await startSignIn("google");

    expect(openSpy).toHaveBeenCalledWith(
      "about:blank",
      "GoogleLogin",
      expect.any(String)
    );
    expect(oauthNonce).toHaveBeenCalledWith("google");
    expect(url.origin + url.pathname).toBe(
      "https://accounts.google.com/o/oauth2/v2/auth"
    );
    expect(url.searchParams.get("nonce")).toBe("server-nonce");
    expect(url.searchParams.get("response_type")).toBe("id_token");
    expect(url.searchParams.get("redirect_uri")).toBe(
      "http://localhost:3000/auth/google"
    );
    expect(state).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("builds the Microsoft authorize URL from the configured authority with a fragment response", async () => {
    const { url } = await startSignIn("microsoft");

    expect(oauthNonce).toHaveBeenCalledWith("microsoft");
    expect(url.origin + url.pathname).toBe(
      "https://login.microsoftonline.com/tenant-1/oauth2/v2.0/authorize"
    );
    expect(url.searchParams.get("client_id")).toBe("ms-client");
    expect(url.searchParams.get("response_mode")).toBe("fragment");
    expect(url.searchParams.get("redirect_uri")).toBe(
      "http://localhost:3000/auth/microsoft"
    );
  });

  it("delivers the token from its own popup with the matching provider and state", async () => {
    const { onIdToken, state } = await startSignIn();

    post(message({ state }));

    expect(onIdToken).toHaveBeenCalledWith("id-token");
    expect(popup.close).toHaveBeenCalled();
  });

  it("ignores a message with the wrong state", async () => {
    const { onIdToken } = await startSignIn();
    post(message({ state: "forged" }));
    expect(onIdToken).not.toHaveBeenCalled();
  });

  it("ignores a message for another provider", async () => {
    const { onIdToken, state } = await startSignIn("google");
    post(message({ state, provider: "microsoft" }));
    expect(onIdToken).not.toHaveBeenCalled();
  });

  it("ignores a message from another window", async () => {
    const { onIdToken, state } = await startSignIn();
    post(message({ state }), window);
    expect(onIdToken).not.toHaveBeenCalled();
  });

  it("ignores malformed messages", async () => {
    const { onIdToken, state } = await startSignIn();
    post({ type: OAUTH_CALLBACK_MESSAGE, provider: "google", state });
    post("id-token");
    expect(onIdToken).not.toHaveBeenCalled();
  });

  it("reports a blocked popup", () => {
    openSpy.mockImplementation(() => null);
    const onError = vi.fn();
    const { result } = renderHook(() =>
      useOAuthPopup("google", vi.fn(), onError)
    );

    act(() => result.current.start());

    expect(onError).toHaveBeenCalledWith(expect.stringMatching(/blocked/i));
    expect(oauthNonce).not.toHaveBeenCalled();
  });

  it("closes the popup and reports when the nonce request fails", async () => {
    oauthNonce.mockRejectedValue(new Error("network"));
    const onError = vi.fn();
    const { result } = renderHook(() =>
      useOAuthPopup("microsoft", vi.fn(), onError)
    );

    act(() => result.current.start());

    await waitFor(() => expect(onError).toHaveBeenCalled());
    expect(popup.close).toHaveBeenCalled();
    expect(popup.location.href).toBe("about:blank");
  });
});
