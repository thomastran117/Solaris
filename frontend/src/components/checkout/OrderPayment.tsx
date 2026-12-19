"use client";

import { useState } from "react";
import Link from "next/link";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  CheckCircle2,
  Clock,
  Loader2,
  ShieldAlert,
  ShoppingBag,
  XCircle,
} from "lucide-react";
import { guestOrdersApi } from "../../api/guestOrders";
import { ordersApi } from "../../api/orders";
import { useCart } from "../../hooks/useCart";
import {
  paymentStatusKey,
  usePaymentStatus,
} from "../../hooks/usePaymentStatus";
import { apiErrorStatus } from "../../lib/apiError";
import { formatMoney } from "../../lib/format";
import { useAppSelector } from "../../stores/hooks";
import type { Order, PaymentStatusInfo } from "../../types/order";
import { FormAlert } from "../auth/AuthShell";
import { Button } from "../ui/Button";
import { Card, CardContent, CardHeader, CardTitle } from "../ui/Card";
import { EmptyState } from "../ui/EmptyState";
import { ErrorState } from "../ui/ErrorState";
import { Skeleton } from "../ui/Skeleton";
import { GuestOrderLinkForm } from "./GuestOrderLinkForm";
import { PaymentPanel } from "./PaymentPanel";

/** The order and what happened to its payment, for a signed-in buyer or a guest with a token. */
export function useOrderPayment(
  orderId: string,
  guestToken: string | null,
  justPaid = false
) {
  const order = useQuery({
    queryKey: guestToken ? ["guest-order", orderId] : ["order", orderId],
    queryFn: () =>
      (guestToken
        ? guestOrdersApi.get(orderId, guestToken)
        : ordersApi.get(orderId)
      ).then((r) => r.data),
  });
  const status = usePaymentStatus(orderId, { guestToken, justPaid });
  return { order, status };
}

const holdNote = (info: PaymentStatusInfo) =>
  info.holdExpiresAt
    ? `Your items are held until ${new Date(info.holdExpiresAt).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })}.`
    : null;

/**
 * Payment and confirmation for a placed order. What it shows comes only from the payment-status
 * API: a URL such as `?placed=1` can be typed by anyone and decides nothing.
 */
export function OrderPayment({
  orderId,
  guestToken,
  publishableKey,
  returnUrl,
  orderHref,
}: {
  orderId: string;
  /** Set for guests: the order's access token. */
  guestToken: string | null;
  publishableKey: string | null;
  /** Where Stripe sends the buyer back after a redirect. */
  returnUrl: string;
  /** The order's own page, linked from the confirmation; omit when already on it. */
  orderHref?: string;
}) {
  const queryClient = useQueryClient();
  const [justPaid, setJustPaid] = useState(false);
  const { order, status } = useOrderPayment(orderId, guestToken, justPaid);

  if (order.isPending || status.isPending) {
    return <Skeleton className="h-96 w-full rounded-xl" />;
  }
  if (order.isError || status.isError) {
    // Wrong, expired and unknown tokens all look like a missing order.
    if (guestToken && apiErrorStatus(order.error ?? status.error) === 404) {
      return <GuestOrderLinkForm orderId={orderId} expired />;
    }
    return (
      <ErrorState
        title="We couldn't load your order"
        onRetry={() => {
          void order.refetch();
          void status.refetch();
        }}
        retrying={order.isFetching || status.isFetching}
      />
    );
  }

  const o = order.data;
  const info = status.data;
  const viewOrder = orderHref && (
    <Button asChild>
      <Link href={orderHref}>View order</Link>
    </Button>
  );

  switch (info.status) {
    case "SUCCEEDED":
      return (
        <div className="space-y-6" aria-live="polite">
          <EmptyState
            icon={CheckCircle2}
            title="Thank you, your order is placed"
            description={
              info.receipt === "SENT"
                ? "We've emailed your receipt."
                : "Your receipt is on its way to your inbox."
            }
            action={viewOrder}
          />
          <OrderLines order={o} />
        </div>
      );
    case "PROCESSING":
      return (
        <div className="space-y-6" aria-live="polite">
          <EmptyState
            icon={Loader2}
            title="Confirming your payment"
            description="Your bank is still confirming the payment. This page updates on its own; there's no need to pay again."
          />
          <OrderLines order={o} />
        </div>
      );
    case "UNDER_REVIEW":
      return (
        <EmptyState
          icon={ShieldAlert}
          title="Your order is being reviewed"
          description="We're doing a quick security check before taking payment. We'll email you when it's done."
          action={viewOrder}
        />
      );
    case "EXPIRED":
    case "FAILED":
    case "CANCELLED":
    case "REFUND_PENDING":
    case "REFUNDED":
      return <ClosedOrder order={o} info={info} guest={!!guestToken} />;
    default:
      return (
        <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_380px]">
          <div className="space-y-6" aria-live="polite">
            {info.status === "FAILED_RETRYABLE" ? (
              <FormAlert>
                Your payment was declined. Try another card or payment method.{" "}
                {holdNote(info)}
              </FormAlert>
            ) : (
              <FormAlert variant="success">
                Your items are reserved. Pay to place the order.{" "}
                {holdNote(info)}
              </FormAlert>
            )}
            <PaymentPanel
              order={o}
              publishableKey={publishableKey}
              returnUrl={returnUrl}
              onConfirmed={() => {
                setJustPaid(true);
                void queryClient.invalidateQueries({
                  queryKey: paymentStatusKey(orderId),
                });
              }}
            />
          </div>
          <aside className="lg:sticky lg:top-24 lg:self-start">
            <OrderLines order={o} />
          </aside>
        </div>
      );
  }
}

function ClosedOrder({
  order,
  info,
  guest,
}: {
  order: Order;
  info: PaymentStatusInfo;
  guest: boolean;
}) {
  const cart = useCart();
  const signedIn = useAppSelector((s) => !!s.auth.accessToken);
  const [restored, setRestored] = useState(false);
  // Bundle components were priced as a bundle; adding them back one by one would change the price.
  const products = order.items.filter((i) => i.productId && !i.bundleName);
  const copy = {
    EXPIRED: {
      icon: Clock,
      title: "This order expired",
      description:
        "It wasn't paid in time, so the items were released. Nothing was charged.",
    },
    FAILED: {
      icon: XCircle,
      title: "This order couldn't be completed",
      description: "Nothing was charged, or the charge has been refunded.",
    },
    CANCELLED: {
      icon: XCircle,
      title: "This order was cancelled",
      description: "Nothing was charged.",
    },
    REFUND_PENDING: {
      icon: Clock,
      title: "Your refund is on its way",
      description:
        "This order was closed and we're returning your payment. It can take a few business days to show.",
    },
    REFUNDED: {
      icon: XCircle,
      title: "This order was refunded",
      description: "The refund goes back to how you paid.",
    },
  }[
    info.status as
      | "EXPIRED"
      | "FAILED"
      | "CANCELLED"
      | "REFUND_PENDING"
      | "REFUNDED"
  ];

  // A guest cart needs details an order doesn't carry; the account cart fills them in itself.
  const canRestore = signedIn && !guest && products.length > 0;

  return (
    <EmptyState
      icon={copy.icon}
      title={copy.title}
      description={
        restored
          ? "The items are back in your cart."
          : `${copy.description} Questions? Reply to your order email and we'll help.`
      }
      action={
        <div className="flex flex-wrap justify-center gap-2">
          {canRestore && !restored && (
            <Button
              onClick={() => {
                for (const item of products) {
                  cart.add({
                    kind: "product",
                    productId: item.productId!,
                    variantId: item.variantId,
                    variantLabel: item.variantTitle,
                    name: item.productName,
                    thumbnailUrl: null,
                    price: item.unitPrice,
                    currency: order.currency.toUpperCase(),
                    quantity: item.quantity,
                    companyId: "",
                  });
                }
                setRestored(true);
              }}
            >
              <ShoppingBag aria-hidden /> Put items back in cart
            </Button>
          )}
          <Button asChild variant="outline">
            <Link href={restored ? "/cart" : "/browse"}>
              {restored ? "Go to cart" : "Continue shopping"}
            </Link>
          </Button>
        </div>
      }
    />
  );
}

export function OrderLines({ order: o }: { order: Order }) {
  return (
    <Card>
      <CardHeader>
        <CardTitle>Order summary</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3 text-sm">
        <ul className="divide-y">
          {o.items.map((item) => (
            <li key={item.id} className="flex justify-between gap-3 py-2">
              <span className="min-w-0 text-foreground">
                {item.bundleName ?? item.productName}{" "}
                <span className="text-muted-foreground">× {item.quantity}</span>
                {item.variantTitle && (
                  <span className="block text-xs text-muted-foreground">
                    {item.variantTitle}
                  </span>
                )}
              </span>
              <span className="shrink-0 tabular-nums">
                {formatMoney(
                  item.unitPrice * item.quantity - item.discountAmount,
                  o.currency
                )}
              </span>
            </li>
          ))}
        </ul>
        {o.shippingCostCents > 0 && (
          <div className="flex justify-between border-t pt-3">
            <span className="text-muted-foreground">Shipping</span>
            <span className="tabular-nums">
              {formatMoney(
                o.shippingCostCents / 100,
                o.shippingRateCurrency ?? o.currency
              )}
            </span>
          </div>
        )}
        <div className="flex justify-between border-t pt-3 font-semibold">
          <span>Total</span>
          <span className="tabular-nums">
            {formatMoney(o.totalAmount, o.currency)}
          </span>
        </div>
      </CardContent>
    </Card>
  );
}
