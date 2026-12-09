import { roundPrice, toOrderItem } from "./cart";
import { formatMoney } from "./format";
import type { CartLine } from "../stores/cartSlice";
import type { CustomerAddress } from "../types/address";
import type { CreateOrderRequest } from "../types/order";
import type {
  LineAvailability,
  PricingQuote,
  PricingQuoteItem,
} from "../types/pricing";
import { NEW_ADDRESS, type CheckoutValues } from "../schemas/checkout";

/** Every cart line, with the price the shopper last accepted so the quote can report a change. */
export function toQuoteItems(lines: CartLine[]): PricingQuoteItem[] {
  return lines.map((line) => ({
    ...toOrderItem(line),
    expectedUnitPrice: roundPrice(line.price),
  }));
}

/**
 * What the latest quote has to say about each cart line, keyed by `lineId`: it can't be ordered as
 * it is, or its price changed. Lines without an issue are left out.
 */
export function lineIssues(
  lines: CartLine[],
  quote: PricingQuote | undefined
): Map<string, LineAvailability> {
  const out = new Map<string, LineAvailability>();
  for (const a of quote?.availability ?? []) {
    const line = lines[a.index];
    if (line && (!a.available || a.priceChanged)) out.set(line.lineId, a);
  }
  return out;
}

/**
 * {@link lineIssues} for a quote query, ignoring placeholder data. While the quote for an
 * edited cart loads, the query keeps the previous response, whose indexes refer to the old lines;
 * mapping them onto the new cart could flag (and block) an item the shopper didn't touch.
 */
export function currentLineIssues(
  lines: CartLine[],
  quote: { data?: PricingQuote; isPlaceholderData: boolean }
): Map<string, LineAvailability> {
  return lineIssues(lines, quote.isPlaceholderData ? undefined : quote.data);
}

/** A lower price needs no approval; a higher one does, and so does anything not orderable. */
export function isBlocking(line: CartLine, issue: LineAvailability): boolean {
  return !issue.available || (issue.unitPrice ?? 0) > line.price;
}

/** Lines that must be changed, accepted or removed before checkout. */
export function blockedLines(
  lines: CartLine[],
  issues: Map<string, LineAvailability>
): CartLine[] {
  return lines.filter((line) => {
    const issue = issues.get(line.lineId);
    return issue && isBlocking(line, issue);
  });
}

/** Shopper-facing explanation of an issue. */
export function issueMessage(line: CartLine, a: LineAvailability): string {
  switch (a.reason) {
    case "INSUFFICIENT_STOCK":
      return `Only ${a.availableQuantity ?? 0} left — lower the quantity.`;
    case "OUT_OF_STOCK":
      return "Out of stock — remove it to continue.";
    case "VARIANT_REQUIRED":
      return "Choose a variant for this item.";
    case "CURRENCY_MISMATCH":
      return "Sold in another currency — remove it to continue.";
    case "NOT_PURCHASABLE":
      return "No longer available — remove it to continue.";
    default: {
      const now = a.unitPrice ?? line.price;
      const was = formatMoney(line.price, line.currency);
      return `Price ${now > line.price ? "went up" : "dropped"} from ${was} to ${formatMoney(now, line.currency)}.`;
    }
  }
}

/** Builds POST /orders from the cart lines for one currency and the form. */
export function buildOrderRequest({
  lines,
  currency,
  values,
  addresses,
  riskVerificationToken,
}: {
  lines: CartLine[];
  currency: string;
  values: CheckoutValues;
  addresses: CustomerAddress[];
  riskVerificationToken?: string | null;
}): CreateOrderRequest {
  const request: CreateOrderRequest = {
    items: lines.map(toOrderItem),
    currency,
    fulfillmentMethod: values.fulfillmentMethod,
  };
  const coupon = values.couponCode.trim();
  if (coupon) request.couponCode = coupon;
  if (riskVerificationToken)
    request.riskVerificationToken = riskVerificationToken;

  if (values.fulfillmentMethod === "PICKUP") {
    request.pickupLocationId = values.pickupLocationId;
    return request;
  }

  const saved =
    values.addressId && values.addressId !== NEW_ADDRESS
      ? addresses.find((a) => a.id === values.addressId)
      : undefined;
  const a = saved
    ? {
        recipientName: saved.recipientName,
        street: saved.street,
        street2: saved.street2 ?? "",
        city: saved.city,
        state: saved.state,
        postalCode: saved.postalCode,
        country: saved.country,
        phoneNumber: saved.phoneNumber ?? "",
      }
    : values.address;

  request.shipRecipientName = a.recipientName.trim();
  request.shipStreet = a.street.trim();
  if (a.street2.trim()) request.shipStreet2 = a.street2.trim();
  request.shipCity = a.city.trim();
  request.shipState = a.state.trim();
  request.shipPostalCode = a.postalCode.trim();
  request.shipCountry = a.country.trim().toUpperCase();
  if (a.phoneNumber.trim()) request.shipPhoneNumber = a.phoneNumber.trim();
  return request;
}

/** Pickup is only offered when every line comes from the same store. */
export function singleCompanyId(lines: CartLine[]): string | null {
  const ids = new Set(lines.map((l) => l.companyId));
  return ids.size === 1 ? [...ids][0] : null;
}
