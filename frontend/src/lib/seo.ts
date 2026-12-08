import type { CatalogProduct } from "../api/catalog";
import { priceRange } from "./availability";
import type { CatalogUrlParams } from "./catalogParams";

/** Collapses whitespace and trims to a search-snippet length on a word boundary. */
export function metaDescription(
  text: string | null | undefined,
  fallback: string,
  max = 160
): string {
  const clean = (text ?? "").replace(/\s+/g, " ").trim();
  if (!clean) return fallback;
  if (clean.length <= max) return clean;
  const cut = clean.slice(0, max - 1);
  const lastSpace = cut.lastIndexOf(" ");
  return `${(lastSpace > max * 0.6 ? cut.slice(0, lastSpace) : cut).trimEnd()}…`;
}

/**
 * Canonical URL for catalog listings. Keeps only parameters that define a distinct,
 * indexable listing (category, brand, page); sort order and price bounds are views
 * of the same listing.
 */
export function catalogCanonical(path: string, p: CatalogUrlParams): string {
  const qs = new URLSearchParams();
  if (p.category) qs.set("category", p.category);
  if (p.brand) qs.set("brand", p.brand);
  if (p.page > 0) qs.set("page", String(p.page));
  const s = qs.toString();
  return s ? `${path}?${s}` : path;
}

/**
 * Free-text searches, price and availability filters produce near-duplicate (and, for
 * in-stock, fast-changing) pages; keep them out of the index.
 */
export function isCatalogIndexable(p: CatalogUrlParams): boolean {
  return !p.q && !p.minPrice && !p.maxPrice && !p.inStock;
}

/**
 * Serializes structured data for a `<script type="application/ld+json">` tag.
 * Escaping `<` prevents a value containing `</script>` from closing the tag (XSS).
 */
export function jsonLd(data: unknown): string {
  return JSON.stringify(data).replace(/</g, "\\u003c");
}

/** Absolute URL when the public frontend origin is configured, else the path itself. */
export function absoluteUrl(path: string): string {
  const origin = (process.env.NEXT_PUBLIC_FRONTEND_URL ?? "")
    .trim()
    .replace(/\/+$/, "");
  return origin ? `${origin}${path}` : path;
}

/**
 * Hidden products (`listed: false`) are buyable by direct link but kept out of search engines:
 * no index, no structured data, no sitemap entry.
 */
export function isProductIndexable(product: CatalogProduct): boolean {
  return product.listed !== false;
}

/** schema.org Product for a catalog product, from public catalog fields only. */
export function productJsonLd(product: CatalogProduct, path: string) {
  const image =
    product.thumbnailUrl ?? product.images?.[0]?.imageUrl ?? undefined;
  const variants = product.variants ?? [];
  // Mirrors the purchase rules: with variants, any purchasable variant with stock (or
  // untracked stock, or backorder) makes the offer in stock.
  const inStock =
    product.purchasable &&
    (variants.length > 0
      ? variants.some(
          (v) =>
            v.purchasable &&
            (v.stock == null || v.stock > 0 || !!v.backorderEnabled)
        )
      : product.stock == null || product.stock > 0);
  const preorder =
    product.purchasable &&
    (product.preorderEnabled ||
      variants.some((v) => v.purchasable && v.preorderEnabled));
  return {
    "@context": "https://schema.org",
    "@type": "Product",
    name: product.name,
    description: product.description ?? undefined,
    image,
    sku: product.sku ?? undefined,
    brand: product.brand
      ? { "@type": "Brand", name: product.brand }
      : undefined,
    category: product.category ?? undefined,
    offers: {
      "@type": "Offer",
      url: absoluteUrl(path),
      // The lowest price a shopper can pay (the cheapest variant when there are several).
      price: priceRange(product).min,
      priceCurrency: (product.currency || "USD").toUpperCase(),
      availability: inStock
        ? "https://schema.org/InStock"
        : preorder
          ? "https://schema.org/PreOrder"
          : "https://schema.org/OutOfStock",
    },
  };
}
