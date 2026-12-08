import { motion } from "framer-motion";
import { SearchX } from "lucide-react";
import type { CatalogProduct } from "../../api/catalog";
import { useAnims } from "../../hooks/useAnims";
import ProductCard from "../product/ProductCard";
import { Button } from "../ui/Button";
import { EmptyState } from "../ui/EmptyState";
import { ErrorState } from "../ui/ErrorState";
import { Pagination } from "../ui/Pagination";
import { Skeleton } from "../ui/Skeleton";

interface Props {
  products: CatalogProduct[];
  isLoading: boolean;
  isError: boolean;
  isRefetching: boolean;
  onRetry: () => void;
  page: number;
  totalPages: number;
  totalItems: number;
  pageSize: number;
  onPageChange: (page: number) => void;
  hasFilters: boolean;
  onClearFilters: () => void;
}

/**
 * The results region of a catalog page (marketplace browse, company storefront): loading
 * skeleton, error with retry, empty state, product grid and pagination. An error is never
 * shown as "No products found" — a failed search and an empty one need different actions.
 */
export default function CatalogResults({
  products,
  isLoading,
  isError,
  isRefetching,
  onRetry,
  page,
  totalPages,
  totalItems,
  pageSize,
  onPageChange,
  hasFilters,
  onClearFilters,
}: Props) {
  const { fadeInUp, stagger } = useAnims();

  if (isLoading) {
    return (
      <div
        className="grid grid-cols-2 sm:grid-cols-3 xl:grid-cols-4 gap-4"
        aria-busy="true"
        aria-label="Loading products"
      >
        {Array.from({ length: 12 }).map((_, i) => (
          <div key={i} className="overflow-hidden rounded-xl border bg-surface">
            <Skeleton className="aspect-square rounded-none" />
            <div className="space-y-2 p-4">
              <Skeleton className="h-2.5 w-2/3" />
              <Skeleton className="h-3.5" />
              <Skeleton className="h-3.5 w-4/5" />
            </div>
          </div>
        ))}
      </div>
    );
  }

  if (isError) {
    return (
      <ErrorState
        title="Search is unavailable"
        description="We couldn't load products right now. Your filters are kept — try again in a moment."
        onRetry={onRetry}
        retrying={isRefetching}
      />
    );
  }

  if (products.length === 0) {
    // A page past the end (e.g. after results shrank) is not "no results".
    if (page > 0 && totalItems > 0) {
      return (
        <EmptyState
          icon={SearchX}
          title="This page is empty"
          description="There are fewer results than before."
          action={
            <Button onClick={() => onPageChange(0)}>
              Back to the first page
            </Button>
          }
        />
      );
    }
    return (
      <EmptyState
        icon={SearchX}
        title="No products found"
        description="Try a different search term or remove some filters."
        action={
          hasFilters ? (
            <Button variant="outline" onClick={onClearFilters}>
              Clear all filters
            </Button>
          ) : undefined
        }
      />
    );
  }

  return (
    <>
      <motion.div
        variants={stagger}
        initial="hidden"
        animate="visible"
        className="grid grid-cols-2 sm:grid-cols-3 xl:grid-cols-4 gap-4"
      >
        {products.map((product) => (
          <ProductCard key={product.id} product={product} variants={fadeInUp} />
        ))}
      </motion.div>
      {totalPages > 1 && (
        <Pagination
          className="mt-10"
          page={page}
          totalPages={totalPages}
          totalItems={totalItems}
          pageSize={pageSize}
          onPageChange={onPageChange}
        />
      )}
    </>
  );
}
