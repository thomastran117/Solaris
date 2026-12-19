"use client";

import Link from "next/link";
import { Minus, Package, Plus, Trash2 } from "lucide-react";
import { useCart } from "../../hooks/useCart";
import { isBlocking, issueMessage } from "../../lib/checkout";
import { MAX_LINE_QUANTITY, type CartLine } from "../../stores/cartSlice";
import type { LineAvailability } from "../../types/pricing";
import { formatMoney } from "../../lib/format";
import { cn } from "../../lib/cn";
import { Button } from "../ui/Button";
import { IconButton } from "../ui/IconButton";

function lineHref(line: CartLine): string {
  return line.kind === "product"
    ? `/products/${line.productId}`
    : `/kits/${line.companyId}/${line.kitId}`;
}

/** One cart line with quantity controls. Used by the drawer and the cart page. */
export function CartLineItem({
  line,
  issue,
  compact = false,
  onNavigate,
}: {
  line: CartLine;
  /** What the latest quote says about this line, shown with a way to fix it. */
  issue?: LineAvailability;
  /** Smaller thumbnail for the drawer. */
  compact?: boolean;
  /** Called when the line's link is followed (the drawer closes itself). */
  onNavigate?: () => void;
}) {
  const cart = useCart();
  const currentPrice = issue?.unitPrice ?? line.price;
  const detail = line.kind === "product" ? line.variantLabel : line.summary;

  return (
    <li className="flex gap-4 py-4">
      <Link
        href={lineHref(line)}
        onClick={onNavigate}
        className={cn(
          "shrink-0 overflow-hidden rounded-lg border bg-muted",
          compact ? "size-16" : "size-20 sm:size-24"
        )}
        tabIndex={-1}
        aria-hidden
      >
        {line.thumbnailUrl ? (
          <img
            src={line.thumbnailUrl}
            alt=""
            className="size-full object-cover"
          />
        ) : (
          <span className="flex size-full items-center justify-center">
            <Package className="size-6 text-muted-foreground" />
          </span>
        )}
      </Link>

      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0">
            <Link
              href={lineHref(line)}
              onClick={onNavigate}
              className="line-clamp-2 text-sm font-medium text-foreground hover:underline"
            >
              {line.name}
            </Link>
            {detail && (
              <p className="mt-0.5 line-clamp-2 text-xs text-muted-foreground">
                {line.kind === "kit" && (
                  <span className="font-medium">Kit · </span>
                )}
                {detail}
              </p>
            )}
          </div>
          <p className="shrink-0 text-sm font-semibold tabular-nums text-foreground">
            {formatMoney(currentPrice * line.quantity, line.currency)}
          </p>
        </div>

        {issue && (
          <div
            className="flex flex-wrap items-center gap-x-3 gap-y-1"
            role="status"
          >
            <p
              className={cn(
                "text-xs font-medium",
                isBlocking(line, issue) ? "text-danger" : "text-success"
              )}
            >
              {issueMessage(line, issue)}
            </p>
            {issue.reason === "INSUFFICIENT_STOCK" &&
              !!issue.availableQuantity && (
                <Button
                  variant="outline"
                  size="sm"
                  aria-label={`Change quantity of ${line.name} to ${issue.availableQuantity}`}
                  onClick={() =>
                    cart.setQuantity(line, issue.availableQuantity!)
                  }
                >
                  Change to {issue.availableQuantity}
                </Button>
              )}
            {issue.available && issue.priceChanged && (
              <Button
                variant="outline"
                size="sm"
                aria-label={`Accept the new price of ${line.name}`}
                onClick={() => cart.acceptPrice(line, currentPrice)}
              >
                Accept
              </Button>
            )}
          </div>
        )}

        <div className="mt-auto flex items-center justify-between gap-3 pt-1">
          <div
            className="flex items-center rounded-lg border"
            role="group"
            aria-label={`Quantity of ${line.name}`}
          >
            <IconButton
              size="icon-sm"
              aria-label="Decrease quantity"
              disabled={line.quantity <= 1}
              onClick={() => cart.setQuantity(line, line.quantity - 1)}
            >
              <Minus aria-hidden />
            </IconButton>
            <span
              className="w-8 text-center text-sm tabular-nums"
              aria-live="polite"
            >
              {line.quantity}
            </span>
            <IconButton
              size="icon-sm"
              aria-label="Increase quantity"
              disabled={line.quantity >= MAX_LINE_QUANTITY}
              onClick={() => cart.setQuantity(line, line.quantity + 1)}
            >
              <Plus aria-hidden />
            </IconButton>
          </div>
          <IconButton
            size="icon-sm"
            aria-label={`Remove ${line.name}`}
            disabled={!cart.canRemove(line)}
            onClick={() => cart.remove(line)}
          >
            <Trash2 aria-hidden />
          </IconButton>
        </div>
      </div>
    </li>
  );
}
