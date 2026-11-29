import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AxiosAdapter, InternalAxiosRequestConfig } from "axios";

const { refreshSession } = vi.hoisted(() => ({ refreshSession: vi.fn() }));
vi.mock("./api/session", () => ({ refreshSession }));

const api = (await import("./api")).default;

type Responder = (config: InternalAxiosRequestConfig) => {
  status: number;
  data?: unknown;
};

const calls: InternalAxiosRequestConfig[] = [];

function respondWith(responder: Responder) {
  const adapter: AxiosAdapter = async (config) => {
    calls.push(config);
    const { status, data = {} } = responder(config);
    const response = { data, status, statusText: "", headers: {}, config };
    if (status >= 400) {
      throw Object.assign(new Error(`HTTP ${status}`), {
        isAxiosError: true,
        config,
        response,
      });
    }
    return response;
  };
  api.defaults.adapter = adapter;
}

beforeEach(() => {
  calls.length = 0;
  refreshSession.mockReset();
});

afterEach(() => {
  delete api.defaults.adapter;
});

describe("api client", () => {
  it("sends the CSRF header on every request", async () => {
    respondWith(() => ({ status: 200 }));
    await api.get("/products");
    expect(calls[0].headers["X-Requested-With"]).toBe("XMLHttpRequest");
  });

  it("refreshes once on 401 and retries with the new token", async () => {
    refreshSession.mockResolvedValue("fresh");
    respondWith((c) =>
      c.headers.Authorization === "Bearer fresh"
        ? { status: 200 }
        : { status: 401 }
    );

    await expect(api.get("/orders")).resolves.toMatchObject({ status: 200 });

    expect(refreshSession).toHaveBeenCalledTimes(1);
    expect(calls).toHaveLength(2);
  });

  it("does not refresh on 403: it is a permission decision, not an expired token", async () => {
    respondWith(() => ({ status: 403 }));

    await expect(api.get("/admin/users")).rejects.toMatchObject({
      response: { status: 403 },
    });

    expect(refreshSession).not.toHaveBeenCalled();
  });

  it("never retries /auth/* calls, so login errors keep their envelope", async () => {
    respondWith(() => ({
      status: 401,
      data: {
        success: false,
        message: "Unauthorized",
        data: null,
        error: { code: "UNAUTHORIZED", details: null },
        meta: null,
      },
    }));

    const err = await api.post("/auth/login", {}).catch((e: unknown) => e);

    expect(refreshSession).not.toHaveBeenCalled();
    expect(err).toMatchObject({
      response: { status: 401 },
      apiError: { code: "UNAUTHORIZED" },
    });
  });

  it("refreshes for signed-in /auth endpoints such as sessions and devices", async () => {
    refreshSession.mockResolvedValue("fresh");
    respondWith((c) =>
      c.headers.Authorization === "Bearer fresh"
        ? { status: 200 }
        : { status: 401 }
    );

    await expect(api.get("/auth/sessions")).resolves.toMatchObject({
      status: 200,
    });
    expect(refreshSession).toHaveBeenCalledTimes(1);
  });

  it.each([
    "/auth/login",
    "/auth/refresh",
    "/auth/google",
    "/auth/oauth/nonce",
    "/auth/verify",
    "/auth/verify-device",
    "/auth/verify/resend",
    "/auth/password/forgot",
    "/auth/password/reset",
  ])("never refreshes for the credential endpoint %s", async (url) => {
    respondWith(() => ({ status: 401 }));
    await api.post(url, {}).catch(() => undefined);
    expect(refreshSession).not.toHaveBeenCalled();
  });

  it("rejects with the original 401 when the session cannot be restored", async () => {
    refreshSession.mockRejectedValue(new Error("refresh failed"));
    respondWith(() => ({ status: 401 }));

    await expect(api.get("/orders")).rejects.toMatchObject({
      response: { status: 401 },
    });
    expect(calls).toHaveLength(1);
  });
});
