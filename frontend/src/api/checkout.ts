import api from "../api";
import type {
  CheckoutShipping,
  CheckoutShippingRequest,
  ShipTo,
} from "../types/checkout";
import type { CreateOrderItem } from "../types/order";

export const checkoutKeys = {
  allShipping: ["checkout-shipping"] as const,
  shipping: (
    currency: string,
    items: CreateOrderItem[],
    shipTo: ShipTo | null
  ) => ["checkout-shipping", currency, items, shipTo] as const,
};

export const checkoutApi = {
  shippingRates: (body: CheckoutShippingRequest) =>
    api.post<CheckoutShipping>("/checkout/shipping-rates", body),
};
