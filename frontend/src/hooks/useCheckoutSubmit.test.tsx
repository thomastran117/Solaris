import { act, renderHook } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { CreateOrderRequest } from "../types/order";

const { create, guestCreate } = vi.hoisted(() => ({
  create: vi.fn(),
  guestCreate: vi.fn(),
}));
vi.mock("../api/orders", () => ({ ordersApi: { create } }));
vi.mock("../api/guestOrders", () => ({
  guestOrdersApi: { create: guestCreate },
}));
const { readGuestOrderToken } = await import("../lib/guestOrderToken");

const { useCheckoutSubmit, checkoutFingerprint } =
  await import("./useCheckoutSubmit");

const request: CreateOrderRequest = {
  items: [{ productId: "p1", variantId: null, quantity: 1 }],
  currency: "USD",
  expectedTotalCents: 1000,
  fulfillmentMethod: "DELIVERY",
  shipRecipientName: "Sam",
};

const ORDER = { id: "o1", status: "RESERVED" };

function httpError(status: number) {
  return Object.assign(new Error(`HTTP ${status}`), {
    isAxiosError: true,
    response: { status, data: {} },
    apiMessage: `status ${status}`,
  });
}
const networkError = () =>
  Object.assign(new Error("Network Error"), { isAxiosError: true });

const keysUsed = () => create.mock.calls.map((call) => call[1] as string);

function setup() {
  return renderHook(() => useCheckoutSubmit({ retryDelaysMs: [0, 0] }));
}

beforeEach(() => {
  create.mockReset();
  guestCreate.mockReset();
  window.sessionStorage.clear();
});

describe("useCheckoutSubmit", () => {
  it("creates the order with an idempotency key and then forgets the key", async () => {
    create.mockResolvedValue({ data: ORDER });
    const { result } = setup();
    let outcome;
    await act(async () => {
      outcome = await result.current.submit(request);
    });
    expect(outcome).toEqual({ kind: "created", order: ORDER });
    expect(keysUsed()[0]).toMatch(/^[0-9a-f-]{36}$/);
    expect(window.sessionStorage.length).toBe(0);
  });

  it("retries a lost response with the same key", async () => {
    create
      .mockRejectedValueOnce(networkError())
      .mockResolvedValueOnce({ data: ORDER });
    const { result } = setup();
    let outcome;
    await act(async () => {
      outcome = await result.current.submit(request);
    });
    expect(outcome).toMatchObject({ kind: "created" });
    const [first, second] = keysUsed();
    expect(second).toBe(first);
  });

  it("keeps the key and waits while a lost request is still in flight (409)", async () => {
    create
      .mockRejectedValueOnce(networkError())
      .mockRejectedValueOnce(httpError(409))
      .mockResolvedValueOnce({ data: ORDER });
    const { result } = setup();
    await act(async () => {
      await result.current.submit(request);
    });
    expect(new Set(keysUsed()).size).toBe(1);
    expect(create).toHaveBeenCalledTimes(3);
  });

  it("keeps the key after retries run out so a later retry can't duplicate", async () => {
    create.mockRejectedValue(networkError());
    const { result } = setup();
    let outcome;
    await act(async () => {
      outcome = await result.current.submit(request);
    });
    expect(outcome).toMatchObject({ kind: "error" });
    const first = keysUsed()[0];

    create.mockReset().mockResolvedValue({ data: ORDER });
    // A fresh hook instance stands in for a page reload.
    const reloaded = setup();
    await act(async () => {
      await reloaded.result.current.submit(request);
    });
    expect(keysUsed()[0]).toBe(first);
  });

  it("keeps an unresolved key on a 409 after a reload instead of rotating", async () => {
    create.mockRejectedValue(networkError());
    const { result } = setup();
    await act(async () => {
      await result.current.submit(request);
    });
    const first = keysUsed()[0];

    // After the reload the earlier attempt is still running on the server.
    create.mockReset().mockRejectedValue(httpError(409));
    const reloaded = setup();
    let outcome;
    await act(async () => {
      outcome = await reloaded.result.current.submit(request);
    });
    expect(outcome).toMatchObject({
      kind: "error",
      message: expect.stringContaining("still being processed"),
    });
    expect(new Set(keysUsed())).toEqual(new Set([first]));

    // A later submit must still not mint a new key and risk a second order.
    create.mockReset().mockResolvedValue({ data: ORDER });
    const again = setup();
    await act(async () => {
      await again.result.current.submit(request);
    });
    expect(keysUsed()).toEqual([first]);
    expect(window.sessionStorage.length).toBe(0);
  });

  it("treats a 409 on a fresh key as a business conflict and rotates", async () => {
    create.mockRejectedValueOnce(httpError(409));
    const { result } = setup();
    let outcome;
    await act(async () => {
      outcome = await result.current.submit(request);
    });
    expect(outcome).toEqual({ kind: "error", message: "status 409" });
    expect(create).toHaveBeenCalledTimes(1);

    create.mockResolvedValueOnce({ data: ORDER });
    await act(async () => {
      await result.current.submit(request);
    });
    const [first, second] = keysUsed();
    expect(second).not.toBe(first);
  });

  it("reports step-up (428) and rotates the key for the confirmed retry", async () => {
    create.mockRejectedValueOnce(httpError(428));
    const { result } = setup();
    let outcome;
    await act(async () => {
      outcome = await result.current.submit(request);
    });
    expect(outcome).toEqual({ kind: "stepUp" });

    create.mockResolvedValueOnce({ data: ORDER });
    await act(async () => {
      await result.current.submit({ ...request, riskVerificationToken: "tok" });
    });
    const [first, second] = keysUsed();
    expect(second).not.toBe(first);
    expect(create.mock.calls[1][0]).toMatchObject({
      riskVerificationToken: "tok",
    });
  });

  it("ignores a second submit while one is in flight", async () => {
    let resolve!: (value: unknown) => void;
    create.mockImplementation(() => new Promise((r) => (resolve = r)));
    const { result } = setup();
    let first: Promise<unknown>;
    let second: unknown;
    await act(async () => {
      first = result.current.submit(request);
      second = await result.current.submit(request);
    });
    expect(second).toBeNull();
    await act(async () => {
      resolve({ data: ORDER });
      await first;
    });
    expect(create).toHaveBeenCalledTimes(1);
  });

  it("ignores the step-up token when fingerprinting the cart", () => {
    expect(checkoutFingerprint(request)).toBe(
      checkoutFingerprint({ ...request, riskVerificationToken: "abc" })
    );
    expect(checkoutFingerprint(request)).not.toBe(
      checkoutFingerprint({ ...request, currency: "CAD" })
    );
  });

  describe("as a guest", () => {
    const captchaError = () =>
      Object.assign(new Error("HTTP 400"), {
        isAxiosError: true,
        response: {
          status: 400,
          data: { error: { code: "CAPTCHA_REJECTED" } },
        },
      });
    const guestKeys = () => guestCreate.mock.calls.map((call) => call[1]);

    function guest() {
      let n = 0;
      return {
        contactEmail: " Guest@Example.test ",
        captcha: vi.fn(() => Promise.resolve(`captcha-${++n}`)),
      };
    }

    it("sends the email and a captcha, and keeps the order's token", async () => {
      guestCreate.mockResolvedValue({
        data: { order: ORDER, accessToken: "tok-abc" },
      });
      const { result } = setup();
      let outcome;
      await act(async () => {
        outcome = await result.current.submit(request, undefined, guest());
      });
      expect(outcome).toEqual({ kind: "created", order: ORDER });
      expect(create).not.toHaveBeenCalled();
      expect(guestCreate.mock.calls[0][0]).toEqual({
        contactEmail: "Guest@Example.test",
        captcha: "captcha-1",
        order: request,
      });
      expect(readGuestOrderToken("o1")).toBe("tok-abc");
    });

    it("gets a fresh captcha for each retry of a lost response", async () => {
      guestCreate
        .mockRejectedValueOnce(networkError())
        .mockResolvedValueOnce({ data: { order: ORDER, accessToken: "t" } });
      const { result } = setup();
      await act(async () => {
        await result.current.submit(request, undefined, guest());
      });
      const [first, second] = guestCreate.mock.calls;
      expect(first[0].captcha).toBe("captcha-1");
      expect(second[0].captcha).toBe("captcha-2");
      expect(second[1]).toBe(first[1]);
    });

    it("keeps the key when the captcha is refused after a lost response", async () => {
      guestCreate
        .mockRejectedValueOnce(networkError())
        .mockRejectedValueOnce(captchaError());
      const { result } = setup();
      let outcome;
      await act(async () => {
        outcome = await result.current.submit(request, undefined, guest());
      });
      expect(outcome).toMatchObject({
        kind: "error",
        message: expect.stringMatching(/won't be charged twice/),
      });
      // A later attempt reuses the key, so the first order can't be duplicated.
      guestCreate.mockResolvedValueOnce({
        data: { order: ORDER, accessToken: "t" },
      });
      await act(async () => {
        await result.current.submit(request, undefined, guest());
      });
      expect(new Set(guestKeys()).size).toBe(1);
    });

    it("rotates the key when a first attempt's captcha is refused", async () => {
      guestCreate
        .mockRejectedValueOnce(captchaError())
        .mockResolvedValueOnce({ data: { order: ORDER, accessToken: "t" } });
      const { result } = setup();
      await act(async () => {
        await result.current.submit(request, undefined, guest());
      });
      await act(async () => {
        await result.current.submit(request, undefined, guest());
      });
      const [first, second] = guestKeys();
      expect(second).not.toBe(first);
    });

    it("sends nothing when the captcha can't load", async () => {
      const { result } = setup();
      let outcome;
      await act(async () => {
        outcome = await result.current.submit(request, undefined, {
          contactEmail: "g@example.test",
          captcha: () => Promise.reject(new Error("blocked")),
        });
      });
      expect(outcome).toMatchObject({ kind: "error" });
      expect(guestCreate).not.toHaveBeenCalled();
    });

    it("binds the key to the email address", () => {
      expect(checkoutFingerprint(request, "a@example.test")).not.toBe(
        checkoutFingerprint(request, "b@example.test")
      );
      expect(checkoutFingerprint(request, " A@Example.test")).toBe(
        checkoutFingerprint(request, "a@example.test")
      );
      expect(checkoutFingerprint(request, "a@example.test")).not.toBe(
        checkoutFingerprint(request)
      );
    });
  });
});
