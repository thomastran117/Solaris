"use client";

import { useQuery } from "@tanstack/react-query";
import { Package } from "lucide-react";
import { pricingApi } from "../../api/pricing";
import { cartSubtotal, type CartLine } from "../../stores/cartSlice";
import {
  blockedLines,
  currentLineIssues,
  isBlocking,
  issueMessage,
  toQuoteItems,
} from "../../lib/checkout";
import { cn } from "../../lib/cn";
import type { ShipTo } from "../../types/checkout";
import { formatMoney } from "../../lib/format";
import { Card, CardContent, CardHeader, CardTitle } from "../ui/Card";
import { Skeleton } from "../ui/Skeleton";

export interface QuoteOptions {
  couponCode?: string;
  /** Adds tax for the address. */
  shipTo?: ShipTo | null;
  /** Adds tax for the store. */
  pickupLocationId?: string;
  /** Price of the chosen shipping rate. */
  shippingAmount?: number;
  /** Use as many loyalty points as fit. */
  usePoints?: boolean;
  useStoreCredit?: boolean;
}

/** The server limits the points to what fits, so asking for this many means "all of them". */
const ALL_POINTS = 2_147_483_647;

/**
 * Server-priced preview of the lines (POST /pricing/quote): promotions, coupon
 * and, once a destination is known, tax. The order is re-priced on creation.
 */
export function useCartQuote(
  lines: CartLine[],
  currency: string,
  {
    couponCode,
    shipTo,
    pickupLocationId,
    shippingAmount,
    usePoints = false,
    useStoreCredit = false,
  }: QuoteOptions = {}
) {
  const items = toQuoteItems(lines);
  const coupon = couponCode?.trim() || undefined;
  return useQuery({
    queryKey: [
      "pricing-quote",
      currency,
      items,
      coupon ?? null,
      shipTo ?? null,
      pickupLocationId ?? null,
      shippingAmount ?? null,
      usePoints,
      useStoreCredit,
    ],
    queryFn: () =>
      pricingApi
        .quote({
          items,
          currency,
          couponCode: coupon,
          shippingAmount,
          loyaltyPointsToRedeem: usePoints ? ALL_POINTS : undefined,
          useStoreCredit: useStoreCredit || undefined,
          pickupLocationId: pickupLocationId || undefined,
          destinationCountry: shipTo?.shipCountry,
          // The quote accepts 2-letter codes only; omit full names rather than guess.
          destinationState: /^[A-Za-z]{2}$/.test(shipTo?.shipState ?? "")
            ? shipTo!.shipState.toUpperCase()
            : undefined,
          destinationPostalCode: shipTo?.shipPostalCode,
        })
        .then((r) => r.data),
    enabled: items.length > 0,
    placeholderData: (previous) => previous,
    staleTime: 30_000,
  });
}

function Row({
  label,
  value,
  strong,
  muted,
}: {
  label: string;
  value: string;
  strong?: boolean;
  muted?: boolean;
}) {
  return (
    <div className="flex justify-between gap-4">
      <dt className={muted ? "text-muted-foreground" : "text-foreground"}>
        {label}
      </dt>
      <dd
        className={
          strong
            ? "font-semibold tabular-nums text-foreground"
            : "tabular-nums text-foreground"
        }
      >
        {value}
      </dd>
    </div>
  );
}

export function OrderSummary({
  lines,
  currency,
  quoteOptions,
  final = false,
  showLines = true,
  footnote = "Shipping and tax are added once you choose how to get your order.",
}: {
  lines: CartLine[];
  currency: string;
  quoteOptions?: QuoteOptions;
  /** Everything is included, so this is the amount that will be charged. */
  final?: boolean;
  showLines?: boolean;
  footnote?: string;
}) {
  const quote = useCartQuote(lines, currency, quoteOptions);
  const q = quote.data;
  const issues = currentLineIssues(lines, quote);
  const blocked = blockedLines(lines, issues);
  const money = (n: number) => formatMoney(n, currency);

  return (
    <Card>
      <CardHeader>
        <CardTitle>Order summary</CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        {blocked.length > 0 && (
          <p
            role="alert"
            className="rounded-md border border-danger/30 bg-danger-subtle px-3 py-2 text-xs font-medium text-danger"
          >
            {blocked.length === 1
              ? "An item in your cart needs your attention."
              : `${blocked.length} items in your cart need your attention.`}
          </p>
        )}
        {showLines && (
          <ul className="divide-y text-sm">
            {lines.map((line) => {
              const issue = issues.get(line.lineId);
              const detail =
                line.kind === "product" ? line.variantLabel : line.summary;
              return (
                <li key={line.lineId} className="flex items-center gap-3 py-3">
                  <span className="relative size-12 shrink-0 overflow-hidden rounded-md border bg-muted">
                    {line.thumbnailUrl ? (
                      <img
                        src={line.thumbnailUrl}
                        alt=""
                        className="size-full object-cover"
                      />
                    ) : (
                      <Package
                        className="m-auto mt-3 size-5 text-muted-foreground"
                        aria-hidden
                      />
                    )}
                    <span className="absolute -right-1 -top-1 flex size-5 items-center justify-center rounded-full bg-foreground text-[10px] font-semibold text-background">
                      {line.quantity}
                    </span>
                  </span>
                  <span className="min-w-0 flex-1">
                    <span className="line-clamp-1 font-medium text-foreground">
                      {line.name}
                    </span>
                    {detail && (
                      <span className="line-clamp-1 text-xs text-muted-foreground">
                        {detail}
                      </span>
                    )}
                    {issue && (
                      <span
                        className={cn(
                          "block text-xs font-medium",
                          isBlocking(line, issue)
                            ? "text-danger"
                            : "text-success"
                        )}
                      >
                        {issueMessage(line, issue)}
                      </span>
                    )}
                  </span>
                  <span className="tabular-nums text-foreground">
                    {money((issue?.unitPrice ?? line.price) * line.quantity)}
                  </span>
                </li>
              );
            })}
          </ul>
        )}

        {quote.isPending && lines.length > 0 ? (
          <div className="space-y-2" aria-busy>
            <Skeleton className="h-4 w-full" />
            <Skeleton className="h-4 w-2/3" />
            <Skeleton className="h-5 w-full" />
          </div>
        ) : (
          <dl className="space-y-2 border-t pt-4 text-sm">
            <Row
              label="Subtotal"
              value={money(q?.subtotal ?? cartSubtotal(lines))}
              muted
            />
            {!!q?.promotionSavings && (
              <Row
                label="Promotions"
                value={`−${money(q.promotionSavings)}`}
                muted
              />
            )}
            {!!q?.couponSavings && (
              <Row
                label={
                  q.appliedCouponCode
                    ? `Coupon (${q.appliedCouponCode})`
                    : "Coupon"
                }
                value={`−${money(q.couponSavings)}`}
                muted
              />
            )}
            {!!q?.premiumDiscount && (
              <Row
                label="Premium discount"
                value={`−${money(q.premiumDiscount)}`}
                muted
              />
            )}
            {q && quoteOptions?.shippingAmount !== undefined && (
              <Row
                label="Shipping"
                value={q.shippingAmount > 0 ? money(q.shippingAmount) : "Free"}
                muted
              />
            )}
            {q && q.taxSource !== "NONE" && (
              <Row
                label={final ? "Tax" : "Estimated tax"}
                value={money(q.taxAmount)}
                muted
              />
            )}
            {!!q?.rewards?.pointsDiscount && (
              <Row
                label={`Points (${q.rewards.redeemedPoints.toLocaleString()})`}
                value={`−${money(q.rewards.pointsDiscount)}`}
                muted
              />
            )}
            {!!q?.rewards?.creditApplied && (
              <Row
                label="Store credit"
                value={`−${money(q.rewards.creditApplied)}`}
                muted
              />
            )}
            <div className="border-t pt-2">
              <Row
                label={final ? "Total" : "Estimated total"}
                value={money(q?.finalTotal ?? cartSubtotal(lines))}
                strong
              />
            </div>
          </dl>
        )}

        {quote.isError && (
          <p className="text-xs text-warning">
            We couldn&apos;t refresh prices just now; totals use the prices
            shown when you added items.
          </p>
        )}
        {q?.warnings?.map((w) => (
          <p key={w} className="text-xs text-warning">
            {w}
          </p>
        ))}
        {footnote && !final && (
          <p className="text-xs text-muted-foreground">{footnote}</p>
        )}
      </CardContent>
    </Card>
  );
}
