import type { CatalogProduct, CatalogVariant } from "../api/catalog";

/**
 * Client-side mirror of the backend's availability rules (ProductIndexingService#isInStock and
 * order creation). Display-only: the server re-checks at checkout and stays authoritative.
 */

/**
 * Whether a variant can be put in the cart right now. Null stock means "not tracked". The
 * server only sends `preorderEnabled=true` while the company accepts pre-orders.
 */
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
  return (
    p.stock == null || p.stock > 0 || !!p.backorderEnabled || p.preorderEnabled
  );
}

/**
 * Lowest and highest selling price across the variants a customer can actually buy
 * (`purchasable`), so a disabled cheap variant never becomes the advertised "From" price. Falls
 * back to the product price when there are no variants or none is purchasable.
 */
export function priceRange(p: CatalogProduct): { min: number; max: number } {
  const prices = (p.variants ?? [])
    .filter((v) => v.purchasable)
    .map((v) => v.price);
  if (prices.length === 0) return { min: p.price, max: p.price };
  return { min: Math.min(...prices), max: Math.max(...prices) };
}
