import type { CreateOrderItem } from "./order";

export type CartKitSelections = NonNullable<CreateOrderItem["kitSelections"]>;

/** `CartItemRequest`: the line is identified by its contents, and `quantity` is absolute. */
export interface CartItemInput {
  productId?: string;
  variantId?: string | null;
  kitId?: string;
  kitSelections?: CartKitSelections;
  quantity: number;
  /** Price the buyer accepted. Only used to tell them when it changed. */
  unitPrice: number;
}

export interface CartItem {
  id: string;
  productId: string | null;
  variantId: string | null;
  kitId: string | null;
  kitSelections: CartKitSelections | null;
  quantity: number;
  unitPrice: number;
  currency: string;
  companyId: string;
  name: string;
  /** Variant title, or the chosen kit components. */
  detail: string | null;
  thumbnailUrl: string | null;
}

export interface Cart {
  items: CartItem[];
  /** Merge only: lines that can no longer be bought or did not fit. */
  skippedItems: number;
}
