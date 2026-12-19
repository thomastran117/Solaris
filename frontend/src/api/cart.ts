import api from "../api";
import type { Cart, CartItemInput } from "../types/cart";

export const cartKeys = {
  all: ["cart"] as const,
  /** Per user, so one account's cart is never shown to the next. */
  account: (userId: string | null) => ["cart", userId] as const,
};

/** Most lines the server accepts in one cart. */
export const MAX_CART_LINES = 100;

/** The signed-in buyer's cart (`/cart`). Every call returns the whole cart. */
export const cartApi = {
  get: () => api.get<Cart>("/cart"),
  putItem: (item: CartItemInput) => api.put<Cart>("/cart/items", item),
  removeItem: (itemId: string) => api.delete<Cart>(`/cart/items/${itemId}`),
  clear: () => api.delete<Cart>("/cart"),
  merge: (items: CartItemInput[]) => api.post<Cart>("/cart/merge", { items }),
};
