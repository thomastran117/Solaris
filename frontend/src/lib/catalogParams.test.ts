import { describe, expect, it } from "vitest";
import {
  CATALOG_PAGE_SIZE,
  catalogKeyParts,
  catalogSearchRequest,
  hasCatalogFilters,
  parseCatalogUrlParams,
  parsePriceParam,
} from "./catalogParams";

describe("parseCatalogUrlParams", () => {
  it("gives identical results for URLSearchParams (browser) and a searchParams record (server)", () => {
    const qs =
      "q=lamp&category=Home&brand=Acme&minPrice=10&maxPrice=50&sort=price&direction=asc&page=2&inStock=true";
    const fromBrowser = parseCatalogUrlParams(new URLSearchParams(qs));
    const fromServer = parseCatalogUrlParams({
      q: "lamp",
      category: "Home",
      brand: "Acme",
      minPrice: "10",
      maxPrice: "50",
      sort: "price",
      direction: "asc",
      page: "2",
      inStock: "true",
    });
    expect(fromServer).toEqual(fromBrowser);
    expect(fromBrowser).toEqual({
      q: "lamp",
      category: "Home",
      brand: "Acme",
      minPrice: "10",
      maxPrice: "50",
      sort: "price",
      direction: "asc",
      page: 2,
      inStock: true,
    });
  });

  it("applies defaults when parameters are missing", () => {
    expect(parseCatalogUrlParams(new URLSearchParams())).toEqual({
      q: "",
      category: null,
      brand: null,
      minPrice: null,
      maxPrice: null,
      sort: "relevance",
      direction: "desc",
      page: 0,
      inStock: false,
    });
  });

  it("normalises invalid sort, direction and page values", () => {
    const p = parseCatalogUrlParams({
      sort: "drop table",
      direction: "sideways",
      page: "-3",
    });
    expect(p.sort).toBe("relevance");
    expect(p.direction).toBe("desc");
    expect(p.page).toBe(0);
    expect(parseCatalogUrlParams({ page: "abc" }).page).toBe(0);
    expect(parseCatalogUrlParams({ page: "1.7" }).page).toBe(1);
  });

  it("drops unusable price bounds instead of sending them to the backend", () => {
    const p = parseCatalogUrlParams({ minPrice: "abc", maxPrice: "-5" });
    expect(p.minPrice).toBeNull();
    expect(p.maxPrice).toBeNull();
  });

  it("swaps a reversed price range", () => {
    const p = parseCatalogUrlParams({ minPrice: "80", maxPrice: "20" });
    expect(p.minPrice).toBe("20");
    expect(p.maxPrice).toBe("80");
  });

  it("only treats inStock=true as the in-stock filter", () => {
    expect(parseCatalogUrlParams({ inStock: "yes" }).inStock).toBe(false);
    expect(parseCatalogUrlParams({ inStock: "true" }).inStock).toBe(true);
  });

  it("takes the first value of a repeated server parameter", () => {
    expect(parseCatalogUrlParams({ q: ["first", "second"] }).q).toBe("first");
  });
});

describe("parsePriceParam", () => {
  it.each([
    ["10", "10"],
    [" 12.5 ", "12.5"],
    ["0", "0"],
    ["9.999", null],
    ["1e3", null],
    ["", null],
    [null, null],
  ])("%s → %s", (raw, expected) => {
    expect(parsePriceParam(raw)).toBe(expected);
  });
});

describe("hasCatalogFilters", () => {
  it("counts in-stock as a filter but not the query or sort", () => {
    expect(
      hasCatalogFilters(parseCatalogUrlParams({ q: "x", sort: "price" }))
    ).toBe(false);
    expect(hasCatalogFilters(parseCatalogUrlParams({ inStock: "true" }))).toBe(
      true
    );
  });
});

describe("catalogSearchRequest", () => {
  it("converts URL filters to the backend request", () => {
    const p = parseCatalogUrlParams(
      new URLSearchParams("q=lamp&minPrice=10&page=1")
    );
    expect(catalogSearchRequest(p)).toEqual({
      q: "lamp",
      category: undefined,
      brand: undefined,
      minPrice: 10,
      maxPrice: undefined,
      sort: "relevance",
      direction: "desc",
      page: 1,
      size: CATALOG_PAGE_SIZE,
      inStock: undefined,
    });
  });

  it("sends inStock only when it is on", () => {
    expect(
      catalogSearchRequest(parseCatalogUrlParams({ inStock: "true" })).inStock
    ).toBe(true);
  });

  it("keeps raw price strings in the key parts", () => {
    const p = parseCatalogUrlParams(new URLSearchParams("minPrice=10"));
    expect(catalogKeyParts(p)).toEqual([
      "",
      null,
      null,
      "10",
      null,
      "relevance",
      "desc",
      0,
      false,
    ]);
  });
});
