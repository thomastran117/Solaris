"use client";

import { useEffect, useSyncExternalStore } from "react";
import {
  GUEST_TOKEN_FRAGMENT,
  readGuestOrderToken,
  subscribeGuestOrderTokens,
  takeGuestOrderToken,
} from "../lib/guestOrderToken";

/**
 * The access token this tab holds for a guest order: `undefined` while rendering on the server,
 * `null` when there is none. With `fromFragment`, a token in the link's `#token=…` is taken out
 * of the address bar and remembered first.
 */
export function useGuestOrderToken(
  orderId: string,
  { fromFragment = false }: { fromFragment?: boolean } = {}
): string | null | undefined {
  useEffect(() => {
    if (fromFragment) takeGuestOrderToken(orderId);
  }, [orderId, fromFragment]);

  const token = useSyncExternalStore(
    subscribeGuestOrderTokens,
    () => readGuestOrderToken(orderId),
    () => undefined
  );
  // Until the effect has run, the fragment may still hold a token we haven't read.
  if (
    fromFragment &&
    token === null &&
    typeof window !== "undefined" &&
    GUEST_TOKEN_FRAGMENT.test(window.location.hash)
  ) {
    return undefined;
  }
  return token;
}
