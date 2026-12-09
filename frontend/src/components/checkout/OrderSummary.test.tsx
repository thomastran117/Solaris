import { useState } from "react";
import { describe, it, expect, vi, beforeEach } from "vitest";
import { fireEvent, screen } from "@testing-library/react";
import { renderWithProviders } from "../../test/renderWithProviders";
import { OrderSummary } from "./OrderSummary";
import type { CartLine } from "../../stores/cartSlice";
import type { PricingQuote } from "../../types/pricing";
import { unavailableLines, unavailableMessage } from "../../lib/checkout";

vi.mock("../../api/pricing", () => ({ pricingApi: { quote: vi.fn() } }));
import { pricingApi } from "../../api/pricing";
const mockQuote = vi.mocked(pricingApi.quote);

function line(overrides: Partial<CartLine>): CartLine {
  return {
    lineId: "l1",
    kind: "product",
    productId: "p1",
    variantId: null,
    name: "Desk Lamp",
    variantLabel: null,
    price: 20,
    currency: "USD",
    quantity: 1,
    thumbnailUrl: null,
    marketplaceId: "mp-1",
    companyId: "c1",
    ...overrides,
  } as CartLine;
}

function quote(availability: PricingQuote["availability"]): PricingQuote {
  return {
    lines: [],
    appliedPromotions: [],
    subtotal: 40,
    promotionSavings: 0,
    couponSavings: 0,
    appliedCouponCode: null,
    shippingAmount: 0,
    shippingSavings: 0,
    taxableAmount: 40,
    taxRate: 0,
    taxAmount: 0,
    taxSource: "NONE",
    finalTotal: 40,
    currency: "USD",
    warnings: [],
    availability,
  };
}

beforeEach(() => vi.clearAllMocks());

describe("OrderSummary availability", () => {
  it("shows the Premium member discount", async () => {
    mockQuote.mockResolvedValue({
      data: { ...quote([]), premiumDiscount: 2, finalTotal: 38 },
    } as Awaited<ReturnType<typeof pricingApi.quote>>);
    renderWithProviders(<OrderSummary currency="USD" lines={[line({})]} />);
    expect(await screen.findByText("Premium discount")).toBeInTheDocument();
    expect(screen.getByText("−$2.00")).toBeInTheDocument();
  });

  it("flags the cart line the quote reports as out of stock", async () => {
    mockQuote.mockResolvedValue({
      data: quote([
        { index: 0, available: true, availableQuantity: null, reason: null },
        {
          index: 1,
          available: false,
          availableQuantity: 0,
          reason: "OUT_OF_STOCK",
        },
      ]),
    } as Awaited<ReturnType<typeof pricingApi.quote>>);

    renderWithProviders(
      <OrderSummary
        currency="USD"
        lines={[
          line({ lineId: "a", name: "Desk Lamp" }),
          line({ lineId: "b", productId: "p2", name: "Floor Lamp" }),
        ]}
      />
    );

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "An item in your cart can't be ordered right now."
    );
    expect(
      screen.getByText("Out of stock — remove it to continue.")
    ).toBeInTheDocument();
  });
});

describe("OrderSummary while the quote reloads", () => {
  it("doesn't map the previous quote's availability onto the edited cart", async () => {
    // Line "a" is out of stock; once it's removed, index 0 means line "b".
    mockQuote.mockResolvedValueOnce({
      data: quote([
        {
          index: 0,
          available: false,
          availableQuantity: 0,
          reason: "OUT_OF_STOCK",
        },
        { index: 1, available: true, availableQuantity: null, reason: null },
      ]),
    } as Awaited<ReturnType<typeof pricingApi.quote>>);
    mockQuote.mockReturnValueOnce(new Promise(() => {}));

    const a = line({ lineId: "a", name: "Desk Lamp" });
    const b = line({ lineId: "b", productId: "p2", name: "Floor Lamp" });
    function Cart() {
      const [lines, setLines] = useState<CartLine[]>([a, b]);
      return (
        <>
          <button type="button" onClick={() => setLines([b])}>
            Remove lamp
          </button>
          <OrderSummary currency="USD" lines={lines} />
        </>
      );
    }
    renderWithProviders(<Cart />);
    expect(
      await screen.findByText("Out of stock — remove it to continue.")
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Remove lamp" }));

    expect(mockQuote).toHaveBeenCalledTimes(2);
    expect(
      screen.queryByText("Out of stock — remove it to continue.")
    ).not.toBeInTheDocument();
  });
});

describe("unavailableLines", () => {
  it("maps quote indexes through product lines only (kits are not quoted)", () => {
    const lines = [
      line({ lineId: "kit", kind: "kit" } as Partial<CartLine>),
      line({ lineId: "p", productId: "p1" }),
    ];
    const map = unavailableLines(
      lines,
      quote([
        {
          index: 0,
          available: false,
          availableQuantity: 1,
          reason: "INSUFFICIENT_STOCK",
        },
      ])
    );
    expect([...map.keys()]).toEqual(["p"]);
    expect(unavailableMessage(map.get("p")!)).toBe(
      "Only 1 left — lower the quantity."
    );
  });

  it("is empty without availability data", () => {
    expect(unavailableLines([line({})], undefined).size).toBe(0);
  });
});
