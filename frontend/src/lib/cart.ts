import { cartLineId, type CartLine, type NewLine } from "../stores/cartSlice";
import type { CartItem, CartItemInput } from "../types/cart";
import type { CreateOrderItem } from "../types/order";

/** Kit prices are summed in the browser; the API takes at most two decimals. */
export const roundPrice = (price: number) => Math.round(price * 100) / 100;

export function toOrderItem(line: CartLine): CreateOrderItem {
  return line.kind === "product"
    ? {
        productId: line.productId,
        variantId: line.variantId,
        quantity: line.quantity,
      }
    : {
        kitId: line.kitId,
        kitSelections: line.selections,
        quantity: line.quantity,
      };
}

export function toCartItemInput(line: CartLine): CartItemInput {
  return { ...toOrderItem(line), unitPrice: roundPrice(line.price) };
}

/** An account cart item in the shape the guest cart uses, so both render the same way. */
export function toCartLine(item: CartItem): CartLine {
  const base = {
    name: item.name,
    thumbnailUrl: item.thumbnailUrl,
    price: item.unitPrice,
    currency: item.currency.toUpperCase(),
    quantity: item.quantity,
    companyId: item.companyId,
  };
  const line: NewLine = item.kitId
    ? {
        ...base,
        kind: "kit",
        kitId: item.kitId,
        selections: (item.kitSelections ?? []).map((s) => ({
          slotId: s.slotId,
          productId: s.productId,
          variantId: s.variantId ?? null,
          quantity: s.quantity,
        })),
        summary: item.detail ?? "",
      }
    : {
        ...base,
        kind: "product",
        productId: item.productId ?? "",
        variantId: item.variantId,
        variantLabel: item.detail,
      };
  return { ...line, lineId: cartLineId(line), itemId: item.id };
}
