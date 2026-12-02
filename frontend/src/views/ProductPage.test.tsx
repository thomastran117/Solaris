import { describe, it, expect, vi, beforeEach } from "vitest";
import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { AxiosError, AxiosHeaders } from "axios";
import { setMockUrl } from "../test/nextNavigation";
import { renderWithProviders } from "../test/renderWithProviders";
import { makeStore } from "../stores";
import { selectCartLines } from "../stores/cartSlice";
import ProductPage from "./ProductPage";
import type { CatalogProduct, CatalogVariant } from "../api/catalog";

// ─── mocks ───────────────────────────────────────────────────────────────────

vi.mock("../api/catalog", () => ({
  catalogApi: { getProduct: vi.fn(), getSimilar: vi.fn() },
}));
vi.mock("../api/loyalty", () => ({
  loyaltyApi: {
    getPolicy: vi.fn(),
    getAccount: vi.fn(),
    listTiers: vi.fn().mockResolvedValue({ data: [] }),
  },
}));
// Panels with their own data needs are covered by their own tests.
vi.mock("../components/product/AvailabilityPanel", () => ({
  default: () => null,
}));
vi.mock("../components/reviews/ReviewsSection", () => ({
  default: () => null,
}));
vi.mock("../components/qa/QASection", () => ({ default: () => null }));

import { catalogApi } from "../api/catalog";
const mockGetProduct = vi.mocked(catalogApi.getProduct);
const mockGetSimilar = vi.mocked(catalogApi.getSimilar);

// ─── fixtures ────────────────────────────────────────────────────────────────

function variant(overrides: Partial<CatalogVariant>): CatalogVariant {
  return {
    id: "v-red",
    sku: null,
    price: 20,
    compareAtPrice: null,
    stock: 5,
    lowStockThreshold: null,
    purchasable: true,
    backorderEnabled: false,
    preorderEnabled: false,
    preorderExpectedDate: null,
    option1: "Red",
    option2: null,
    option3: null,
    variantTitle: null,
    displayOrder: 0,
    ...overrides,
  };
}

function product(overrides: Partial<CatalogProduct> = {}): CatalogProduct {
  return {
    id: "p1",
    companyId: "c1",
    marketplaceId: "mp-1",
    vendorId: null,
    vendorName: null,
    vendorTier: null,
    name: "Desk Lamp",
    description: null,
    sku: null,
    price: 20,
    compareAtPrice: null,
    currency: "USD",
    category: null,
    brand: null,
    tags: null,
    thumbnailUrl: null,
    images: [],
    variants: [
      variant({ id: "v-red", option1: "Red", price: 20 }),
      variant({ id: "v-blue", option1: "Blue", price: 24, compareAtPrice: 30 }),
      variant({ id: "v-green", option1: "Green", stock: 0 }),
    ],
    stock: null,
    status: "ACTIVE",
    featured: false,
    purchasable: true,
    listed: true,
    preorderEnabled: false,
    preorderExpectedDate: null,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:00:00Z",
    activePromotion: null,
    ...overrides,
  };
}

function renderProduct(search = "") {
  setMockUrl(`/products/p1${search}`, { params: { id: "p1" } });
  window.history.replaceState(null, "", `/products/p1${search}`);
  const store = makeStore({
    marketplace: {
      currentMarketplace: null,
      defaultMarketplaceId: "mp-1",
      isLoading: false,
      error: null,
    },
  });
  return renderWithProviders(<ProductPage />, { store });
}

const addToCart = () =>
  screen.findByRole("button", { name: /Add to cart|Select a variant/ });

beforeEach(() => {
  vi.clearAllMocks();
  mockGetProduct.mockResolvedValue({ data: product() } as Awaited<
    ReturnType<typeof catalogApi.getProduct>
  >);
  mockGetSimilar.mockResolvedValue({ data: [] } as unknown as Awaited<
    ReturnType<typeof catalogApi.getSimilar>
  >);
});

// ─── tests ───────────────────────────────────────────────────────────────────

describe("ProductPage variant selection", () => {
  it("does not offer add-to-cart until a variant is chosen", async () => {
    renderProduct();

    const button = await addToCart();
    expect(button).toBeDisabled();
    expect(button).toHaveTextContent("Select a variant");
    expect(
      screen.getByText("Choose a variant to add it to your cart.")
    ).toBeInTheDocument();
  });

  it("restores the selected variant from ?variant= (refresh / shared link) with its price", async () => {
    renderProduct("?variant=v-blue");

    expect(await screen.findByRole("radio", { name: "Blue" })).toHaveAttribute(
      "aria-checked",
      "true"
    );
    expect(screen.getByText("$24.00")).toBeInTheDocument();
    // The variant's own compare-at price is shown struck through.
    expect(screen.getByText("$30.00")).toBeInTheDocument();
    expect(await addToCart()).toBeEnabled();
  });

  it("writes the choice to the URL and adds that variant to the cart", async () => {
    const user = userEvent.setup();
    const { store } = renderProduct();

    await user.click(await screen.findByRole("radio", { name: "Red" }));

    expect(window.location.search).toBe("?variant=v-red");
    await user.click(await addToCart());
    const lines = selectCartLines(store.getState());
    expect(lines).toHaveLength(1);
    expect(lines[0]).toMatchObject({
      productId: "p1",
      variantId: "v-red",
      price: 20,
    });
  });

  it("never offers add-to-cart for a sold-out variant", async () => {
    const user = userEvent.setup();
    renderProduct();

    const soldOut = await screen.findByRole("radio", {
      name: "Green (sold out)",
    });
    await user.click(soldOut);

    expect(soldOut).toHaveAttribute("aria-checked", "true");
    expect(
      screen.queryByRole("button", { name: "Add to cart" })
    ).not.toBeInTheDocument();
    expect(screen.getAllByText("Out of stock").length).toBeGreaterThan(0);
  });

  it("ignores an unknown variant id in the URL", async () => {
    renderProduct("?variant=gone");

    expect(await addToCart()).toBeDisabled();
    for (const radio of screen.getAllByRole("radio")) {
      expect(radio).toHaveAttribute("aria-checked", "false");
    }
  });

  it("preselects the only variant of a single-variant product", async () => {
    mockGetProduct.mockResolvedValue({
      data: product({
        variants: [variant({ id: "only", option1: "One size" })],
      }),
    } as Awaited<ReturnType<typeof catalogApi.getProduct>>);
    renderProduct();

    expect(
      await screen.findByRole("radio", { name: "One size" })
    ).toHaveAttribute("aria-checked", "true");
    expect(await addToCart()).toBeEnabled();
  });
});

describe("ProductPage states", () => {
  it("shows not-found for a 404", async () => {
    mockGetProduct.mockRejectedValue(
      new AxiosError("Not found", "ERR_BAD_REQUEST", undefined, undefined, {
        status: 404,
        statusText: "Not Found",
        headers: {},
        config: { headers: new AxiosHeaders() },
        data: null,
      })
    );
    renderProduct();

    expect(
      await screen.findByRole("heading", { name: "Product not found" })
    ).toBeInTheDocument();
  });

  it("shows a retryable error for other failures", async () => {
    mockGetProduct.mockRejectedValueOnce(new Error("Network Error"));
    renderProduct();

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "We couldn't load this product"
    );
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /Try again/ }));
    await waitFor(() =>
      expect(
        screen.getByRole("heading", { name: "Desk Lamp" })
      ).toBeInTheDocument()
    );
  });

  it("lists recommendations when there are any", async () => {
    mockGetSimilar.mockResolvedValue({
      data: [
        {
          id: "p9",
          name: "Floor Lamp",
          sku: null,
          thumbnailUrl: null,
          price: 55,
          compareAtPrice: null,
          currency: "USD",
          category: null,
          brand: null,
          avgRating: null,
          reviewCount: null,
          source: "AUTO",
          matchReasons: [],
        },
      ],
    } as unknown as Awaited<ReturnType<typeof catalogApi.getSimilar>>);
    renderProduct();

    expect(
      await screen.findByRole("heading", { name: "You may also like" })
    ).toBeInTheDocument();
    expect(
      await screen.findByRole("link", { name: /Floor Lamp/ })
    ).toHaveAttribute("href", "/products/p9");
  });
});
