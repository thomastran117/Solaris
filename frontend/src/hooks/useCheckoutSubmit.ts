"use client";

import { useCallback, useRef, useState } from "react";
import { guestOrdersApi } from "../api/guestOrders";
import { ordersApi } from "../api/orders";
import { saveGuestOrderToken } from "../lib/guestOrderToken";
import type { CreateOrderRequest, Order } from "../types/order";
import {
  apiErrorCode,
  apiErrorDetails,
  apiErrorMessage,
  apiErrorStatus,
  isNetworkError,
} from "../lib/apiError";

export type SubmitOutcome =
  | { kind: "created"; order: Order }
  /** HTTP 428: the risk engine emailed a confirmation link (step-up). */
  | { kind: "stepUp" }
  | {
      kind: "error";
      message: string;
      /** Backend error code, e.g. QUOTE_CHANGED. */
      code?: string;
      /** QUOTE_CHANGED: what the order would cost now. */
      totalCents?: number;
    };

/** Ordering without an account: who to contact, and a fresh captcha for every attempt. */
export interface GuestSubmit {
  contactEmail: string;
  captcha: () => Promise<string>;
}

const KEY_PREFIX = "shopwave.checkoutKey:";
/** 409s that mean "nothing was ordered", unlike the one for a request still in flight. */
const REFUSALS = new Set(["QUOTE_CHANGED", "SHIPPING_RATE_EXPIRED"]);
const DEFAULT_RETRY_DELAYS_MS = [1_000, 3_000];

/** Small, stable string hash (djb2) for keying the idempotency key per cart. */
export function checkoutFingerprint(
  request: CreateOrderRequest,
  contactEmail?: string
): string {
  // These change between attempts but not the order itself.
  const {
    riskVerificationToken: _token,
    shippingQuoteId: _quote,
    ...order
  } = request;
  // A guest order is also bound to its email: the same key with another address is a conflict.
  const text = JSON.stringify(
    contactEmail === undefined
      ? order
      : { order, contactEmail: contactEmail.trim().toLowerCase() }
  );
  let hash = 5381;
  for (let i = 0; i < text.length; i++) {
    hash = ((hash << 5) + hash + text.charCodeAt(i)) | 0;
  }
  return (hash >>> 0).toString(36);
}

function readKey(storageKey: string): string | null {
  try {
    return window.sessionStorage.getItem(storageKey);
  } catch {
    return null;
  }
}

function writeKey(storageKey: string, key: string | null): void {
  try {
    if (key) window.sessionStorage.setItem(storageKey, key);
    else window.sessionStorage.removeItem(storageKey);
  } catch {
    // Without storage the key still lives in memory for this page view.
  }
}

const sleep = (ms: number) =>
  new Promise<void>((resolve) => setTimeout(resolve, ms));

/**
 * Places an order with an `Idempotency-Key`. Repeating a key with the same body
 * returns the order it created; with a different body the backend answers 409.
 *
 * - The key is reused only when the outcome is unknown (no response, or 409
 *   "in flight" after a lost response), so a retry can never create a second
 *   order.
 * - After any definite answer (success, 4xx, 5xx, 428) the key is rotated, so
 *   the next attempt places a new order.
 * - It is mirrored to sessionStorage per cart, so reloading mid-request and
 *   resubmitting the same cart reuses it, still treated as unresolved.
 * - Concurrent submits are ignored.
 * - Guests get a fresh captcha on every attempt, since a captcha works once. The
 *   backend answers a repeated key before checking it, so a retry after a lost
 *   response still returns the order and its access token.
 */
export function useCheckoutSubmit({
  retryDelaysMs = DEFAULT_RETRY_DELAYS_MS,
}: { retryDelaysMs?: number[] } = {}) {
  const inFlight = useRef(false);
  const [pending, setPending] = useState(false);

  const submit = useCallback(
    async (
      request: CreateOrderRequest,
      /** Awaited first, while further submits are already ignored. */
      before?: () => Promise<void>,
      guest?: GuestSubmit
    ): Promise<SubmitOutcome | null> => {
      if (inFlight.current) return null;
      inFlight.current = true;
      setPending(true);

      const storageKey =
        KEY_PREFIX + checkoutFingerprint(request, guest?.contactEmail);
      const persisted = readKey(storageKey);
      const key = persisted ?? crypto.randomUUID();
      writeKey(storageKey, key);
      const rotate = () => writeKey(storageKey, null);
      // Every definite answer rotates the key, so a key that survived in
      // storage belongs to an attempt whose outcome we never learned (lost
      // response, or a reload mid-request). Its 409 means that attempt is still
      // in flight, not a conflict, so the key must be kept.
      let outcomeUnknown = persisted !== null;

      try {
        await before?.();
        for (let attempt = 0; ; attempt++) {
          let captcha: string | undefined;
          try {
            captcha = guest ? await guest.captcha() : undefined;
          } catch {
            // Nothing was sent, so the key's earlier attempt (if any) is still unresolved.
            if (!outcomeUnknown) rotate();
            return {
              kind: "error",
              message:
                "We couldn't verify you're not a robot. Check your connection and try again.",
            };
          }
          try {
            if (guest) {
              const res = await guestOrdersApi.create(
                {
                  contactEmail: guest.contactEmail.trim(),
                  captcha: captcha ?? "",
                  order: request,
                },
                key
              );
              rotate();
              saveGuestOrderToken(res.data.order.id, res.data.accessToken);
              return { kind: "created", order: res.data.order };
            }
            const res = await ordersApi.create(request, key);
            rotate();
            return { kind: "created", order: res.data };
          } catch (error) {
            const status = apiErrorStatus(error);
            const code = apiErrorCode(error);
            const canRetry = attempt < retryDelaysMs.length;

            if (isNetworkError(error)) {
              outcomeUnknown = true;
              if (canRetry) {
                await sleep(retryDelaysMs[attempt]);
                continue;
              }
              return {
                kind: "error",
                message:
                  "We couldn't confirm your order because the connection dropped. Try again: you won't be charged twice.",
              };
            }

            if (outcomeUnknown && code === "CAPTCHA_REJECTED") {
              // The earlier attempt with this key may still be running; keep the key for the retry.
              return {
                kind: "error",
                message:
                  "We couldn't verify you're not a robot. Try again: you won't be charged twice.",
              };
            }

            if (status === 409 && outcomeUnknown && !REFUSALS.has(code ?? "")) {
              // Our earlier attempt reached the server and is still processing.
              if (canRetry) {
                await sleep(retryDelaysMs[attempt]);
                continue;
              }
              return {
                kind: "error",
                message:
                  "Your order is still being processed. Check your orders in a minute before trying again.",
              };
            }

            rotate();
            if (status === 428) return { kind: "stepUp" };
            const totalCents = apiErrorDetails(error)?.totalCents;
            return {
              kind: "error",
              message: apiErrorMessage(
                error,
                "We couldn't place your order. Please try again."
              ),
              code: code ?? undefined,
              totalCents:
                typeof totalCents === "number" ? totalCents : undefined,
            };
          }
        }
      } finally {
        inFlight.current = false;
        setPending(false);
      }
    },
    [retryDelaysMs]
  );

  return { submit, pending };
}
