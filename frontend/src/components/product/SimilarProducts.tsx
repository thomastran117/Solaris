"use client";

import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { ShoppingBag } from "lucide-react";
import { catalogApi } from "../../api/catalog";
import { productKeys } from "../../api/keys";
import { formatMoney } from "../../lib/format";
import { SectionHeader } from "../ui/SectionHeader";
import { Skeleton } from "../ui/Skeleton";

interface Props {
  marketplaceId: string;
  productId: string;
  currency: string;
}

/**
 * "You may also like" for a product page. Recommendations are optional, so an empty result
 * hides the section and a failed request shows a quiet note instead of an error panel.
 */
export default function SimilarProducts({
  marketplaceId,
  productId,
  currency,
}: Props) {
  const { data, isLoading, isError } = useQuery({
    queryKey: productKeys.similar(marketplaceId, productId),
    queryFn: () =>
      catalogApi.getSimilar(marketplaceId, productId).then((r) => r.data),
    staleTime: 5 * 60 * 1000,
  });

  if (!isLoading && !isError && (!data || data.length === 0)) return null;

  return (
    <section aria-labelledby="similar-heading" className="mt-14">
      <SectionHeader
        title={<span id="similar-heading">You may also like</span>}
      />
      {isLoading ? (
        <div
          className="mt-4 grid grid-cols-2 gap-4 sm:grid-cols-4"
          aria-busy="true"
        >
          {Array.from({ length: 4 }).map((_, i) => (
            <Skeleton key={i} className="aspect-square rounded-xl" />
          ))}
        </div>
      ) : isError ? (
        <p className="mt-4 text-sm text-muted-foreground">
          Recommendations are unavailable right now.
        </p>
      ) : (
        <ul className="mt-4 grid grid-cols-2 gap-4 sm:grid-cols-4">
          {data!.map((p) => (
            <li key={p.id}>
              <Link
                href={`/products/${p.id}`}
                className="group block overflow-hidden rounded-xl border bg-surface focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
              >
                <div className="flex aspect-square items-center justify-center bg-muted">
                  {p.thumbnailUrl ? (
                    <img
                      src={p.thumbnailUrl}
                      alt=""
                      loading="lazy"
                      className="size-full object-cover"
                    />
                  ) : (
                    <ShoppingBag
                      className="size-8 text-muted-foreground"
                      aria-hidden
                    />
                  )}
                </div>
                <div className="p-3">
                  <p className="line-clamp-2 text-sm font-medium text-foreground">
                    {p.name}
                  </p>
                  <p className="mt-1 text-sm font-semibold tabular-nums text-foreground">
                    {formatMoney(
                      p.price,
                      (p.currency ?? currency).toUpperCase()
                    )}
                  </p>
                </div>
              </Link>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
