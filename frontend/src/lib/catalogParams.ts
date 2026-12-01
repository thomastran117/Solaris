import { parseCatalogSort } from "../components/search/catalogSort";
import type { CatalogSearchParams } from "../api/catalog";
import type { CatalogSortField } from "../types/search";

/** Page size for marketplace browse and company storefront results. */
export const CATALOG_PAGE_SIZE = 24;

/**
 * Catalog filters as they appear in the URL (`/browse`, `/c/:id`). Raw strings are
 * kept for price bounds because they are part of the TanStack Query key; parsing
 * them to numbers here would change the key shape and stop server-prefetched data
 * from matching the client query.
 */
export interface CatalogUrlParams {
  q: string;
  category: string | null;
  brand: string | null;
  minPrice: string | null;
  maxPrice: string | null;
  sort: CatalogSortField;
  direction: "asc" | "desc";
  page: number;
  /** Only products that can be bought now (`?inStock=true`). */
  inStock: boolean;
}

type ParamSource =
  | { get(name: string): string | null }
  | Record<string, string | string[] | undefined>;

function reader(source: ParamSource): (name: string) => string | null {
  if (typeof (source as { get?: unknown }).get === "function") {
    return (name) => (source as { get(n: string): string | null }).get(name);
  }
  const record = source as Record<string, string | string[] | undefined>;
  return (name) => {
    const v = record[name];
    return Array.isArray(v) ? (v[0] ?? null) : (v ?? null);
  };
}

/** A non-negative amount with at most two decimals; the backend rejects anything else. */
const PRICE_PATTERN = /^\d{1,9}(\.\d{1,2})?$/;

/**
 * A hand-edited or stale link can carry `minPrice=abc` or `-5`. Sending that would turn
 * the whole page into a 400, so unusable bounds are dropped instead.
 */
export function parsePriceParam(raw: string | null): string | null {
  if (raw == null) return null;
  const trimmed = raw.trim();
  return PRICE_PATTERN.test(trimmed) ? trimmed : null;
}

/**
 * Parses catalog filters from `useSearchParams()` in the browser or from a page's
 * awaited `searchParams` prop on the server, with identical results for both.
 */
export function parseCatalogUrlParams(source: ParamSource): CatalogUrlParams {
  const get = reader(source);
  const rawPage = Number(get("page") ?? "0");
  let minPrice = parsePriceParam(get("minPrice"));
  let maxPrice = parsePriceParam(get("maxPrice"));
  // A reversed range would match nothing (and the backend rejects it); read it as intended.
  if (
    minPrice != null &&
    maxPrice != null &&
    Number(minPrice) > Number(maxPrice)
  ) {
    [minPrice, maxPrice] = [maxPrice, minPrice];
  }
  return {
    q: get("q") ?? "",
    category: get("category"),
    brand: get("brand"),
    minPrice,
    maxPrice,
    sort: parseCatalogSort(get("sort")),
    direction: get("direction") === "asc" ? "asc" : "desc",
    page: Number.isFinite(rawPage) && rawPage >= 0 ? Math.floor(rawPage) : 0,
    inStock: get("inStock") === "true",
  };
}

/**
 * Unfiltered first page, as `/browse` requests it with no query string. The
 * home page reuses it so its "Popular picks" share the browse cache entry and
 * its server prefetch.
 */
export const DEFAULT_CATALOG_PARAMS: CatalogUrlParams = parseCatalogUrlParams(
  {}
);

/** Whether any narrowing filter (not the query, sort or page) is active. */
export function hasCatalogFilters(p: CatalogUrlParams): boolean {
  return !!(p.category || p.brand || p.minPrice || p.maxPrice || p.inStock);
}

/** The catalog search request for the given URL filters. */
export function catalogSearchRequest(p: CatalogUrlParams): CatalogSearchParams {
  return {
    q: p.q || undefined,
    category: p.category ?? undefined,
    brand: p.brand ?? undefined,
    minPrice: p.minPrice ? Number(p.minPrice) : undefined,
    maxPrice: p.maxPrice ? Number(p.maxPrice) : undefined,
    sort: p.sort,
    direction: p.direction,
    page: p.page,
    size: CATALOG_PAGE_SIZE,
    inStock: p.inStock || undefined,
  };
}

/** Ordered key segments for the filters (shared by browse and company catalog keys). */
export function catalogKeyParts(p: CatalogUrlParams) {
  return [
    p.q,
    p.category,
    p.brand,
    p.minPrice,
    p.maxPrice,
    p.sort,
    p.direction,
    p.page,
    p.inStock,
  ] as const;
}
