import api from "../api";
import type {
  CreateOrderRequest,
  GuestOrder,
  Order,
  PaymentStatusInfo,
} from "../types/order";

/** Guests prove which order is theirs with its access token, never with an email address. */
const withToken = (token: string) => ({ headers: { "X-Order-Token": token } });

/** Orders without an account (`/guest/orders`). */
export const guestOrdersApi = {
  create: (
    body: { contactEmail: string; captcha: string; order: CreateOrderRequest },
    idempotencyKey: string
  ) =>
    api.post<GuestOrder>("/guest/orders", body, {
      headers: { "Idempotency-Key": idempotencyKey },
    }),

  get: (orderId: string, token: string) =>
    api.get<Order>(`/guest/orders/${orderId}`, withToken(token)),

  paymentStatus: (orderId: string, token: string) =>
    api.get<PaymentStatusInfo>(
      `/guest/orders/${orderId}/payment-status`,
      withToken(token)
    ),

  cancel: (orderId: string, token: string) =>
    api.post<Order>(`/guest/orders/${orderId}/cancel`, null, withToken(token)),

  /** Always answers 202; a link is emailed only to the order's own address. */
  resendLink: (body: {
    orderId: string;
    contactEmail: string;
    captcha: string;
  }) => api.post<void>("/guest/orders/resend-link", body),
};
