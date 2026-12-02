"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useSetSearchParams } from "../components/navigation/useSetSearchParams";
import { useSelector } from "react-redux";
import { useQuery } from "@tanstack/react-query";
import { motion } from "framer-motion";
import { SlidersHorizontal, X, ChevronLeft } from "lucide-react";
import { catalogApi } from "../api/catalog";
import SearchBar from "../components/search/SearchBar";
import FacetPanel, {
  EMPTY_FACET_SELECTION,
  type FacetSelection,
} from "../components/search/FacetPanel";
import CatalogResults from "../components/search/CatalogResults";
import { selectActiveMarketplaceId } from "../stores/marketplaceSlice";
import type { SearchFacets } from "../types/search";
import { useAnims } from "../hooks/useAnims";
import { formatCount } from "../lib/format";
import {
  CATALOG_PAGE_SIZE,
  catalogSearchRequest,
  hasCatalogFilters,
  parseCatalogUrlParams,
} from "../lib/catalogParams";
import { catalogKeys } from "../api/keys";
import { LAST_BROWSE_URL_KEY } from "../lib/routes";
import {
  CATALOG_SORT_OPTIONS,
  selectedCatalogSortIndex,
} from "../components/search/catalogSort";

const EMPTY_FACETS: SearchFacets = {
  categories: [],
  brands: [],
  priceRanges: [],
};

function FilterChip({
  label,
  onRemove,
}: {
  label: string;
  onRemove: () => void;
}) {
  return (
    <span className="inline-flex items-center gap-1.5 text-xs rounded-full border border-primary/40 bg-primary/10 px-3 py-1 text-foreground">
      {label}
      <button
        type="button"
        onClick={onRemove}
        aria-label={`Remove filter ${label}`}
      >
        <X className="w-3 h-3" aria-hidden />
      </button>
    </span>
  );
}

export default function BrowsePage() {
  const searchParams = useSearchParams();
  const setSearchParams = useSetSearchParams();
  const marketplaceId = useSelector(selectActiveMarketplaceId);
  const { fadeInUp } = useAnims();

  // Shared with the server page so prefetched data lands on the same query key.
  const urlParams = parseCatalogUrlParams(searchParams);
  const {
    q,
    category: categoryParam,
    brand: brandParam,
    minPrice: minPriceParam,
    maxPrice: maxPriceParam,
    sort: sortParam,
    direction: directionParam,
    page: pageParam,
    inStock: inStockParam,
  } = urlParams;

  const [mobileFacetsOpen, setMobileFacetsOpen] = useState(false);

  // Remember these results so a product page's "Back to catalogue" returns here.
  useEffect(() => {
    const qs = searchParams.toString();
    sessionStorage.setItem(
      LAST_BROWSE_URL_KEY,
      qs ? `/browse?${qs}` : "/browse"
    );
  }, [searchParams]);

  const facetSelection: FacetSelection = {
    category: categoryParam,
    brand: brandParam,
    minPrice: minPriceParam ? Number(minPriceParam) : null,
    maxPrice: maxPriceParam ? Number(maxPriceParam) : null,
    inStock: inStockParam,
  };

  /**
   * Applies filter changes and returns to the first page. Each discrete change is a history
   * entry (Back undoes it); every filter lives in the URL, so a refresh or a shared link
   * restores the same results.
   */
  function updateParams(updates: Record<string, string | null>) {
    const next = new URLSearchParams(searchParams);
    for (const [k, v] of Object.entries(updates)) {
      if (v == null) next.delete(k);
      else next.set(k, v);
    }
    next.set("page", "0");
    setSearchParams(next);
  }

  function handleSearch(newQ: string) {
    updateParams({ q: newQ || null, category: null, brand: null });
  }

  function handleFacetChange(sel: FacetSelection) {
    updateParams({
      category: sel.category,
      brand: sel.brand,
      minPrice: sel.minPrice != null ? String(sel.minPrice) : null,
      maxPrice: sel.maxPrice != null ? String(sel.maxPrice) : null,
      inStock: sel.inStock ? "true" : null,
    });
    setMobileFacetsOpen(false);
  }

  function handleSortChange(e: React.ChangeEvent<HTMLSelectElement>) {
    const opt = CATALOG_SORT_OPTIONS[Number(e.target.value)];
    updateParams({ sort: opt.sort, direction: opt.direction });
  }

  function handlePage(next: number) {
    const p = new URLSearchParams(searchParams);
    p.set("page", String(next));
    setSearchParams(p);
    window.scrollTo({ top: 0, behavior: "smooth" });
  }

  const searchResult = useQuery({
    queryKey: catalogKeys.browse(marketplaceId, urlParams),
    queryFn: () =>
      catalogApi
        .search(marketplaceId!, catalogSearchRequest(urlParams))
        .then((r) => r.data),
    enabled: !!marketplaceId,
    placeholderData: (prev) => prev,
  });

  const data = searchResult.data;
  const facets = data?.facets ?? EMPTY_FACETS;
  const products = data?.items ?? [];
  const totalPages = data?.totalPages ?? 0;
  const totalElements = data?.totalElements ?? 0;
  // With placeholderData a failed search would otherwise keep showing the previous filters'
  // results; the error state (with its own retry spinner) replaces them instead.
  const showError = searchResult.isError;

  const selectedSortIndex = selectedCatalogSortIndex(sortParam, directionParam);
  const hasActiveFilters = hasCatalogFilters(urlParams);

  if (!marketplaceId) {
    return (
      <div className="min-h-[60vh] flex items-center justify-center">
        <p className="text-muted-foreground text-sm">
          No marketplace selected.
        </p>
      </div>
    );
  }

  return (
    <div className="bg-background relative overflow-hidden">
      <div className="relative z-10 max-w-7xl mx-auto px-4 sm:px-6 py-8">
        {/* Header */}
        <motion.div
          variants={fadeInUp}
          initial="hidden"
          animate="visible"
          className="mb-6"
        >
          <Link
            href="/"
            className="inline-flex items-center gap-1.5 text-sm text-muted-foreground hover:text-foreground transition-colors mb-5"
          >
            <ChevronLeft className="w-4 h-4" aria-hidden />
            Home
          </Link>
          <h1 className="text-3xl md:text-4xl font-semibold text-foreground mb-4">
            {q ? <>Results for “{q}”</> : "Browse Products"}
          </h1>
          <div className="max-w-xl">
            <SearchBar
              onSearch={handleSearch}
              initialValue={q}
              placeholder="Search products, brands, categories…"
            />
          </div>
        </motion.div>

        <div className="flex gap-6">
          {/* Facet sidebar — desktop */}
          <aside
            className="hidden lg:block w-56 flex-shrink-0"
            aria-label="Filters"
          >
            <div className="sticky top-24">
              <FacetPanel
                facets={facets}
                selected={facetSelection}
                onChange={handleFacetChange}
              />
            </div>
          </aside>

          {/* Main content */}
          <div className="flex-1 min-w-0">
            {/* Toolbar */}
            <div className="flex items-center justify-between gap-3 mb-5">
              <div className="flex items-center gap-2 flex-wrap">
                {searchResult.isFetching && !searchResult.isLoading && (
                  <div
                    className="w-3.5 h-3.5 rounded-full border border-primary/40 border-t-primary animate-spin"
                    aria-hidden
                  />
                )}
                <span
                  className="text-sm text-muted-foreground"
                  aria-live="polite"
                >
                  {searchResult.isLoading
                    ? "Searching…"
                    : showError
                      ? "Results unavailable"
                      : `${formatCount(totalElements)} product${totalElements !== 1 ? "s" : ""}`}
                </span>
                {hasActiveFilters && (
                  <button
                    type="button"
                    onClick={() => handleFacetChange(EMPTY_FACET_SELECTION)}
                    className="inline-flex items-center gap-1 text-xs text-link hover:text-link transition-colors"
                  >
                    <X className="w-3 h-3" aria-hidden />
                    Clear filters
                  </button>
                )}
              </div>
              <div className="flex items-center gap-2">
                {/* Mobile filter toggle */}
                <button
                  type="button"
                  aria-expanded={mobileFacetsOpen}
                  onClick={() => setMobileFacetsOpen((v) => !v)}
                  className="lg:hidden flex items-center gap-1.5 text-sm text-muted-foreground border border-border rounded-full px-3 py-1.5 hover:bg-muted transition-colors"
                >
                  <SlidersHorizontal className="w-3.5 h-3.5" aria-hidden />
                  Filters
                  {hasActiveFilters && (
                    <span className="w-1.5 h-1.5 rounded-full bg-primary" />
                  )}
                </button>
                <select
                  value={selectedSortIndex}
                  onChange={handleSortChange}
                  aria-label="Sort products"
                  className="text-sm bg-surface border border-border rounded-full px-3 py-1.5 text-muted-foreground focus:outline-none focus:border-ring appearance-none cursor-pointer"
                >
                  {CATALOG_SORT_OPTIONS.map((o, i) => (
                    <option
                      key={i}
                      value={i}
                      className="bg-surface text-foreground"
                    >
                      {o.label}
                    </option>
                  ))}
                </select>
              </div>
            </div>

            {/* Mobile facet panel */}
            {mobileFacetsOpen && (
              <div className="lg:hidden mb-5">
                <FacetPanel
                  facets={facets}
                  selected={facetSelection}
                  onChange={handleFacetChange}
                />
              </div>
            )}

            {/* Active filter chips */}
            {hasActiveFilters && (
              <div className="flex flex-wrap gap-2 mb-4">
                {categoryParam && (
                  <FilterChip
                    label={categoryParam}
                    onRemove={() => updateParams({ category: null })}
                  />
                )}
                {brandParam && (
                  <FilterChip
                    label={brandParam}
                    onRemove={() => updateParams({ brand: null })}
                  />
                )}
                {(minPriceParam || maxPriceParam) && (
                  <FilterChip
                    label={`${minPriceParam ? `$${minPriceParam}` : ""}${minPriceParam && maxPriceParam ? " – " : ""}${maxPriceParam ? `$${maxPriceParam}` : "+"}`}
                    onRemove={() =>
                      updateParams({ minPrice: null, maxPrice: null })
                    }
                  />
                )}
                {inStockParam && (
                  <FilterChip
                    label="In stock"
                    onRemove={() => updateParams({ inStock: null })}
                  />
                )}
              </div>
            )}

            <CatalogResults
              products={products}
              isLoading={searchResult.isLoading}
              isError={showError}
              isRefetching={searchResult.isFetching}
              onRetry={() => void searchResult.refetch()}
              page={pageParam}
              totalPages={totalPages}
              totalItems={totalElements}
              pageSize={CATALOG_PAGE_SIZE}
              onPageChange={handlePage}
              hasFilters={hasActiveFilters}
              onClearFilters={() => handleFacetChange(EMPTY_FACET_SELECTION)}
            />
          </div>
        </div>
      </div>
    </div>
  );
}
