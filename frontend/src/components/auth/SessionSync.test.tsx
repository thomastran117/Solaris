import { waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderWithProviders, signedIn } from "../../test/renderWithProviders";

const { refreshSession } = vi.hoisted(() => ({ refreshSession: vi.fn() }));
vi.mock("../../api/session", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api/session")>();
  return { ...actual, refreshSession };
});

const SessionSync = (await import("./SessionSync")).default;

let otherTab: BroadcastChannel;

beforeEach(() => {
  otherTab = new BroadcastChannel("shopwave-auth");
  refreshSession.mockReset();
  refreshSession.mockResolvedValue("new-token");
});

afterEach(() => {
  otherTab.close();
});

describe("SessionSync", () => {
  it("signs this tab out, and drops its cached data, when another tab signs out", async () => {
    const { store, queryClient } = renderWithProviders(<SessionSync />, {
      auth: signedIn({ userId: "user-a" }),
    });
    queryClient.setQueryData(["orders"], ["private"]);

    otherTab.postMessage({ type: "signed-out" });

    await waitFor(() => expect(store.getState().auth.accessToken).toBeNull());
    expect(queryClient.getQueryData(["orders"])).toBeUndefined();
  });

  it("adopts the session when another tab signs in as a different user", async () => {
    renderWithProviders(<SessionSync />, {
      auth: signedIn({ userId: "user-a" }),
    });

    otherTab.postMessage({ type: "signed-in", userId: "user-b" });

    await waitFor(() => expect(refreshSession).toHaveBeenCalledTimes(1));
  });

  it("picks up a sign-in from another tab while anonymous", async () => {
    renderWithProviders(<SessionSync />);

    otherTab.postMessage({ type: "signed-in", userId: "user-a" });

    await waitFor(() => expect(refreshSession).toHaveBeenCalledTimes(1));
  });

  it("ignores another tab's sign-in as the same user", async () => {
    renderWithProviders(<SessionSync />, {
      auth: signedIn({ userId: "user-a" }),
    });

    otherTab.postMessage({ type: "signed-in", userId: "user-a" });
    await new Promise((r) => setTimeout(r, 30));

    expect(refreshSession).not.toHaveBeenCalled();
  });

  it("ignores malformed messages", async () => {
    const { store } = renderWithProviders(<SessionSync />, {
      auth: signedIn({ userId: "user-a" }),
    });

    otherTab.postMessage({ type: "signed-in" });
    otherTab.postMessage("signed-out");
    await new Promise((r) => setTimeout(r, 30));

    expect(refreshSession).not.toHaveBeenCalled();
    expect(store.getState().auth.accessToken).toBe("token");
  });
});
