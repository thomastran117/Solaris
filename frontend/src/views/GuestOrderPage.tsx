"use client";

import { useState } from "react";
import { useParams } from "next/navigation";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { guestOrdersApi } from "../api/guestOrders";
import { GuestOrderLinkForm } from "../components/checkout/GuestOrderLinkForm";
import { OrderPayment } from "../components/checkout/OrderPayment";
import { FormAlert } from "../components/auth/AuthShell";
import OrderStatusTimeline from "../components/order/OrderStatusTimeline";
import { Button } from "../components/ui/Button";
import { Card, CardContent } from "../components/ui/Card";
import { ConfirmDialog } from "../components/ui/ConfirmDialog";
import { Container } from "../components/ui/Container";
import { PageHeader } from "../components/ui/PageHeader";
import { Skeleton } from "../components/ui/Skeleton";
import { useGuestOrderToken } from "../hooks/useGuestOrderToken";
import { paymentStatusKey } from "../hooks/usePaymentStatus";
import { apiErrorMessage } from "../lib/apiError";

const CANCELLABLE = new Set(["RESERVED", "PAID", "PACKED"]);

/**
 * A guest's order, opened from the link in their email (`#token=…`) or straight after checkout.
 * It polls for changes; the live order stream needs an account.
 */
export default function GuestOrderPage({
  stripePublishableKey = null,
}: {
  stripePublishableKey?: string | null;
}) {
  const { id } = useParams<{ id: string }>();
  const token = useGuestOrderToken(id, { fromFragment: true });

  return (
    <Container className="py-8 sm:py-12">
      <PageHeader
        title="Your order"
        description={`Order ${id.slice(0, 8).toUpperCase()}`}
      />
      <div className="mt-8 space-y-6">
        {token === undefined ? (
          <Skeleton className="h-96 w-full rounded-xl" />
        ) : token === null ? (
          <GuestOrderLinkForm orderId={id} />
        ) : (
          <>
            <OrderPayment
              orderId={id}
              guestToken={token}
              publishableKey={stripePublishableKey}
              returnUrl={`/guest/orders/${id}`}
            />
            <OrderProgress orderId={id} token={token} />
          </>
        )}
      </div>
    </Container>
  );
}

/** Where a paid order has got to, and cancelling it while that's still possible. */
function OrderProgress({ orderId, token }: { orderId: string; token: string }) {
  const queryClient = useQueryClient();
  const [confirming, setConfirming] = useState(false);
  // Shares OrderPayment's query, which polls through the payment status.
  const order = useQuery({
    queryKey: ["guest-order", orderId],
    queryFn: () => guestOrdersApi.get(orderId, token).then((r) => r.data),
    refetchInterval: 60_000,
  });
  const cancel = useMutation({
    mutationFn: () => guestOrdersApi.cancel(orderId, token),
    onSuccess: ({ data }) => {
      queryClient.setQueryData(["guest-order", orderId], data);
      void queryClient.invalidateQueries({
        queryKey: paymentStatusKey(orderId),
      });
      setConfirming(false);
    },
  });

  const o = order.data;
  if (!o) return null;
  const paidOrLater = ![
    "RESERVED",
    "UNDER_REVIEW",
    "FAILED",
    "CANCELLED",
  ].includes(o.status);

  return (
    <>
      {paidOrLater && (
        <Card>
          <CardContent className="pt-6">
            <OrderStatusTimeline
              status={o.status}
              fulfillmentMethod={o.fulfillmentMethod}
              hasPickupReady={o.items.some(
                (i) => i.fulfillmentStatus === "PICKUP_READY"
              )}
            />
          </CardContent>
        </Card>
      )}
      {cancel.isError && (
        <FormAlert>
          {apiErrorMessage(
            cancel.error,
            "We couldn't cancel this order. Please try again."
          )}
        </FormAlert>
      )}
      {CANCELLABLE.has(o.status) && (
        <div className="flex justify-end">
          <Button variant="outline" onClick={() => setConfirming(true)}>
            Cancel order
          </Button>
        </div>
      )}
      <ConfirmDialog
        open={confirming}
        onOpenChange={setConfirming}
        title="Cancel this order?"
        description={
          o.status === "RESERVED"
            ? "Your items will be released. Nothing has been charged."
            : "You'll be refunded to how you paid."
        }
        confirmLabel="Cancel order"
        cancelLabel="Keep order"
        destructive
        loading={cancel.isPending}
        onConfirm={() => cancel.mutate()}
      />
    </>
  );
}
