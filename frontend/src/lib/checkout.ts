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
import type { AgreedTotals, ShipTo } from "../types/checkout";
import {
  NEW_ADDRESS,
  shippingAddressSchema,
  type CheckoutValues,
} from "../schemas/checkout";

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
  totals,
  riskVerificationToken,
}: {
  lines: CartLine[];
  currency: string;
  totals: AgreedTotals;
  values: CheckoutValues;
  addresses: CustomerAddress[];
  riskVerificationToken?: string | null;
}): CreateOrderRequest {
  const request: CreateOrderRequest = {
    items: lines.map(toOrderItem),
    currency,
    fulfillmentMethod: values.fulfillmentMethod,
    ...totals,
  };
  const coupon = values.couponCode.trim();
  if (coupon) request.couponCode = coupon;
  if (riskVerificationToken)
    request.riskVerificationToken = riskVerificationToken;

  if (values.fulfillmentMethod === "PICKUP") {
    request.pickupLocationId = values.pickupLocationId;
    return request;
  }

  const address = chosenAddress(values, addresses);
  request.shipRecipientName = address.recipientName.trim();
  if (address.phoneNumber?.trim())
    request.shipPhoneNumber = address.phoneNumber.trim();
  return { ...request, ...toShipTo(address) };
}

type AddressChoice = Pick<CheckoutValues, "addressId" | "address">;

/** The saved address the shopper picked, or the one they typed. */
export function chosenAddress(
  { addressId, address }: AddressChoice,
  addresses: CustomerAddress[]
) {
  return (
    (addressId !== NEW_ADDRESS && addresses.find((a) => a.id === addressId)) ||
    address
  );
}

function toShipTo(a: ReturnType<typeof chosenAddress>): ShipTo {
  return {
    shipStreet: a.street.trim(),
    ...(a.street2?.trim() ? { shipStreet2: a.street2.trim() } : {}),
    shipCity: a.city.trim(),
    shipState: a.state.trim(),
    shipPostalCode: a.postalCode.trim(),
    shipCountry: a.country.trim().toUpperCase(),
  };
}

/** Where to ship, or null while the address is incomplete. */
export function completeShipTo(
  choice: AddressChoice,
  addresses: CustomerAddress[]
): ShipTo | null {
  const address = chosenAddress(choice, addresses);
  const complete =
    address !== choice.address ||
    shippingAddressSchema.safeParse(address).success;
  return complete ? toShipTo(address) : null;
}

/** Pickup is only offered when every line comes from the same store. */
export function singleCompanyId(lines: CartLine[]): string | null {
  const ids = new Set(lines.map((l) => l.companyId));
  return ids.size === 1 ? [...ids][0] : null;
}
