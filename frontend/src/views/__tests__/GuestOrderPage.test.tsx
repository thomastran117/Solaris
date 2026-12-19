import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { setMockUrl } from "../../test/nextNavigation";
import { renderWithProviders } from "../../test/renderWithProviders";

const { get, paymentStatus, cancel, resendLink } = vi.hoisted(() => ({
  get: vi.fn(),
  paymentStatus: vi.fn(),
  cancel: vi.fn(),
  resendLink: vi.fn(),
}));
vi.mock("../../api/guestOrders", () => ({
  guestOrdersApi: { get, paymentStatus, cancel, resendLink },
}));
vi.mock("@stripe/stripe-js", () => ({
  loadStripe: vi.fn(() => Promise.resolve(null)),
}));

const GuestOrderPage = (await import("../GuestOrderPage")).default;

const order = {
  id: "o1",
  status: "PAID",
  fulfillmentMethod: "DELIVERY",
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
      fulfillmentStatus: "PENDING",
    },
  ],
  totalAmount: 10,
  currency: "USD",
  shippingCostCents: 0,
  paymentClientSecret: null,
};

const status = (value: string, orderStatus = "PAID") => ({
  data: {
    orderId: "o1",
    status: value,
    orderStatus,
    totalAmount: 10,
    currency: "USD",
    holdExpiresAt: null,
    receipt: "SENT",
  },
});

function renderPage() {
  return renderWithProviders(<GuestOrderPage stripePublishableKey={null} />);
}

beforeEach(() => {
  get.mockReset().mockResolvedValue({ data: order });
  paymentStatus.mockReset().mockResolvedValue(status("SUCCEEDED"));
  cancel.mockReset();
  resendLink.mockReset().mockResolvedValue({ data: undefined });
  window.sessionStorage.clear();
});

describe("GuestOrderPage", () => {
  it("reads the token from the emailed link and removes it from the address bar", async () => {
    window.history.replaceState(
      null,
      "",
      "/guest/orders/o1#token=tok-from-email"
    );
    setMockUrl("/guest/orders/o1", { params: { id: "o1" } });
    renderPage();

    expect(
      await screen.findByText("Thank you, your order is placed")
    ).toBeInTheDocument();
    expect(get).toHaveBeenCalledWith("o1", "tok-from-email");
    expect(paymentStatus).toHaveBeenCalledWith("o1", "tok-from-email");
    expect(window.location.hash).toBe("");
    // Already on the order's page: no link back to it.
    expect(
      screen.queryByRole("link", { name: "View order" })
    ).not.toBeInTheDocument();
  });

  it("asks for the email to send a new link when there is no token", async () => {
    window.history.replaceState(null, "", "/guest/orders/o1");
    setMockUrl("/guest/orders/o1", { params: { id: "o1" } });
    const user = userEvent.setup();
    renderPage();

    await user.type(await screen.findByLabelText("Email"), "g@example.test");
    await user.click(screen.getByRole("button", { name: "Email me a link" }));

    await waitFor(() =>
      expect(resendLink).toHaveBeenCalledWith({
        orderId: "o1",
        contactEmail: "g@example.test",
        captcha: "",
      })
    );
    expect(
      await screen.findByText(/a new link is on its way/)
    ).toBeInTheDocument();
    expect(get).not.toHaveBeenCalled();
  });

  it("treats a rejected token as an expired link", async () => {
    window.sessionStorage.setItem("shopwave.guestOrder.o1", "old-token");
    setMockUrl("/guest/orders/o1", { params: { id: "o1" } });
    const notFound = Object.assign(new Error("404"), {
      isAxiosError: true,
      response: { status: 404, data: {} },
    });
    get.mockRejectedValue(notFound);
    paymentStatus.mockRejectedValue(notFound);
    renderPage();

    expect(
      await screen.findByText("This link has expired")
    ).toBeInTheDocument();
  });

  it("cancels an unpaid order after confirming", async () => {
    window.sessionStorage.setItem("shopwave.guestOrder.o1", "tok");
    setMockUrl("/guest/orders/o1", { params: { id: "o1" } });
    get.mockResolvedValue({
      data: { ...order, status: "RESERVED", paymentClientSecret: "pi_secret" },
    });
    paymentStatus.mockResolvedValue(status("PENDING", "RESERVED"));
    cancel.mockResolvedValue({ data: { ...order, status: "CANCELLED" } });
    const user = userEvent.setup();
    renderPage();

    await user.click(
      await screen.findByRole("button", { name: "Cancel order" })
    );
    expect(
      screen.getByText("Your items will be released. Nothing has been charged.")
    ).toBeInTheDocument();
    const confirm = screen.getAllByRole("button", { name: "Cancel order" });
    await user.click(confirm[confirm.length - 1]);

    await waitFor(() => expect(cancel).toHaveBeenCalledWith("o1", "tok"));
  });
});
