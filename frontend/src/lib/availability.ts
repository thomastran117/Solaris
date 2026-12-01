import type { CatalogProduct, CatalogVariant } from "../api/catalog";

/**
 * Client-side mirror of the backend's availability rules (ProductIndexingService#isInStock and
 * order creation). Display-only: the server re-checks at checkout and stays authoritative.
 */

/** Whether a variant can be put in the cart right now. Null stock means "not tracked". */
export function isVariantAvailable(v: CatalogVariant): boolean {
  if (!v.purchasable) return false;
  return (
    v.stock == null || v.stock > 0 || !!v.backorderEnabled || v.preorderEnabled
  );
}

/**
 * Whether any purchase option exists: the product itself when it has no variants, otherwise
 * at least one available variant.
 */
export function isProductAvailable(p: CatalogProduct): boolean {
  if (!p.purchasable) return false;
  const variants = p.variants ?? [];
  if (variants.length > 0) return variants.some(isVariantAvailable);
  return p.stock == null || p.stock > 0 || p.preorderEnabled;
}

/** Lowest and highest selling price across the variants (or the product price). */
export function priceRange(p: CatalogProduct): { min: number; max: number } {
  const variants = p.variants ?? [];
  if (variants.length === 0) return { min: p.price, max: p.price };
  const prices = variants.map((v) => v.price);
  return { min: Math.min(...prices), max: Math.max(...prices) };
}
