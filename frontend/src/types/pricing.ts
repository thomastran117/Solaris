import type { CreateOrderItem } from "./order";

/** POST /pricing/quote: server-authoritative pricing preview for product, bundle and kit lines. */
export interface PricingQuoteItem {
  productId?: string;
  variantId?: string | null;
  bundleId?: string;
  kitId?: string;
  kitSelections?: CreateOrderItem["kitSelections"];
  quantity: number;
  /** Price the buyer last saw. Only used to report a change. */
  expectedUnitPrice?: number;
}

export interface PricingQuoteRequest {
  items: PricingQuoteItem[];
  couponCode?: string;
  currency?: string;
  shippingAmount?: number;
  /** Limited by the server to what fits this cart. */
  loyaltyPointsToRedeem?: number;
  useStoreCredit?: boolean;
  /** Pickup: tax is computed for the store instead of the destination. */
  pickupLocationId?: string;
  /** Without a destination the quote returns zero tax (taxSource NONE). */
  destinationCountry?: string;
  destinationState?: string;
  destinationPostalCode?: string;
}

export interface PricingQuoteLine {
  index: number;
  productId: string | null;
  variantId: string | null;
  bundleId: string | null;
  quantity: number;
  unitBasePrice: number;
  savings: number;
  effectiveLineTotal: number;
  appliedRuleIds: string[];
}

export interface AppliedPromotion {
  ruleId: string;
  name: string;
  ruleType: string;
  savings: number;
}

export type TaxSource = "NONE" | string;

export interface PricingQuote {
  lines: PricingQuoteLine[];
  appliedPromotions: AppliedPromotion[];
  subtotal: number;
  promotionSavings: number;
  couponSavings: number;
  appliedCouponCode: string | null;
  shippingAmount: number;
  shippingSavings: number;
  taxableAmount: number;
  taxRate: number;
  taxAmount: number;
  taxSource: TaxSource;
  /** Premium member discount, already taken off `finalTotal`. */
  premiumDiscount?: number;
  /** Null for guests. */
  rewards?: QuoteRewards | null;
  /** Amount to charge, after points and store credit. */
  finalTotal: number;
  currency: string;
  warnings: string[];
  /** One entry per quoted item, in request order. Advisory; order creation re-checks. */
  availability?: LineAvailability[];
}

/** What a signed-in shopper can take off the cart, and what the quote already takes off. */
export interface QuoteRewards {
  pointsBalance: number;
  usablePoints: number;
  usablePointsValue: number;
  redeemedPoints: number;
  pointsDiscount: number;
  creditBalance: number;
  creditUsable: boolean;
  creditApplied: number;
}

export type UnavailableReason =
  | "NOT_PURCHASABLE"
  | "VARIANT_REQUIRED"
  | "CURRENCY_MISMATCH"
  | "OUT_OF_STOCK"
  | "INSUFFICIENT_STOCK";

export interface LineAvailability {
  /** Index into the quote's `items`, not into the cart. */
  index: number;
  available: boolean;
  availableQuantity: number | null;
  reason: UnavailableReason | null;
  /** Current price before promotions; null when the line can't be bought and isn't in the totals. */
  unitPrice?: number | null;
  /** The price differs from the `expectedUnitPrice` sent with the item. */
  priceChanged?: boolean;
}
