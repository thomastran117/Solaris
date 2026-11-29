import { render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import AuthCallback from "../AuthCallback";
import { OAUTH_CALLBACK_MESSAGE } from "../../hooks/useOAuthPopup";

const originalOpener = window.opener;

function setHash(hash: string, path = "/auth/google") {
  window.history.replaceState(null, "", `${path}${hash}`);
}

let closeSpy: ReturnType<typeof vi.spyOn>;

beforeEach(() => {
  closeSpy = vi.spyOn(window, "close").mockImplementation(() => {});
});

afterEach(() => {
  closeSpy.mockRestore();
  Object.defineProperty(window, "opener", {
    value: originalOpener,
    configurable: true,
  });
  window.history.replaceState(null, "", "/");
});

function withOpener() {
  const opener = { postMessage: vi.fn() };
  Object.defineProperty(window, "opener", {
    value: opener,
    configurable: true,
  });
  return opener;
}

describe("AuthCallback", () => {
  it("posts the token, provider and state to the opener and closes", () => {
    const opener = withOpener();
    setHash("#id_token=tok-1&state=st-1", "/auth/microsoft");

    render(<AuthCallback provider="microsoft" />);

    expect(opener.postMessage).toHaveBeenCalledWith(
      {
        type: OAUTH_CALLBACK_MESSAGE,
        provider: "microsoft",
        token: "tok-1",
        state: "st-1",
      },
      window.location.origin
    );
    expect(closeSpy).toHaveBeenCalled();
  });

  it("scrubs the token from the address bar before anything else", () => {
    withOpener();
    setHash("#id_token=tok-1&state=st-1");

    render(<AuthCallback provider="google" />);

    expect(window.location.hash).toBe("");
    expect(window.location.pathname).toBe("/auth/google");
  });

  it("discards the token when opened without an opener", () => {
    Object.defineProperty(window, "opener", {
      value: null,
      configurable: true,
    });
    setHash("#id_token=tok-1&state=st-1");

    render(<AuthCallback provider="google" />);

    expect(screen.getByText(/Google sign-in failed/)).toBeInTheDocument();
    expect(window.location.hash).toBe("");
    expect(closeSpy).not.toHaveBeenCalled();
  });

  it("does not forward a token without a state", () => {
    const opener = withOpener();
    setHash("#id_token=tok-1");

    render(<AuthCallback provider="google" />);

    expect(opener.postMessage).not.toHaveBeenCalled();
    expect(
      screen.getByText(/didn't receive a sign-in token/)
    ).toBeInTheDocument();
  });

  it("explains a provider error such as a cancelled consent", () => {
    const opener = withOpener();
    setHash("#error=access_denied&state=st-1", "/auth/microsoft");

    render(<AuthCallback provider="microsoft" />);

    expect(opener.postMessage).not.toHaveBeenCalled();
    expect(
      screen.getByText(/Microsoft sign-in was cancelled/)
    ).toBeInTheDocument();
  });
});
