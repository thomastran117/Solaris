import type {
  CreateOrderItem,
  CreateOrderRequest,
  ShippingRate,
} from "./order";

/** The part of the delivery address that shipping and tax depend on. */
export interface ShipTo {
  shipStreet: string;
  shipStreet2?: string;
  shipCity: string;
  shipState: string;
  shipPostalCode: string;
  shipCountry: string;
}

/** `POST /checkout/shipping-rates`. */
export interface CheckoutShippingRequest extends ShipTo {
  items: CreateOrderItem[];
  currency: string;
}

export interface CheckoutShipping {
  /** False when nothing in the cart is shipped (gift cards only). */
  shippingRequired: boolean;
  shippingQuoteId: string | null;
  expiresAt: string | null;
  rates: ShippingRate[];
}

/** What the shopper agreed to: the order is refused if it would cost anything else. */
export type AgreedTotals = Pick<
  CreateOrderRequest,
  | "expectedTotalCents"
  | "shippingQuoteId"
  | "shippingRateId"
  | "loyaltyPointsToRedeem"
  | "useStoreCredit"
>;
