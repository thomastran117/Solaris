import { describe, expect, it } from "vitest";
import {
  catalogCanonical,
  isCatalogIndexable,
  isProductIndexable,
  jsonLd,
  metaDescription,
  productJsonLd,
} from "./seo";
import { parseCatalogUrlParams } from "./catalogParams";
import type { CatalogProduct, CatalogVariant } from "../api/catalog";

function catalogProduct(
  overrides: Partial<CatalogProduct> = {}
): CatalogProduct {
  return {
    id: "p1",
    companyId: "c1",
    marketplaceId: "m1",
    vendorId: null,
    vendorName: null,
    vendorTier: null,
    name: "Lamp",
    description: null,
    sku: null,
    price: 20,
    compareAtPrice: null,
    currency: "usd",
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

function variant(overrides: Partial<CatalogVariant>): CatalogVariant {
  return {
    id: "v",
    sku: null,
    price: 20,
    compareAtPrice: null,
    stock: 0,
    lowStockThreshold: null,
    purchasable: true,
    preorderEnabled: false,
    preorderExpectedDate: null,
    option1: null,
    option2: null,
    option3: null,
    variantTitle: null,
    displayOrder: 0,
    ...overrides,
  };
}

describe("product structured data", () => {
  const availability = (p: CatalogProduct) =>
    productJsonLd(p, "/products/p1").offers.availability;

  it("reports pre-order when the product is out of stock but takes pre-orders", () => {
    expect(
      availability(catalogProduct({ stock: 0, preorderEnabled: true }))
    ).toBe("https://schema.org/PreOrder");
    expect(availability(catalogProduct({ stock: 0 }))).toBe(
      "https://schema.org/OutOfStock"
    );
  });

  it("uses variant stock and the cheapest variant price", () => {
    const p = catalogProduct({
      stock: 0,
      variants: [
        variant({ id: "a", price: 30, stock: 0 }),
        variant({ id: "b", price: 25, stock: 2 }),
      ],
    });
    const offer = productJsonLd(p, "/products/p1").offers;
    expect(offer.availability).toBe("https://schema.org/InStock");
    expect(offer.price).toBe(25);
    expect(offer.priceCurrency).toBe("USD");
  });

  it("keeps hidden products out of the index", () => {
    expect(isProductIndexable(catalogProduct())).toBe(true);
    expect(isProductIndexable(catalogProduct({ listed: false }))).toBe(false);
  });
});

describe("seo helpers", () => {
  it("escapes < in JSON-LD so a value cannot close the script tag", () => {
    const out = jsonLd({
      description: "evil </script><script>alert(1)</script>",
    });
    expect(out).not.toContain("</script>");
    expect(JSON.parse(out).description).toBe(
      "evil </script><script>alert(1)</script>"
    );
  });

  it("normalises and truncates descriptions on a word boundary", () => {
    expect(metaDescription("  a\n\n b  ", "fallback")).toBe("a b");
    expect(metaDescription(null, "fallback")).toBe("fallback");
    const long = metaDescription("word ".repeat(100), "f", 40);
    expect(long.length).toBeLessThanOrEqual(40);
    expect(long.endsWith("…")).toBe(true);
    expect(long).not.toMatch(/wor…$/);
  });

  it("builds catalog canonicals from category, brand and page only", () => {
    const p = parseCatalogUrlParams(
      new URLSearchParams(
        "q=x&category=Audio&brand=Acme&sort=price&direction=asc&page=2&minPrice=5"
      )
    );
    expect(catalogCanonical("/browse", p)).toBe(
      "/browse?category=Audio&brand=Acme&page=2"
    );
    expect(
      catalogCanonical("/browse", parseCatalogUrlParams(new URLSearchParams()))
    ).toBe("/browse");
  });

  it("keeps free-text and price-filtered listings out of the index", () => {
    expect(
      isCatalogIndexable(
        parseCatalogUrlParams(new URLSearchParams("category=Audio"))
      )
    ).toBe(true);
    expect(
      isCatalogIndexable(parseCatalogUrlParams(new URLSearchParams("q=lamp")))
    ).toBe(false);
    expect(
      isCatalogIndexable(
        parseCatalogUrlParams(new URLSearchParams("maxPrice=9"))
      )
    ).toBe(false);
    expect(
      isCatalogIndexable(
        parseCatalogUrlParams(new URLSearchParams("inStock=true"))
      )
    ).toBe(false);
  });
});
