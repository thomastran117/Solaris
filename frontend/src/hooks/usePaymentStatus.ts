import { useQuery } from "@tanstack/react-query";
import { guestOrdersApi } from "../api/guestOrders";
import { ordersApi } from "../api/orders";
import type { PaymentStatusInfo } from "../types/order";

export const paymentStatusKey = (orderId: string) =>
  ["payment-status", orderId] as const;

/** Fast right after paying, slower while waiting for the buyer, off once the outcome is final. */
export function paymentStatusPollInterval(
  info: PaymentStatusInfo | undefined,
  justPaid: boolean
): number | false {
  if (!info) return false;
  switch (info.status) {
    case "PROCESSING":
      return 2_500;
    case "PENDING":
      return justPaid ? 2_500 : 15_000;
    case "FAILED_RETRYABLE":
      return 15_000;
    case "SUCCEEDED":
      return info.receipt === "PENDING" ? 5_000 : false;
    case "UNDER_REVIEW":
      return 30_000;
    case "REFUND_PENDING":
      return 60_000;
    default:
      return false;
  }
}

/**
 * What happened to an order's payment, as the backend knows it. Signed-in buyers pass no token;
 * guests pass the order's access token.
 */
export function usePaymentStatus(
  orderId: string | undefined,
  {
    guestToken = null,
    justPaid = false,
    enabled = true,
  }: { guestToken?: string | null; justPaid?: boolean; enabled?: boolean } = {}
) {
  return useQuery({
    queryKey: paymentStatusKey(orderId ?? ""),
    queryFn: () =>
      (guestToken
        ? guestOrdersApi.paymentStatus(orderId!, guestToken)
        : ordersApi.paymentStatus(orderId!)
      ).then((r) => r.data),
    enabled: enabled && !!orderId,
    refetchInterval: (query) =>
      paymentStatusPollInterval(query.state.data, justPaid),
  });
}
