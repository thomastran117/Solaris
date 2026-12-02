import { describe, expect, it } from "vitest";
import type { CatalogProduct, CatalogVariant } from "../api/catalog";
import {
  isProductAvailable,
  isVariantAvailable,
  priceRange,
} from "./availability";

function variant(overrides: Partial<CatalogVariant> = {}): CatalogVariant {
  return {
    id: "v1",
    sku: null,
    price: 10,
    compareAtPrice: null,
    stock: 5,
    lowStockThreshold: null,
    purchasable: true,
    preorderEnabled: false,
    preorderExpectedDate: null,
    option1: "Red",
    option2: null,
    option3: null,
    variantTitle: "Red",
    displayOrder: 0,
    ...overrides,
  };
}

function product(overrides: Partial<CatalogProduct> = {}): CatalogProduct {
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
    price: 10,
    compareAtPrice: null,
    currency: "USD",
    category: null,
    brand: null,
    tags: null,
    thumbnailUrl: null,
    images: [],
    variants: [],
    stock: 5,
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

describe("isVariantAvailable", () => {
  it("follows stock, with untracked stock, backorder and pre-order counting as available", () => {
    expect(isVariantAvailable(variant())).toBe(true);
    expect(isVariantAvailable(variant({ stock: 0 }))).toBe(false);
    expect(isVariantAvailable(variant({ stock: null }))).toBe(true);
    expect(
      isVariantAvailable(variant({ stock: 0, backorderEnabled: true }))
    ).toBe(true);
    expect(
      isVariantAvailable(variant({ stock: 0, preorderEnabled: true }))
    ).toBe(true);
  });

  it("is never available when not purchasable", () => {
    expect(isVariantAvailable(variant({ purchasable: false, stock: 99 }))).toBe(
      false
    );
  });
});

describe("isProductAvailable", () => {
  it("uses product stock without variants and any available variant otherwise", () => {
    expect(isProductAvailable(product())).toBe(true);
    expect(isProductAvailable(product({ stock: 0 }))).toBe(false);
    expect(
      isProductAvailable(
        product({
          stock: 0,
          variants: [variant({ stock: 0 }), variant({ id: "v2", stock: 1 })],
        })
      )
    ).toBe(true);
    expect(
      isProductAvailable(product({ variants: [variant({ stock: 0 })] }))
    ).toBe(false);
    expect(isProductAvailable(product({ purchasable: false }))).toBe(false);
  });

  it("keeps a sold-out product with backorder buyable", () => {
    expect(
      isProductAvailable(product({ stock: 0, backorderEnabled: true }))
    ).toBe(true);
  });
});

describe("priceRange", () => {
  it("spans the variant prices", () => {
    expect(priceRange(product())).toEqual({ min: 10, max: 10 });
    expect(
      priceRange(
        product({
          variants: [variant({ price: 12 }), variant({ id: "v2", price: 8 })],
        })
      )
    ).toEqual({ min: 8, max: 12 });
  });

  it("ignores variants that cannot be bought", () => {
    expect(
      priceRange(
        product({
          price: 50,
          variants: [
            variant({ price: 5, purchasable: false }),
            variant({ id: "v2", price: 100 }),
          ],
        })
      )
    ).toEqual({ min: 100, max: 100 });
  });

  it("falls back to the product price when no variant is purchasable", () => {
    expect(
      priceRange(
        product({
          price: 50,
          variants: [variant({ price: 5, purchasable: false })],
        })
      )
    ).toEqual({ min: 50, max: 50 });
  });
});
