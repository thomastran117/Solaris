"use client";

import Link from "next/link";
import { ArrowRight, ShoppingBag } from "lucide-react";
import { CartLineItem } from "../components/cart/CartLineItem";
import {
  OrderSummary,
  useCartQuote,
} from "../components/checkout/OrderSummary";
import { Button } from "../components/ui/Button";
import { Container } from "../components/ui/Container";
import { EmptyState } from "../components/ui/EmptyState";
import { ErrorState } from "../components/ui/ErrorState";
import { Skeleton } from "../components/ui/Skeleton";
import { useCart } from "../hooks/useCart";
import { blockedLines, currentLineIssues } from "../lib/checkout";
import { groupByCurrency, type CartLine } from "../stores/cartSlice";

export default function CartPage() {
  const { lines, count, ready, failed, retry, clear } = useCart();
  const groups = groupByCurrency(lines);

  return (
    <Container className="py-8 sm:py-12">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <h1 className="text-2xl font-semibold tracking-tight text-foreground sm:text-3xl">
          Your cart
          {ready && count > 0 && (
            <span className="ml-2 text-base font-normal text-muted-foreground">
              {count} {count === 1 ? "item" : "items"}
            </span>
          )}
        </h1>
        {ready && lines.length > 0 && (
          <Button variant="ghost" size="sm" onClick={clear}>
            Clear cart
          </Button>
        )}
      </div>

      <div className="mt-8">
        {failed ? (
          <ErrorState title="We couldn't load your cart" onRetry={retry} />
        ) : !ready ? (
          <div
            className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_380px]"
            aria-busy
          >
            <Skeleton className="h-64 rounded-xl" />
            <Skeleton className="h-64 rounded-xl" />
          </div>
        ) : lines.length === 0 ? (
          <EmptyState
            icon={ShoppingBag}
            title="Your cart is empty"
            description="Browse the marketplace and add something you love."
            action={
              <Button asChild>
                <Link href="/browse">Browse products</Link>
              </Button>
            }
          />
        ) : (
          <div className="space-y-12">
            {[...groups].map(([currency, group]) => (
              <CartGroup
                key={currency}
                currency={currency}
                lines={group}
                single={groups.size === 1}
              />
            ))}
          </div>
        )}
      </div>
    </Container>
  );
}

/** The items priced in one currency: an order is placed in a single currency. */
function CartGroup({
  currency,
  lines,
  single,
}: {
  currency: string;
  lines: CartLine[];
  single: boolean;
}) {
  // Same query key as the OrderSummary quote, so this shares its request.
  const issues = currentLineIssues(lines, useCartQuote(lines, currency));
  const blocked = blockedLines(lines, issues).length > 0;
  const label = single ? "Checkout" : `Check out ${currency} items`;

  return (
    <section
      aria-label={single ? undefined : `${currency} items`}
      className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_380px]"
    >
      <div>
        {!single && (
          <h2 className="mb-2 text-sm font-semibold text-foreground">
            Items priced in {currency}
          </h2>
        )}
        <ul className="divide-y rounded-xl border bg-surface px-4 sm:px-6">
          {lines.map((line) => (
            <CartLineItem
              key={line.lineId}
              line={line}
              issue={issues.get(line.lineId)}
            />
          ))}
        </ul>
      </div>
      <aside className="space-y-4 lg:sticky lg:top-24 lg:self-start">
        <OrderSummary
          lines={lines}
          currency={currency}
          showLines={false}
          footnote="Shipping and tax are calculated at checkout."
        />
        {blocked ? (
          <Button size="lg" className="w-full" disabled>
            {label}
          </Button>
        ) : (
          <Button asChild size="lg" className="w-full">
            <Link href={`/checkout?currency=${currency}`}>
              {label}
              <ArrowRight aria-hidden />
            </Link>
          </Button>
        )}
        <Button asChild variant="link" className="w-full">
          <Link href="/browse">Continue shopping</Link>
        </Button>
      </aside>
    </section>
  );
}
