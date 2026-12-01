import { describe, it, expect, vi, beforeEach } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { Provider } from "react-redux";
import { mockRouter, setMockUrl } from "../test/nextNavigation";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { configureStore } from "@reduxjs/toolkit";
import BrowsePage from "./BrowsePage";
import type { CatalogSearchResponse } from "../types/search";
import type { CatalogProduct } from "../api/catalog";

// ─── mocks ───────────────────────────────────────────────────────────────────

vi.mock("../api/catalog", () => ({
  catalogApi: { search: vi.fn(), getSuggestions: vi.fn() },
}));

import { catalogApi } from "../api/catalog";
const mockSearch = vi.mocked(catalogApi.search);
type SearchResult = Awaited<ReturnType<typeof catalogApi.search>>;

// ─── helpers ─────────────────────────────────────────────────────────────────

function makeStore() {
  return configureStore({
    reducer: {
      marketplace: () => ({ currentMarketplace: { id: "marketplace-1" } }),
      auth: () => ({ accessToken: null }),
      vendor: () => ({}),
      loyalty: () => ({}),
    },
  });
}

function product(overrides: Partial<CatalogProduct> = {}): CatalogProduct {
  return {
    id: "p1",
    companyId: "c1",
    marketplaceId: "marketplace-1",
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
    variants: [],
    stock: 3,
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

function response(
  items: CatalogProduct[] = [],
  overrides: Partial<CatalogSearchResponse> = {}
): CatalogSearchResponse {
  return {
    items,
    page: 0,
    size: 24,
    totalElements: items.length,
    totalPages: items.length > 0 ? 1 : 0,
    hasNext: false,
    hasPrevious: false,
    facets: { categories: [], brands: [], priceRanges: [] },
    ...overrides,
  };
}

function renderBrowse(initialPath = "/browse") {
  setMockUrl(initialPath);
  render(
    <Provider store={makeStore()}>
      <QueryClientProvider
        client={
          new QueryClient({ defaultOptions: { queries: { retry: false } } })
        }
      >
        <BrowsePage />
      </QueryClientProvider>
    </Provider>
  );
}

function lastSearchParams() {
  const calls = mockSearch.mock.calls;
  return calls[calls.length - 1][1];
}

const sortSelect = () =>
  screen.getByRole("combobox", { name: "Sort products" });

beforeEach(() => {
  vi.clearAllMocks();
  mockSearch.mockResolvedValue({ data: response() } as SearchResult);
});

// ─── sort ────────────────────────────────────────────────────────────────────

describe("BrowsePage sort", () => {
  it("requests relevance ordering by default", async () => {
    renderBrowse();

    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(lastSearchParams()).toMatchObject({
      sort: "relevance",
      direction: "desc",
    });
    expect(sortSelect()).toHaveDisplayValue("Relevance");
  });

  it("sends createdAt for Newest and distinguishes it from Relevance", async () => {
    const user = userEvent.setup();
    renderBrowse();
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());

    await user.selectOptions(sortSelect(), "Newest");

    await waitFor(() =>
      expect(lastSearchParams()).toMatchObject({
        sort: "createdAt",
        direction: "desc",
      })
    );
    expect(sortSelect()).toHaveDisplayValue("Newest");
  });

  it("falls back to relevance for an unrecognised sort in the URL", async () => {
    renderBrowse("/browse?sort=bogus&direction=desc");

    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(lastSearchParams()).toMatchObject({ sort: "relevance" });
  });
});

// ─── filters in the URL ──────────────────────────────────────────────────────

describe("BrowsePage filters", () => {
  it("restores every filter from the URL on load (refresh / shared link)", async () => {
    renderBrowse(
      "/browse?q=lamp&category=Home&minPrice=10&maxPrice=50&sort=price&direction=asc&page=1&inStock=true"
    );

    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(lastSearchParams()).toMatchObject({
      q: "lamp",
      category: "Home",
      minPrice: 10,
      maxPrice: 50,
      sort: "price",
      direction: "asc",
      page: 1,
      inStock: true,
    });
    expect(
      screen.getByRole("checkbox", { name: "In stock only" })
    ).toBeChecked();
    expect(
      screen.getByRole("button", { name: "Remove filter In stock" })
    ).toBeInTheDocument();
  });

  it("ignores an unusable price in a hand-edited link instead of failing the search", async () => {
    renderBrowse("/browse?minPrice=abc");

    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(lastSearchParams()?.minPrice).toBeUndefined();
  });

  it("toggling in-stock pushes a history entry and resets to the first page", async () => {
    const user = userEvent.setup();
    renderBrowse("/browse?page=3");
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());

    await user.click(screen.getByRole("checkbox", { name: "In stock only" }));

    expect(mockRouter.push).toHaveBeenCalledWith(
      "/browse?page=0&inStock=true",
      { scroll: false }
    );
    await waitFor(() =>
      expect(lastSearchParams()).toMatchObject({ inStock: true, page: 0 })
    );
  });

  it("applies a custom price range typed into the facet panel", async () => {
    const user = userEvent.setup();
    renderBrowse();
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());

    await user.type(
      screen.getByRole("textbox", { name: "Minimum price" }),
      "15"
    );
    await user.type(
      screen.getByRole("textbox", { name: "Maximum price" }),
      "40"
    );
    await user.click(screen.getByRole("button", { name: "Apply price" }));

    await waitFor(() =>
      expect(lastSearchParams()).toMatchObject({ minPrice: 15, maxPrice: 40 })
    );
  });

  it("rejects a reversed custom price range with an inline message", async () => {
    const user = userEvent.setup();
    renderBrowse();
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    const calls = mockSearch.mock.calls.length;

    await user.type(
      screen.getByRole("textbox", { name: "Minimum price" }),
      "50"
    );
    await user.type(
      screen.getByRole("textbox", { name: "Maximum price" }),
      "10"
    );
    await user.click(screen.getByRole("button", { name: "Apply price" }));

    expect(
      await screen.findByText("Min must not exceed max")
    ).toBeInTheDocument();
    expect(mockSearch.mock.calls.length).toBe(calls);
  });
});

// ─── result states ───────────────────────────────────────────────────────────

describe("BrowsePage states", () => {
  it("shows an error with retry — not 'No products found' — when search fails", async () => {
    const user = userEvent.setup();
    mockSearch.mockRejectedValueOnce(new Error("503"));
    renderBrowse("/browse?q=lamp");

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Search is unavailable"
    );
    expect(screen.queryByText("No products found")).not.toBeInTheDocument();

    mockSearch.mockResolvedValueOnce({
      data: response([product()]),
    } as SearchResult);
    await user.click(screen.getByRole("button", { name: /Try again/ }));

    expect(await screen.findByText("Desk Lamp")).toBeInTheDocument();
  });

  it("shows the empty state with a clear-filters action when filters match nothing", async () => {
    renderBrowse("/browse?category=Nope");

    expect(await screen.findByText("No products found")).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Clear all filters" })
    ).toBeInTheDocument();
  });

  it("marks sold-out products on their cards", async () => {
    mockSearch.mockResolvedValue({
      data: response([product({ id: "p2", name: "Sold Lamp", stock: 0 })]),
    } as SearchResult);
    renderBrowse();

    expect(await screen.findByText("Sold Lamp")).toBeInTheDocument();
    expect(screen.getByText("Out of stock")).toBeInTheDocument();
  });

  it("offers a way back when the requested page is past the end", async () => {
    mockSearch.mockResolvedValue({
      data: response([], { totalElements: 5, totalPages: 1, page: 4 }),
    } as SearchResult);
    renderBrowse("/browse?page=4");

    expect(await screen.findByText("This page is empty")).toBeInTheDocument();
  });
});
