"use client";

import { useQuery } from "@tanstack/react-query";
import { checkoutApi, checkoutKeys } from "../../api/checkout";
import { toOrderItem } from "../../lib/cart";
import { apiErrorMessage } from "../../lib/apiError";
import { formatMoney } from "../../lib/format";
import type { CartLine } from "../../stores/cartSlice";
import type { ShipTo } from "../../types/checkout";
import type { ShippingRate } from "../../types/order";
import { Button } from "../ui/Button";
import { RadioCard } from "../ui/RadioCard";
import { Skeleton } from "../ui/Skeleton";

/** Shipping prices for the cart, once there is a complete address. Nothing is reserved yet. */
export function useShippingRates(
  lines: CartLine[],
  currency: string,
  shipTo: ShipTo | null
) {
  const items = lines.map(toOrderItem);
  return useQuery({
    queryKey: checkoutKeys.shipping(currency, items, shipTo),
    queryFn: () =>
      checkoutApi
        .shippingRates({ items, currency, ...shipTo! })
        .then((r) => r.data),
    enabled: !!shipTo && items.length > 0,
    // The server honours these prices for 30 minutes, and each lookup costs money.
    staleTime: 20 * 60_000,
    refetchOnWindowFocus: false,
  });
}

export const cheapestRate = (rates: ShippingRate[]): ShippingRate | undefined =>
  [...rates].sort((a, b) => a.totalCents - b.totalCents)[0];

const estimate = (days: number | null) =>
  days === null
    ? "Delivery estimate unavailable"
    : `Est. ${days} day${days === 1 ? "" : "s"}`;

export function ShippingOptions({
  query,
  waiting,
  selected,
  onSelect,
  severalSellers,
}: {
  query: ReturnType<typeof useShippingRates>;
  /** The address is still incomplete. */
  waiting: boolean;
  selected: ShippingRate | undefined;
  onSelect: (rateId: string) => void;
  severalSellers: boolean;
}) {
  if (waiting) {
    return (
      <p className="text-sm text-muted-foreground">
        Enter your address to see shipping options.
      </p>
    );
  }
  if (query.isError) {
    return (
      <div role="alert" className="space-y-3">
        <p className="text-sm text-danger">
          {apiErrorMessage(query.error, "Couldn't load shipping options.")}
        </p>
        <Button
          type="button"
          variant="outline"
          size="sm"
          loading={query.isFetching}
          onClick={() => void query.refetch()}
        >
          Try again
        </Button>
      </div>
    );
  }
  if (!query.data) {
    return (
      <div className="space-y-2" aria-busy>
        <Skeleton className="h-16 rounded-xl" />
        <Skeleton className="h-16 rounded-xl" />
      </div>
    );
  }
  if (!query.data.shippingRequired) {
    return (
      <p className="text-sm text-muted-foreground">
        Nothing to ship: your gift cards arrive by email.
      </p>
    );
  }
  return (
    <div className="space-y-3">
      <fieldset className="space-y-2">
        <legend className="sr-only">Shipping options</legend>
        {query.data.rates.map((rate) => (
          <RadioCard
            key={rate.rateId}
            name="shipping-rate"
            value={rate.rateId}
            checked={selected?.rateId === rate.rateId}
            onChange={() => onSelect(rate.rateId)}
            title={`${rate.carrier} · ${rate.serviceName}`}
            description={estimate(rate.estimatedDays)}
            aside={
              rate.totalCents === 0
                ? "Free"
                : formatMoney(rate.totalCents / 100, rate.currency)
            }
          />
        ))}
      </fieldset>
      {severalSellers && (
        <p className="text-xs text-muted-foreground">
          Your items come from different sellers and may arrive separately. You
          pay for shipping once.
        </p>
      )}
    </div>
  );
}
