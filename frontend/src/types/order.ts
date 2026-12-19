export type OrderStatus =
  | "RESERVED"
  | "PAID"
  | "PACKED"
  | "PARTIALLY_FULFILLED"
  | "SHIPPED"
  | "DELIVERED"
  | "RETURNED"
  | "FAILED"
  | "CANCELLED"
  | "REFUNDED"
  | "UNDER_REVIEW";

export type FulfillmentMethod = "DELIVERY" | "PICKUP";

export type DeliveryWindow = "MORNING" | "AFTERNOON" | "EVENING";

export type DeliverySlotStatus = "REQUESTED" | "CONFIRMED" | "UNAVAILABLE";

export const DELIVERY_WINDOWS: Record<DeliveryWindow, string> = {
  MORNING: "Morning (8am–12pm)",
  AFTERNOON: "Afternoon (12pm–5pm)",
  EVENING: "Evening (5pm–9pm)",
};

export type FulfillmentStatus =
  | "PENDING"
  | "BACKORDERED"
  | "PREORDERED"
  | "PACKED"
  | "PICKUP_READY"
  | "SHIPPED"
  | "DELIVERED"
  | "RETURNED"
  | "CANCELLED";

export interface TrackingEvent {
  status: string | null;
  message: string | null;
  location: string | null;
  occurredAt: string | null;
}

export interface NearbyPickupLocation {
  id: string;
  name: string;
  code: string;
  address: string | null;
  city: string | null;
  country: string | null;
  distanceKm: number;
  pickupReadyHours: number | null;
  type: "STORE" | "HYBRID";
}

export interface OrderItemSummary {
  id: string;
  productId: string | null;
  productName: string;
  variantId: string | null;
  variantTitle: string | null;
  variantSku: string | null;
  quantity: number;
  unitPrice: number;
  discountAmount: number;
  fulfillmentStatus: FulfillmentStatus;
  fulfillmentMethod: FulfillmentMethod;
  fulfillmentLocationName: string | null;
  bundleName: string | null;
}

export interface ShippingAddress {
  recipientName: string | null;
  street: string | null;
  street2: string | null;
  city: string | null;
  state: string | null;
  postalCode: string | null;
  country: string | null;
  phoneNumber: string | null;
}

export interface Order {
  id: string;
  userId: string;
  items: OrderItemSummary[];
  totalAmount: number;
  currency: string;
  status: OrderStatus;
  fulfillmentMethod: FulfillmentMethod;
  trackingNumber: string | null;
  carrier: string | null;
  shippedAt: string | null;
  deliveredAt: string | null;
  returnedAt: string | null;
  fulfillmentNote: string | null;
  shipRecipientName: string | null;
  shipStreet: string | null;
  shipStreet2: string | null;
  shipCity: string | null;
  shipState: string | null;
  shipPostalCode: string | null;
  shipCountry: string | null;
  shipPhoneNumber: string | null;
  pickupLocationName: string | null;
  pickupReadyAt: string | null;
  preferredDeliveryDate: string | null;
  preferredDeliveryWindow: DeliveryWindow | null;
  deliverySlotStatus: DeliverySlotStatus | null;
  couponCode: string | null;
  couponDiscountAmount: number;
  refundedAmountCents: number;
  assignedDriverId: string | null;
  // Shipping rate selection (Feature 13)
  shippingRateId: string | null;
  shippingCarrier: string | null;
  shippingServiceCode: string | null;
  shippingServiceName: string | null;
  shippingRateCurrency: string | null;
  shippingEstimatedDays: number | null;
  shippingCostCents: number;
  shippingRateQuotedAt: string | null;
  /** Stripe PaymentIntent for this order (null once captured or when not card-paid). */
  paymentIntentId?: string | null;
  /** Client secret for completing payment with Stripe Elements while RESERVED. */
  paymentClientSecret?: string | null;
  createdAt: string;
  updatedAt: string;
}

/** `POST /guest/orders`: the order, and the token that gives access to it. Shown once. */
export interface GuestOrder {
  order: Order;
  accessToken: string;
}

/** `GET /orders/{id}/payment-status`. Decided by the server, never by the URL. */
export type PaymentStatus =
  | "PENDING"
  | "PROCESSING"
  | "SUCCEEDED"
  | "FAILED_RETRYABLE"
  | "EXPIRED"
  | "FAILED"
  | "CANCELLED"
  /** Closed, with money still on its way back to the buyer. */
  | "REFUND_PENDING"
  | "REFUNDED"
  | "UNDER_REVIEW";

export interface PaymentStatusInfo {
  orderId: string;
  status: PaymentStatus;
  orderStatus: OrderStatus;
  totalAmount: number;
  currency: string;
  /** Until when the items are held for payment; null once settled. */
  holdExpiresAt: string | null;
  receipt: "NONE" | "PENDING" | "SENT";
}

/** `CreateOrderRequest` (POST /orders). Address fields are required for DELIVERY. */
export interface CreateOrderItem {
  productId?: string;
  variantId?: string | null;
  bundleId?: string;
  kitId?: string;
  kitSelections?: {
    slotId: string;
    productId: string;
    variantId: string | null;
    quantity: number;
  }[];
  quantity: number;
}

export interface CreateOrderRequest {
  items: CreateOrderItem[];
  currency: string;
  /** Total the shopper agreed to; the order is refused if it would cost anything else. */
  expectedTotalCents: number;
  /** Both required when something has to be delivered. */
  shippingQuoteId?: string;
  shippingRateId?: string;
  loyaltyPointsToRedeem?: number;
  /** Pay with as much store credit as possible. */
  useStoreCredit?: boolean;
  couponCode?: string;
  fulfillmentMethod: FulfillmentMethod;
  pickupLocationId?: string;
  /** Single-use step-up token from the risk verification email. */
  riskVerificationToken?: string;
  shipRecipientName?: string;
  shipStreet?: string;
  shipStreet2?: string;
  shipCity?: string;
  shipState?: string;
  shipPostalCode?: string;
  shipCountry?: string;
  shipPhoneNumber?: string;
}

export interface ShippingRate {
  rateId: string;
  carrier: string;
  serviceName: string;
  serviceCode: string;
  estimatedDays: number | null;
  totalCents: number;
  currency: string;
}

export interface CompanyOrder {
  orderId: string;
  buyerUserId: string;
  orderStatus: OrderStatus;
  currency: string;
  companyItemsTotal: number;
  items: OrderItemSummary[];
  fulfillmentMethod: FulfillmentMethod;
  trackingNumber: string | null;
  carrier: string | null;
  shippedAt: string | null;
  deliveredAt: string | null;
  pickupLocationId: string | null;
  pickupLocationName: string | null;
  pickupReadyAt: string | null;
  preferredDeliveryDate: string | null;
  preferredDeliveryWindow: DeliveryWindow | null;
  deliverySlotStatus: DeliverySlotStatus | null;
  shipRecipientName: string | null;
  shipStreet: string | null;
  shipStreet2: string | null;
  shipCity: string | null;
  shipState: string | null;
  shipPostalCode: string | null;
  shipCountry: string | null;
  assignedDriverId: string | null;
  createdAt: string;
}

export interface PagedOrders {
  content: Order[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface PagedCompanyOrders {
  content: CompanyOrder[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface OrderStatusHistoryEntry {
  id: string;
  eventType: string;
  status: string | null;
  occurredAt: string;
  actorId: string | null;
  note: string | null;
}

export interface DriverLocation {
  driverId: string;
  lat: number;
  lng: number;
  timestamp: string;
}

export interface SseStatusUpdateEvent {
  eventId: string;
  orderId: string;
  driverId: string | null;
  status: string;
  trackingNumber: string | null;
  carrier: string | null;
  driverLat: number | null;
  driverLng: number | null;
  note: string | null;
  occurredAt: string;
  eventType: string;
}
