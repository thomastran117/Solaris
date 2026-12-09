"use client";

import {
  queryOptions,
  useMutation,
  useQuery,
  useQueryClient,
} from "@tanstack/react-query";
import type { UnknownAction } from "@reduxjs/toolkit";
import { cartApi, cartKeys, MAX_CART_LINES } from "../api/cart";
import { toast } from "../components/ui/toast";
import { apiErrorMessage } from "../lib/apiError";
import { toCartItemInput, toCartLine } from "../lib/cart";
import type { AppStore } from "../stores";
import cartReducer, {
  acceptPrice,
  addLine,
  cartLineId,
  clearCart,
  removeLine,
  removeLines,
  setQuantity,
  type CartLine,
  type NewLine,
} from "../stores/cartSlice";
import { useAppDispatch, useAppSelector, useAppStore } from "../stores/hooks";
import type { Cart } from "../types/cart";

/** The guest reducer also computes the account cart's optimistic state. */
const applyTo = (lines: CartLine[], action: UnknownAction) =>
  cartReducer({ lines, hydrated: true }, action).lines;

/**
 * Loads the account cart. Items added before signing in are merged into it first and then leave
 * this device. If the merge fails they stay, and the next load tries again: repeating it is safe.
 */
async function loadAccountCart(store: AppStore): Promise<CartLine[]> {
  const guestLines = store.getState().cart.lines;
  if (guestLines.length === 0) {
    return (await cartApi.get()).data.items.map(toCartLine);
  }
  const { data } = await cartApi.merge(
    guestLines.slice(0, MAX_CART_LINES).map(toCartItemInput)
  );
  store.dispatch(removeLines(guestLines.map((l) => l.lineId)));
  const skipped =
    data.skippedItems + Math.max(0, guestLines.length - MAX_CART_LINES);
  if (skipped > 0) {
    toast.info(
      skipped === 1
        ? "An item couldn't be moved to your account's cart"
        : `${skipped} items couldn't be moved to your account's cart`,
      { description: "No longer sold, or your cart is full." }
    );
  }
  return data.items.map(toCartLine);
}

interface Change {
  action: UnknownAction;
  send: () => Promise<{ data: Cart }>;
}

/**
 * The shopper's cart: the server cart when signed in, or the one kept on this device for guests.
 * Account changes show at once and are sent one at a time, so fast clicks can't arrive out of order.
 */
export function useCart() {
  const store = useAppStore();
  const dispatch = useAppDispatch();
  const queryClient = useQueryClient();
  const signedIn = useAppSelector((s) => !!s.auth.accessToken);
  const userId = useAppSelector((s) => s.auth.userId);
  const sessionRestored = useAppSelector((s) => s.auth.sessionRestored);
  const guest = useAppSelector((s) => s.cart);

  const account = queryOptions({
    queryKey: cartKeys.account(userId),
    queryFn: () => loadAccountCart(store),
    // Every cart line uses this hook; mounting one must not refetch the cart.
    staleTime: 30_000,
  });
  const query = useQuery({ ...account, enabled: signedIn && guest.hydrated });

  const { mutate } = useMutation({
    mutationKey: cartKeys.all,
    scope: { id: "cart" },
    mutationFn: (change: Change) => change.send(),
    onMutate: async ({ action }) => {
      await queryClient.cancelQueries({ queryKey: account.queryKey });
      queryClient.setQueryData(
        account.queryKey,
        (lines) => lines && applyTo(lines, action)
      );
      return { queryKey: account.queryKey };
    },
    onSuccess: ({ data }, _change, { queryKey }) => {
      const saved = data.items.map(toCartLine);
      const last = queryClient.isMutating({ mutationKey: cartKeys.all }) === 1;
      queryClient.setQueryData(queryKey, (lines) => {
        // Signed out meanwhile: don't bring the cart back.
        if (!lines) return undefined;
        if (last) return saved;
        // Later changes are still on their way; only take over the ids of new lines.
        return lines.map((line) => ({
          ...line,
          itemId:
            line.itemId ?? saved.find((s) => s.lineId === line.lineId)?.itemId,
        }));
      });
    },
    onError: (error, _change, context) => {
      toast.error("Your cart wasn't updated", {
        description: apiErrorMessage(error, "Please try again."),
      });
      if (context) {
        void queryClient.invalidateQueries({ queryKey: context.queryKey });
      }
    },
  });

  /**
   * Applies a change to one line and saves that line. What to save is read when it is this change's
   * turn, so two quick additions add up even if both started from the same cart.
   */
  function put(lineId: string, action: UnknownAction) {
    mutate({
      action,
      send: () => {
        const line = queryClient
          .getQueryData(account.queryKey)
          ?.find((l) => l.lineId === lineId);
        // Removed again by a later change: nothing to save.
        return line ? cartApi.putItem(toCartItemInput(line)) : cartApi.get();
      },
    });
  }

  const lines = signedIn ? (query.data ?? []) : guest.lines;

  return {
    lines,
    count: lines.reduce((n, l) => n + l.quantity, 0),
    /** False until it is known whose cart this is and what is in it. */
    ready:
      sessionRestored && (signedIn ? query.data !== undefined : guest.hydrated),
    failed: signedIn && query.isError && query.data === undefined,
    retry: () => void query.refetch(),

    add: (line: NewLine) => {
      const action = addLine(line);
      if (!signedIn) {
        dispatch(action);
        return;
      }
      // The new quantity depends on what is already there, so wait for the cart if needed.
      queryClient.ensureQueryData(account).then(
        () => put(cartLineId(line), action),
        (error: unknown) =>
          toast.error("We couldn't add this to your cart", {
            description: apiErrorMessage(error, "Please try again."),
          })
      );
    },
    setQuantity: ({ lineId }: CartLine, quantity: number) => {
      const action = setQuantity({ lineId, quantity });
      if (signedIn) put(lineId, action);
      else dispatch(action);
    },
    /** The shopper has seen the new price; stop pointing it out. */
    acceptPrice: ({ lineId }: CartLine, price: number) => {
      const action = acceptPrice({ lineId, price });
      if (signedIn) put(lineId, action);
      else dispatch(action);
    },
    /** A line that is still being saved has no id yet and can't be removed. */
    canRemove: (line: CartLine) => !signedIn || !!line.itemId,
    remove: ({ lineId, itemId }: CartLine) => {
      const action = removeLine(lineId);
      if (!signedIn) dispatch(action);
      else if (itemId) {
        mutate({ action, send: () => cartApi.removeItem(itemId) });
      }
    },
    clear: () => {
      if (signedIn) mutate({ action: clearCart(), send: cartApi.clear });
      else dispatch(clearCart());
    },
    /**
     * Resolves once every change has reached the server. Wait for it before ordering: a late change
     * would put an ordered item back in the cart.
     */
    settled: () =>
      new Promise<void>((resolve) => {
        const cache = queryClient.getMutationCache();
        const done = () =>
          queryClient.isMutating({ mutationKey: cartKeys.all }) === 0;
        if (done()) {
          resolve();
          return;
        }
        const unsubscribe = cache.subscribe(() => {
          if (!done()) return;
          unsubscribe();
          resolve();
        });
      }),
    /** Drops lines that were just ordered. The server has already removed them from its cart. */
    forget: (ordered: CartLine[]) => {
      const action = removeLines(ordered.map((l) => l.lineId));
      if (!signedIn) {
        dispatch(action);
        return;
      }
      queryClient.setQueryData(
        account.queryKey,
        (current) => current && applyTo(current, action)
      );
      void queryClient.invalidateQueries({ queryKey: account.queryKey });
    },
  };
}
