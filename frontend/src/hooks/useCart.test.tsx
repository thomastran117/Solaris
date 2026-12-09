import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { endSession } from "../api/session";
import { makeStore } from "../stores";
import { hydrateCart, type ProductCartLine } from "../stores/cartSlice";
import { renderWithProviders, signedIn } from "../test/renderWithProviders";
import type { Cart, CartItem, CartItemInput } from "../types/cart";

const { get, putItem, removeItem, clear, merge, quote } = vi.hoisted(() => ({
  get: vi.fn(),
  putItem: vi.fn(),
  removeItem: vi.fn(),
  clear: vi.fn(),
  merge: vi.fn(),
  quote: vi.fn(),
}));
vi.mock("../api/cart", async (original) => ({
  ...(await original<typeof import("../api/cart")>()),
  cartApi: { get, putItem, removeItem, clear, merge },
}));
vi.mock("../api/pricing", () => ({ pricingApi: { quote } }));

const CartPage = (await import("../views/CartPage")).default;

const item = (overrides: Partial<CartItem> = {}): CartItem => ({
  id: "i1",
  productId: "p1",
  variantId: null,
  kitId: null,
  kitSelections: null,
  quantity: 1,
  unitPrice: 20,
  currency: "USD",
  companyId: "c1",
  name: "Desk Lamp",
  detail: null,
  thumbnailUrl: null,
  ...overrides,
});
const response = (...items: CartItem[]): { data: Cart } => ({
  data: { items, skippedItems: 0 },
});
const guestLine: ProductCartLine = {
  kind: "product",
  lineId: "p:p1:-",
  productId: "p1",
  variantId: null,
  variantLabel: null,
  name: "Desk Lamp",
  thumbnailUrl: null,
  price: 20,
  currency: "USD",
  quantity: 2,
  companyId: "c1",
};

function renderCart({ guest = false, lines = [] as ProductCartLine[] } = {}) {
  const base = makeStore().getState();
  const store = makeStore({
    auth: {
      ...base.auth,
      ...(guest ? {} : signedIn({ userId: "u1" })),
      sessionRestored: true,
    },
  });
  store.dispatch(hydrateCart(lines));
  return renderWithProviders(<CartPage />, { store });
}

const quantityOf = (name: string) =>
  screen.getByRole("group", { name: `Quantity of ${name}` });

beforeEach(() => {
  vi.resetAllMocks();
  quote.mockResolvedValue({ data: { finalTotal: 20, subtotal: 20 } });
});

describe("account cart", () => {
  it("merges the guest cart once and removes it from the device", async () => {
    merge.mockResolvedValue(response(item({ quantity: 2 })));
    const { store } = renderCart({ lines: [guestLine] });

    expect(await screen.findByText("Desk Lamp")).toBeInTheDocument();
    expect(merge).toHaveBeenCalledExactlyOnceWith([
      { productId: "p1", variantId: null, quantity: 2, unitPrice: 20 },
    ]);
    expect(get).not.toHaveBeenCalled();
    expect(store.getState().cart.lines).toHaveLength(0);
  });

  it("keeps the guest cart when the merge fails, and retries on request", async () => {
    merge.mockRejectedValueOnce(new Error("offline"));
    merge.mockResolvedValueOnce(response(item()));
    const { store } = renderCart({ lines: [guestLine] });

    const retry = await screen.findByRole("button", { name: "Try again" });
    expect(store.getState().cart.lines).toHaveLength(1);

    await userEvent.click(retry);
    expect(await screen.findByText("Desk Lamp")).toBeInTheDocument();
  });

  it("shows fast changes at once and sends them in order", async () => {
    get.mockResolvedValue(response(item()));
    const release: (() => void)[] = [];
    putItem.mockImplementation(
      (input: CartItemInput) =>
        new Promise((resolve) =>
          release.push(() =>
            resolve(response(item({ quantity: input.quantity })))
          )
        )
    );
    const user = userEvent.setup();
    renderCart();
    const more = await screen.findByRole("button", {
      name: "Increase quantity",
    });

    await user.click(more);
    await user.click(more);
    expect(quantityOf("Desk Lamp")).toHaveTextContent("3");
    expect(putItem).toHaveBeenCalledTimes(1);

    // The first answer says 2, but a newer change is on its way.
    await act(async () => release[0]());
    expect(quantityOf("Desk Lamp")).toHaveTextContent("3");
    await waitFor(() => expect(putItem).toHaveBeenCalledTimes(2));
    await act(async () => release[1]());
    expect(putItem.mock.calls.map(([input]) => input.quantity)).toEqual([2, 3]);
    expect(quantityOf("Desk Lamp")).toHaveTextContent("3");
  });

  it("goes back to the server's cart when a change fails", async () => {
    get.mockResolvedValue(response(item()));
    removeItem.mockRejectedValue(new Error("nope"));
    renderCart();

    await userEvent.click(
      await screen.findByRole("button", { name: "Remove Desk Lamp" })
    );

    expect(removeItem).toHaveBeenCalledWith("i1");
    expect(await screen.findByText("Desk Lamp")).toBeInTheDocument();
    expect(get).toHaveBeenCalledTimes(2);
  });

  it("leaves nothing on the device after signing out", async () => {
    get.mockResolvedValue(response(item()));
    const { store, queryClient } = renderCart();
    expect(await screen.findByText("Desk Lamp")).toBeInTheDocument();

    act(() => endSession());

    expect(await screen.findByText("Your cart is empty")).toBeInTheDocument();
    expect(store.getState().cart.lines).toHaveLength(0);
    expect(queryClient.getQueryData(["cart", "u1"])).toBeUndefined();
  });
});

describe("cart issues", () => {
  const availability = (issue: object) =>
    quote.mockResolvedValueOnce({
      data: { finalTotal: 40, subtotal: 40, availability: [issue] },
    });

  it("blocks checkout until a higher price is accepted", async () => {
    availability({
      index: 0,
      available: true,
      availableQuantity: null,
      reason: null,
      unitPrice: 25,
      priceChanged: true,
    });
    const { store } = renderCart({ guest: true, lines: [guestLine] });

    expect(
      await screen.findByText("Price went up from $20.00 to $25.00.")
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Checkout" })).toBeDisabled();

    await userEvent.click(
      screen.getByRole("button", { name: "Accept the new price of Desk Lamp" })
    );
    expect(store.getState().cart.lines[0].price).toBe(25);
    expect(
      await screen.findByRole("link", { name: "Checkout" })
    ).toBeInTheDocument();
  });

  it("offers the quantity that is left", async () => {
    availability({
      index: 0,
      available: false,
      availableQuantity: 1,
      reason: "INSUFFICIENT_STOCK",
      unitPrice: 20,
      priceChanged: false,
    });
    const { store } = renderCart({ guest: true, lines: [guestLine] });

    await userEvent.click(
      await screen.findByRole("button", {
        name: "Change quantity of Desk Lamp to 1",
      })
    );
    expect(store.getState().cart.lines[0].quantity).toBe(1);
  });
});
