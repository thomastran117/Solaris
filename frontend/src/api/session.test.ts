import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import axios from "axios";
import { makeStore } from "../stores";
import { setCredentials } from "../stores/authSlice";
import { QueryClient } from "@tanstack/react-query";
import { bindApiQueryClient, bindApiStore } from "./authBridge";
import { endSession, REFRESH_LOCK_NAME, refreshSession } from "./session";

/** Listens like another tab would: a second channel instance receives this tab's posts. */
function otherTab() {
  const messages: unknown[] = [];
  const ch = new BroadcastChannel("shopwave-auth");
  ch.onmessage = (e) => messages.push(e.data);
  return {
    messages,
    settle: () => new Promise((r) => setTimeout(r, 20)),
    close: () => ch.close(),
  };
}

vi.mock("axios");
const mockPost = vi.mocked(axios.post);

// Structurally valid JWTs whose exp is far in the future (setCredentials drops expired tokens).
const jwtFor = (sub: string) =>
  `h.${btoa(JSON.stringify({ sub, exp: 4_102_444_800 }))}.s`;
const token = jwtFor("user-a");

function envelope(data: unknown) {
  return {
    data: { success: true, message: "ok", data, error: null, meta: null },
  };
}

describe("refreshSession", () => {
  let store: ReturnType<typeof makeStore>;

  let queryClient: QueryClient;

  beforeEach(() => {
    store = makeStore();
    bindApiStore(store);
    queryClient = new QueryClient();
    bindApiQueryClient(queryClient);
  });
  afterEach(() => {
    mockPost.mockReset();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("shares one in-flight refresh between concurrent callers (refresh tokens are single-use)", async () => {
    let resolve!: (v: unknown) => void;
    mockPost.mockReturnValue(new Promise((r) => (resolve = r)) as never);

    const a = refreshSession();
    const b = refreshSession();
    expect(mockPost).toHaveBeenCalledTimes(1);

    resolve(
      envelope({
        accessToken: token,
        email: "a@b.c",
        role: "USER",
        tier: "FREE",
      })
    );
    await expect(a).resolves.toBe(token);
    await expect(b).resolves.toBe(token);
    expect(store.getState().auth).toMatchObject({
      accessToken: token,
      email: "a@b.c",
      role: "USER",
    });
  });

  it("starts a new request once the previous one settled", async () => {
    mockPost.mockResolvedValue(envelope({ accessToken: token }) as never);
    await refreshSession();
    await refreshSession();
    expect(mockPost).toHaveBeenCalledTimes(2);
  });

  it("clears credentials and rejects when the cookie is missing or expired", async () => {
    store.dispatch(setCredentials({ accessToken: token, email: "a@b.c" }));
    mockPost.mockRejectedValue(new Error("401") as never);
    await expect(refreshSession()).rejects.toThrow("401");
    expect(store.getState().auth.accessToken).toBeNull();
    expect(store.getState().auth.email).toBeNull();
  });

  it("rejects a success response that carries no token", async () => {
    mockPost.mockResolvedValue(envelope({}) as never);
    await expect(refreshSession()).rejects.toThrow();
    expect(store.getState().auth.accessToken).toBeNull();
  });

  it("sends the CSRF header with the refresh", async () => {
    mockPost.mockResolvedValue(envelope({ accessToken: token }) as never);
    await refreshSession();
    expect(mockPost).toHaveBeenCalledWith(
      expect.stringMatching(/\/auth\/refresh$/),
      {},
      expect.objectContaining({
        withCredentials: true,
        headers: expect.objectContaining({
          "X-Requested-With": "XMLHttpRequest",
        }),
      })
    );
  });

  it("runs the refresh inside a cross-tab Web Lock when available", async () => {
    const request = vi.fn((_name: string, task: () => Promise<unknown>) =>
      task()
    );
    vi.stubGlobal("navigator", { ...navigator, locks: { request } });
    mockPost.mockResolvedValue(envelope({ accessToken: token }) as never);

    await expect(refreshSession()).resolves.toBe(token);

    expect(request).toHaveBeenCalledWith(
      REFRESH_LOCK_NAME,
      expect.any(Function)
    );
  });

  it("records the signed-in user from the token", async () => {
    mockPost.mockResolvedValue(envelope({ accessToken: token }) as never);
    await refreshSession();
    expect(store.getState().auth.userId).toBe("user-a");
  });

  it("drops cached data when the cookie now belongs to another user", async () => {
    store.dispatch(setCredentials({ accessToken: token }));
    queryClient.setQueryData(["orders"], ["user-a's order"]);
    mockPost.mockResolvedValue(
      envelope({ accessToken: jwtFor("user-b") }) as never
    );

    await refreshSession();

    expect(store.getState().auth.userId).toBe("user-b");
    expect(queryClient.getQueryData(["orders"])).toBeUndefined();
  });

  it("keeps cached data when the same user refreshes", async () => {
    store.dispatch(setCredentials({ accessToken: token }));
    queryClient.setQueryData(["orders"], ["mine"]);
    mockPost.mockResolvedValue(
      envelope({ accessToken: jwtFor("user-a") }) as never
    );

    await refreshSession();

    expect(queryClient.getQueryData(["orders"])).toEqual(["mine"]);
  });

  it("drops a signed-in user's cached data when the session cannot be restored", async () => {
    store.dispatch(setCredentials({ accessToken: token }));
    queryClient.setQueryData(["orders"], ["private"]);
    mockPost.mockRejectedValue(new Error("401") as never);

    await expect(refreshSession()).rejects.toThrow();

    expect(queryClient.getQueryData(["orders"])).toBeUndefined();
  });

  it("keeps an anonymous visitor's server-hydrated cache when restore fails", async () => {
    queryClient.setQueryData(["product", "p1"], { name: "Public" });
    mockPost.mockRejectedValue(new Error("401") as never);

    await expect(refreshSession()).rejects.toThrow();

    expect(queryClient.getQueryData(["product", "p1"])).toEqual({
      name: "Public",
    });
  });

  it("does not broadcast when a refresh fails", async () => {
    const tab = otherTab();
    store.dispatch(setCredentials({ accessToken: token }));
    mockPost.mockRejectedValue(new Error("network") as never);

    await expect(refreshSession()).rejects.toThrow();
    await tab.settle();

    expect(tab.messages).toEqual([]);
    tab.close();
  });
});

describe("endSession", () => {
  it("clears credentials and cache, and tells other tabs when asked", async () => {
    const store = makeStore();
    bindApiStore(store);
    const queryClient = new QueryClient();
    bindApiQueryClient(queryClient);
    const tab = otherTab();
    store.dispatch(setCredentials({ accessToken: token, email: "a@b.c" }));
    queryClient.setQueryData(["profile"], { email: "a@b.c" });

    endSession({ broadcast: true });
    await tab.settle();

    expect(store.getState().auth).toMatchObject({
      accessToken: null,
      userId: null,
      email: null,
    });
    expect(queryClient.getQueryData(["profile"])).toBeUndefined();
    expect(tab.messages).toEqual([{ type: "signed-out" }]);
    tab.close();
  });
});
