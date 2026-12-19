import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { makeStore } from "../../stores";
import { hydrateCart, type CartLine } from "../../stores/cartSlice";
import { mockRouter, setMockUrl } from "../../test/nextNavigation";
import { renderWithProviders, signedIn } from "../../test/renderWithProviders";
import { saveCheckoutDraft } from "../../lib/checkoutDraft";
import { readGuestOrderToken } from "../../lib/guestOrderToken";
import type { PaymentStatus } from "../../types/order";
import type { CustomerAddress } from "../../types/address";

const {
  create,
  get,
  paymentStatus,
  guestCreate,
  guestGet,
  guestPaymentStatus,
  listAddresses,
  createAddress,
  quote,
  getCart,
  shippingRates,
} = vi.hoisted(() => ({
  shippingRates: vi.fn(),
  getCart: vi.fn(),
  create: vi.fn(),
  get: vi.fn(),
  paymentStatus: vi.fn(),
  guestCreate: vi.fn(),
  guestGet: vi.fn(),
  guestPaymentStatus: vi.fn(),
  listAddresses: vi.fn(),
  createAddress: vi.fn(),
  quote: vi.fn(),
}));
vi.mock("../../api/orders", () => ({
  ordersApi: {
    create,
    get,
    paymentStatus,
    getShippingRates: vi.fn(),
    confirmShippingRate: vi.fn(),
  },
}));
vi.mock("../../api/guestOrders", () => ({
  guestOrdersApi: {
    create: guestCreate,
    get: guestGet,
    paymentStatus: guestPaymentStatus,
    cancel: vi.fn(),
    resendLink: vi.fn(),
  },
}));
vi.mock("../../api/addresses", () => ({
  addressKeys: { all: ["addresses"] },
  addressesApi: { list: listAddresses, create: createAddress },
}));
vi.mock("../../api/checkout", async (original) => ({
  ...(await original<typeof import("../../api/checkout")>()),
  checkoutApi: { shippingRates },
}));
vi.mock("../../api/cart", async (original) => ({
  ...(await original<typeof import("../../api/cart")>()),
  cartApi: { get: getCart },
}));
vi.mock("../../api/pricing", () => ({ pricingApi: { quote } }));
vi.mock("@stripe/stripe-js", () => ({
  loadStripe: vi.fn(() => Promise.resolve(null)),
}));

const CheckoutPage = (await import("../CheckoutPage")).default;

const line: CartLine = {
  kind: "product",
  lineId: "p:p1:-",
  productId: "p1",
  variantId: null,
  variantLabel: null,
  name: "Aurora Headphones",
  thumbnailUrl: null,
  price: 199.99,
  currency: "USD",
  quantity: 1,
  companyId: "c1",
};

function renderCheckout(lines: CartLine[] = [line]) {
  const base = makeStore().getState();
  const store = makeStore({
    auth: { ...base.auth, ...signedIn(), sessionRestored: true },
  });
  store.dispatch(hydrateCart([]));
  getCart.mockResolvedValue({
    data: {
      skippedItems: 0,
      items: lines.map((l) => ({
        ...l,
        id: l.lineId,
        unitPrice: l.price,
        detail: null,
      })),
    },
  });
  return renderWithProviders(<CheckoutPage stripePublishableKey={null} />, {
    store,
  });
}

/** A guest: no session, and the cart kept in the browser. */
function renderGuestCheckout(lines: CartLine[] = [line]) {
  const store = makeStore();
  store.dispatch(hydrateCart(lines));
  return renderWithProviders(<CheckoutPage stripePublishableKey={null} />, {
    store: makeStore({
      auth: { ...store.getState().auth, sessionRestored: true },
      cart: store.getState().cart,
    }),
  });
}

function statusOf(status: PaymentStatus, receipt = "NONE") {
  return {
    data: {
      orderId: "o1",
      status,
      orderStatus: "RESERVED",
      totalAmount: 10,
      currency: "USD",
      holdExpiresAt: null,
      receipt,
    },
  };
}

const placedOrder = {
  id: "o1",
  status: "RESERVED",
  fulfillmentMethod: "PICKUP",
  items: [
    {
      id: "i1",
      productId: "p1",
      productName: "Aurora Headphones",
      variantId: null,
      variantTitle: null,
      quantity: 1,
      unitPrice: 10,
      discountAmount: 0,
      bundleName: null,
    },
  ],
  totalAmount: 10,
  currency: "USD",
  shippingCostCents: 0,
  paymentClientSecret: "pi_secret",
};

beforeEach(() => {
  create.mockReset();
  get.mockReset();
  paymentStatus.mockReset().mockResolvedValue(statusOf("PENDING"));
  guestCreate.mockReset();
  guestGet.mockReset();
  guestPaymentStatus.mockReset().mockResolvedValue(statusOf("PENDING"));
  createAddress.mockReset().mockResolvedValue({ data: {} });
  listAddresses.mockReset().mockResolvedValue({ data: [] });
  shippingRates.mockReset().mockResolvedValue({
    data: {
      shippingRequired: true,
      shippingQuoteId: "sq1",
      expiresAt: null,
      rates: [
        {
          rateId: "fast",
          carrier: "UPS",
          serviceName: "Express",
          serviceCode: "Express",
          estimatedDays: 1,
          totalCents: 2000,
          currency: "USD",
        },
        {
          rateId: "slow",
          carrier: "USPS",
          serviceName: "Ground",
          serviceCode: "Ground",
          estimatedDays: 5,
          totalCents: 500,
          currency: "USD",
        },
      ],
    },
  });
  quote.mockReset().mockResolvedValue({
    data: {
      subtotal: 199.99,
      promotionSavings: 0,
      couponSavings: 0,
      appliedCouponCode: null,
      taxSource: "NONE",
      taxAmount: 0,
      finalTotal: 199.99,
      currency: "USD",
      warnings: [],
      lines: [],
      appliedPromotions: [],
    },
  });
  window.sessionStorage.clear();
  window.localStorage.clear();
  setMockUrl("/checkout?currency=USD");
});

/** Continues once the shipping options and the final total have loaded. */
async function continueToPayment(user: ReturnType<typeof userEvent.setup>) {
  const button = screen.getByRole("button", { name: "Continue to payment" });
  await screen.findByText("USPS · Ground", {}, { timeout: 3000 });
  await waitFor(() => expect(button).toBeEnabled(), { timeout: 3000 });
  await user.click(button);
}

async function fillAddress(user: ReturnType<typeof userEvent.setup>) {
  await user.type(await screen.findByLabelText("Full name"), "Sam Shopper");
  await user.type(screen.getByLabelText("Street address"), "1 Main St");
  await user.type(screen.getByLabelText("City"), "Springfield");
  await user.type(screen.getByLabelText("State / province"), "IL");
  await user.type(screen.getByLabelText("Postal code"), "62701");
}

describe("CheckoutPage", () => {
  it("shows the empty state without items", async () => {
    renderCheckout([]);
    expect(await screen.findByText("Your cart is empty")).toBeInTheDocument();
  });

  it("validates the address before creating an order", async () => {
    const user = userEvent.setup();
    renderCheckout();
    await user.click(
      await screen.findByRole("button", { name: "Continue to payment" })
    );
    expect(
      await screen.findByText("Enter the recipient's name")
    ).toBeInTheDocument();
    expect(create).not.toHaveBeenCalled();
  });

  it("creates the order, clears those lines and moves to payment", async () => {
    create.mockResolvedValue({
      data: {
        id: "o1",
        status: "RESERVED",
        items: [],
        fulfillmentMethod: "DELIVERY",
      },
    });
    const user = userEvent.setup();
    const { queryClient } = renderCheckout();
    await fillAddress(user);
    // The server removes the ordered lines itself.
    getCart.mockResolvedValue({ data: { items: [], skippedItems: 0 } });
    await continueToPayment(user);

    await waitFor(() =>
      expect(mockRouter.replace).toHaveBeenCalledWith("/checkout?order=o1")
    );
    const [body, key] = create.mock.calls[0];
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(body).toMatchObject({
      currency: "USD",
      fulfillmentMethod: "DELIVERY",
      items: [{ productId: "p1", variantId: null, quantity: 1 }],
      shipRecipientName: "Sam Shopper",
      shipCountry: "US",
      // The cheapest rate is preselected, and the quoted total is what gets agreed to.
      shippingQuoteId: "sq1",
      shippingRateId: "slow",
      expectedTotalCents: 19999,
    });
    expect(quote.mock.lastCall![0]).toMatchObject({
      shippingAmount: 5,
      destinationState: "IL",
    });
    expect(queryClient.getQueryData(["cart", null])).toEqual([]);
    // "Save this address" is on by default and runs after the order exists.
    await waitFor(() => expect(createAddress).toHaveBeenCalled());
  });

  it.each([
    [
      "QUOTE_CHANGED",
      { totalCents: 21050 },
      "Your total is now $210.50. Continue if that's right.",
    ],
    ["SHIPPING_RATE_EXPIRED", {}, /Shipping prices were out of date/],
  ])("explains %s and fetches new prices", async (code, details, message) => {
    create.mockRejectedValue(
      Object.assign(new Error("409"), {
        isAxiosError: true,
        response: { status: 409, data: { error: { code, details } } },
      })
    );
    const user = userEvent.setup();
    renderCheckout();
    await fillAddress(user);
    await continueToPayment(user);

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(create).toHaveBeenCalledTimes(1);
    const refreshed = code === "QUOTE_CHANGED" ? quote : shippingRates;
    const before = code === "QUOTE_CHANGED" ? 2 : 1;
    await waitFor(() =>
      expect(refreshed.mock.calls.length).toBeGreaterThan(before)
    );
  });

  it("pays with points and store credit", async () => {
    const rewards = {
      pointsBalance: 900,
      usablePoints: 500,
      usablePointsValue: 5,
      redeemedPoints: 0,
      pointsDiscount: 0,
      creditBalance: 300,
      creditUsable: true,
      creditApplied: 0,
    };
    quote.mockImplementation((body) =>
      Promise.resolve({
        data: {
          subtotal: 199.99,
          finalTotal: body.useStoreCredit ? 0 : 204.99,
          taxSource: "NONE",
          shippingAmount: 5,
          currency: "USD",
          warnings: [],
          rewards: {
            ...rewards,
            redeemedPoints: body.loyaltyPointsToRedeem ? 500 : 0,
            pointsDiscount: body.loyaltyPointsToRedeem ? 5 : 0,
            creditApplied: body.useStoreCredit ? 199.99 : 0,
          },
        },
      })
    );
    create.mockResolvedValue({
      data: { id: "o9", status: "PAID", items: [] },
    });
    const user = userEvent.setup();
    renderCheckout();
    await fillAddress(user);
    await user.click(await screen.findByLabelText("Use 500 points (−$5.00)"));
    await user.click(
      screen.getByLabelText("Use store credit ($300.00 available)")
    );
    const placeOrder = await screen.findByRole(
      "button",
      { name: "Place order" },
      { timeout: 3000 }
    );
    await waitFor(() => expect(placeOrder).toBeEnabled(), { timeout: 3000 });
    await user.click(placeOrder);

    await waitFor(() => expect(create).toHaveBeenCalled());
    expect(create.mock.calls[0][0]).toMatchObject({
      expectedTotalCents: 0,
      loyaltyPointsToRedeem: 500,
      useStoreCredit: true,
    });
  });

  it("asks for email confirmation on 428 and resubmits with the token", async () => {
    create
      .mockRejectedValueOnce(
        Object.assign(new Error("428"), {
          isAxiosError: true,
          response: { status: 428, data: {} },
        })
      )
      .mockResolvedValueOnce({
        data: {
          id: "o2",
          status: "RESERVED",
          items: [],
          fulfillmentMethod: "DELIVERY",
        },
      });
    const user = userEvent.setup();
    renderCheckout();
    await fillAddress(user);
    await continueToPayment(user);

    expect(
      await screen.findByText("Confirm your order by email")
    ).toBeInTheDocument();
    await user.type(
      screen.getByLabelText("Or paste the link here"),
      "https://shop.example/checkout?stepUpToken=tok-12345"
    );
    await user.click(screen.getByRole("button", { name: "Confirm order" }));

    await waitFor(() => expect(create).toHaveBeenCalledTimes(2));
    expect(create.mock.calls[1][0]).toMatchObject({
      riskVerificationToken: "tok-12345",
    });
    expect(create.mock.calls[1][1]).not.toBe(create.mock.calls[0][1]);
  });

  describe("resuming from the step-up email", () => {
    const cadLine: CartLine = {
      ...line,
      lineId: "p:p2:-",
      productId: "p2",
      name: "Maple Speaker",
      currency: "CAD",
    };
    const home: CustomerAddress = {
      id: "addr-1",
      label: "Home",
      recipientName: "Sam Shopper",
      street: "1 Main St",
      street2: null,
      city: "Toronto",
      state: "ON",
      postalCode: "M5V 1A1",
      country: "CA",
      phoneNumber: null,
    };
    const draftValues = {
      fulfillmentMethod: "DELIVERY" as const,
      addressId: home.id,
      address: {
        recipientName: "",
        street: "",
        street2: "",
        city: "",
        state: "",
        postalCode: "",
        country: "",
        phoneNumber: "",
      },
      saveAddress: false,
      pickupLocationId: "",
      couponCode: "",
    };
    const created = {
      data: {
        id: "o3",
        status: "RESERVED",
        items: [],
        fulfillmentMethod: "DELIVERY",
      },
    };

    it("resubmits the saved currency with the saved address once addresses load", async () => {
      let loadAddresses!: (value: { data: CustomerAddress[] }) => void;
      listAddresses.mockReturnValue(
        new Promise((resolve) => (loadAddresses = resolve))
      );
      create.mockResolvedValue(created);
      // The first currency group is USD; the draft was for the CAD items.
      saveCheckoutDraft({
        currency: "CAD",
        values: draftValues,
        totals: {
          expectedTotalCents: 5000,
          shippingQuoteId: "sq0",
          shippingRateId: "slow",
        },
      });
      setMockUrl("/checkout?stepUpToken=tok-777");
      renderCheckout([line, cadLine]);

      await waitFor(() => expect(listAddresses).toHaveBeenCalled());
      // Not before the saved address is known.
      expect(create).not.toHaveBeenCalled();
      loadAddresses({ data: [home] });

      await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
      expect(mockRouter.replace).toHaveBeenCalledWith("/checkout?currency=CAD");
      expect(create.mock.calls[0][0]).toMatchObject({
        currency: "CAD",
        items: [{ productId: "p2" }],
        riskVerificationToken: "tok-777",
        expectedTotalCents: 5000,
        shippingQuoteId: "sq0",
        shipRecipientName: "Sam Shopper",
        shipStreet: "1 Main St",
        shipCountry: "CA",
      });
    });

    it("asks for the address instead of sending a blank one when the saved address is gone", async () => {
      listAddresses.mockResolvedValue({ data: [] });
      saveCheckoutDraft({ currency: "USD", values: draftValues });
      setMockUrl("/checkout?stepUpToken=tok-777");
      renderCheckout();

      expect(
        await screen.findByText(/couldn't load the saved address/)
      ).toBeInTheDocument();
      expect(create).not.toHaveBeenCalled();
    });
  });

  it("shows payments as unavailable without a publishable key", async () => {
    setMockUrl("/checkout?order=o1");
    get.mockResolvedValue({ data: placedOrder });
    renderCheckout();
    expect(
      await screen.findByText("Payments aren't configured")
    ).toBeInTheDocument();
  });

  describe("after the order is placed", () => {
    it("confirms only what the payment status reports, whatever the URL says", async () => {
      setMockUrl("/checkout?order=o1&placed=1&payment=return");
      get.mockResolvedValue({ data: placedOrder });
      renderCheckout();

      expect(
        await screen.findByText(/Your items are reserved/)
      ).toBeInTheDocument();
      expect(screen.queryByText(/Thank you/)).not.toBeInTheDocument();
      expect(paymentStatus).toHaveBeenCalledWith("o1");
    });

    it("thanks the buyer once the payment succeeded", async () => {
      setMockUrl("/checkout?order=o1");
      get.mockResolvedValue({ data: { ...placedOrder, status: "PAID" } });
      paymentStatus.mockResolvedValue(statusOf("SUCCEEDED", "SENT"));
      renderCheckout();

      expect(
        await screen.findByText("Thank you, your order is placed")
      ).toBeInTheDocument();
      expect(
        screen.getByText("We've emailed your receipt.")
      ).toBeInTheDocument();
      expect(screen.getByRole("link", { name: "View order" })).toHaveAttribute(
        "href",
        "/orders/o1"
      );
      expect(mockRouter.replace).not.toHaveBeenCalled();
    });

    it("hides the payment form while the bank confirms", async () => {
      setMockUrl("/checkout?order=o1");
      get.mockResolvedValue({ data: placedOrder });
      paymentStatus.mockResolvedValue(statusOf("PROCESSING"));
      renderCheckout();

      expect(
        await screen.findByText("Confirming your payment")
      ).toBeInTheDocument();
      expect(
        screen.queryByText("Payments aren't configured")
      ).not.toBeInTheDocument();
    });

    it("lets the buyer try again after a decline", async () => {
      setMockUrl("/checkout?order=o1");
      get.mockResolvedValue({ data: placedOrder });
      paymentStatus.mockResolvedValue(statusOf("FAILED_RETRYABLE"));
      renderCheckout();

      expect(
        await screen.findByText(/Your payment was declined/)
      ).toBeInTheDocument();
      // The payment step is still offered.
      expect(
        screen.getByText("Payments aren't configured")
      ).toBeInTheDocument();
    });

    it("offers to put the items back after the order expired", async () => {
      setMockUrl("/checkout?order=o1");
      get.mockResolvedValue({ data: { ...placedOrder, status: "FAILED" } });
      paymentStatus.mockResolvedValue(statusOf("EXPIRED"));
      renderCheckout();

      expect(await screen.findByText("This order expired")).toBeInTheDocument();
      expect(
        screen.getByRole("button", { name: /Put items back in cart/ })
      ).toBeInTheDocument();
    });
  });

  it("says a refund is still on its way until it has gone through", async () => {
    setMockUrl("/checkout?order=o1");
    get.mockResolvedValue({ data: { ...placedOrder, status: "CANCELLED" } });
    paymentStatus.mockResolvedValue(statusOf("REFUND_PENDING"));
    renderCheckout();

    expect(
      await screen.findByText("Your refund is on its way")
    ).toBeInTheDocument();
    expect(
      screen.queryByText("This order was refunded")
    ).not.toBeInTheDocument();
  });

  describe("as a guest", () => {
    it("asks for an email and offers to sign in instead", async () => {
      const user = userEvent.setup();
      renderGuestCheckout();
      expect(
        await screen.findByRole("link", { name: "Have an account? Sign in" })
      ).toHaveAttribute("href", "/login?next=%2Fcheckout%3Fcurrency%3DUSD");
      expect(
        screen.queryByLabelText("Save this address for next time")
      ).not.toBeInTheDocument();

      await user.click(
        screen.getByRole("button", { name: "Continue to payment" })
      );
      expect(
        await screen.findByText("Enter an email address for your receipt")
      ).toBeInTheDocument();
      expect(guestCreate).not.toHaveBeenCalled();
      expect(listAddresses).not.toHaveBeenCalled();
    });

    it("places a guest order and keeps its token for this tab", async () => {
      guestCreate.mockResolvedValue({
        data: {
          order: { ...placedOrder, fulfillmentMethod: "DELIVERY" },
          accessToken: "guest-token-123",
        },
      });
      const user = userEvent.setup();
      renderGuestCheckout();
      await user.type(
        await screen.findByLabelText("Email"),
        "guest@example.test"
      );
      await fillAddress(user);
      await continueToPayment(user);

      await waitFor(() =>
        expect(mockRouter.replace).toHaveBeenCalledWith("/checkout?order=o1")
      );
      const [body, key] = guestCreate.mock.calls[0];
      expect(key).toMatch(/^[0-9a-f-]{36}$/);
      expect(body).toMatchObject({
        contactEmail: "guest@example.test",
        // No site key in tests, so no captcha token.
        captcha: "",
        order: {
          currency: "USD",
          items: [{ productId: "p1", quantity: 1 }],
          shipRecipientName: "Sam Shopper",
          expectedTotalCents: 19999,
        },
      });
      expect(create).not.toHaveBeenCalled();
      expect(createAddress).not.toHaveBeenCalled();
      expect(readGuestOrderToken("o1")).toBe("guest-token-123");
    });

    it("loads a placed guest order with its token", async () => {
      window.sessionStorage.setItem(
        "shopwave.guestOrder.o1",
        "guest-token-123"
      );
      setMockUrl("/checkout?order=o1");
      guestGet.mockResolvedValue({ data: placedOrder });
      renderGuestCheckout();

      expect(
        await screen.findByText("Payments aren't configured")
      ).toBeInTheDocument();
      expect(guestGet).toHaveBeenCalledWith("o1", "guest-token-123");
      expect(guestPaymentStatus).toHaveBeenCalledWith("o1", "guest-token-123");
      expect(get).not.toHaveBeenCalled();
    });

    it("offers a new link when this tab has no token for the order", async () => {
      setMockUrl("/checkout?order=o1");
      renderGuestCheckout();
      expect(
        await screen.findByRole("button", { name: "Email me a link" })
      ).toBeInTheDocument();
      expect(guestGet).not.toHaveBeenCalled();
    });
  });
});
