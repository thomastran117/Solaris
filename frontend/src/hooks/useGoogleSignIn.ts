"use client";

import { useCallback, useEffect, useRef } from "react";
import Environment, { getFrontendUrl } from "../configuration/Environment";
import { authApi } from "../api/auth";

/** Message `/auth/google` (AuthCallback) posts back to the opener. */
export const GOOGLE_OAUTH_MESSAGE = "google_oauth_token";

/**
 * Opens Google's OAuth popup (implicit `id_token` flow) and hands the ID token
 * to `onIdToken`.
 *
 * - The popup opens synchronously on click (so it isn't blocked), then
 *   navigates to Google once the backend has issued a single-use `nonce`.
 *   Google embeds the nonce in the ID token and the backend rejects tokens
 *   without an outstanding one, so a captured token can't be replayed.
 * - A random `state` and the popup's window identity tie the callback message
 *   to this sign-in; messages from any other window or with another state are
 *   ignored.
 * - Opening a second popup tears down the first, so a double click can't start
 *   two sign-ins.
 */
export function useGoogleSignIn(
  onIdToken: (idToken: string) => void,
  onError?: (message: string) => void
): {
  start: () => void;
  available: boolean;
} {
  const popupRef = useRef<Window | null>(null);
  const listenerRef = useRef<((e: MessageEvent) => void) | null>(null);
  const callbackRef = useRef(onIdToken);
  const errorRef = useRef(onError);
  useEffect(() => {
    callbackRef.current = onIdToken;
    errorRef.current = onError;
  }, [onIdToken, onError]);

  const teardown = useCallback(() => {
    if (listenerRef.current) {
      window.removeEventListener("message", listenerRef.current);
      listenerRef.current = null;
    }
    popupRef.current?.close();
    popupRef.current = null;
  }, []);

  useEffect(() => teardown, [teardown]);

  const start = useCallback(() => {
    const clientId = Environment.google_client;
    if (!clientId) return;
    teardown();

    const width = 600;
    const height = 700;
    const left = window.screenX + (window.outerWidth - width) / 2;
    const top = window.screenY + (window.outerHeight - height) / 2;
    const popup = window.open(
      "about:blank",
      "GoogleLogin",
      `width=${width},height=${height},left=${left},top=${top},resizable,scrollbars`
    );
    if (!popup) {
      errorRef.current?.(
        "Your browser blocked the Google sign-in window. Allow pop-ups and try again."
      );
      return;
    }
    popupRef.current = popup;
    const state = crypto.randomUUID();

    const listener = (event: MessageEvent) => {
      if (event.origin !== window.location.origin) return;
      if (event.source !== popupRef.current) return;
      if (event.data?.type !== GOOGLE_OAUTH_MESSAGE) return;
      if (event.data.state !== state || typeof event.data.token !== "string") {
        return;
      }
      teardown();
      callbackRef.current(event.data.token);
    };
    listenerRef.current = listener;
    window.addEventListener("message", listener);

    authApi
      .oauthNonce("google")
      .then(({ data }) => {
        if (popupRef.current !== popup) return; // superseded or cancelled
        const params = new URLSearchParams({
          client_id: clientId,
          redirect_uri: `${getFrontendUrl()}/auth/google`,
          response_type: "id_token",
          scope: "openid email profile",
          nonce: data.nonce,
          state,
          prompt: "select_account",
        });
        popup.location.href = `https://accounts.google.com/o/oauth2/v2/auth?${params}`;
      })
      .catch(() => {
        if (popupRef.current !== popup) return;
        teardown();
        errorRef.current?.(
          "We couldn't start Google sign-in. Please try again."
        );
      });
  }, [teardown]);

  return { start, available: !!Environment.google_client };
}
