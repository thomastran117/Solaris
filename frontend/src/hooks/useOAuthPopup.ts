"use client";

import { useCallback, useEffect, useRef } from "react";
import Environment, { getFrontendUrl } from "../configuration/Environment";
import { authApi } from "../api/auth";

/** Providers with a browser sign-in. Apple stays backend-only (see roadmap). */
export type PopupProvider = "google" | "microsoft";

/** Message the `/auth/{provider}` callback page posts back to the opener. */
export const OAUTH_CALLBACK_MESSAGE = "oauth_callback";

export interface OAuthCallbackMessage {
  type: typeof OAUTH_CALLBACK_MESSAGE;
  provider: PopupProvider;
  state: string;
  token: string;
}

interface ProviderConfig {
  label: string;
  clientId: string;
  authorizeUrl: () => string;
  extraParams: Record<string, string>;
}

const DEFAULT_MICROSOFT_AUTHORITY = "https://login.microsoftonline.com/common";

const PROVIDERS: Record<PopupProvider, ProviderConfig> = {
  google: {
    label: "Google",
    clientId: Environment.google_client,
    authorizeUrl: () => "https://accounts.google.com/o/oauth2/v2/auth",
    extraParams: { prompt: "select_account" },
  },
  microsoft: {
    label: "Microsoft",
    clientId: Environment.ms_client,
    authorizeUrl: () =>
      `${(Environment.msal_authority || DEFAULT_MICROSOFT_AUTHORITY).replace(/\/+$/, "")}/oauth2/v2.0/authorize`,
    // Without response_mode=fragment Microsoft may post the token as a form.
    extraParams: { response_mode: "fragment", prompt: "select_account" },
  },
};

export function isOAuthCallbackMessage(
  data: unknown
): data is OAuthCallbackMessage {
  if (!data || typeof data !== "object") return false;
  const m = data as Partial<OAuthCallbackMessage>;
  return (
    m.type === OAUTH_CALLBACK_MESSAGE &&
    (m.provider === "google" || m.provider === "microsoft") &&
    typeof m.state === "string" &&
    typeof m.token === "string"
  );
}

/**
 * Opens a provider's OAuth popup (implicit `id_token` flow) and hands the ID
 * token to `onIdToken`.
 *
 * - The popup opens synchronously on click (so it isn't blocked), then
 *   navigates to the provider once the backend has issued a single-use
 *   `nonce`. The provider embeds the nonce in the ID token and the backend
 *   rejects tokens without an outstanding one, so a captured token can't be
 *   replayed.
 * - A random `state`, the provider name and the popup's window identity tie
 *   the callback message to this sign-in; any other message is ignored.
 * - Opening a second popup tears down the first, so a double click can't start
 *   two sign-ins.
 */
export function useOAuthPopup(
  provider: PopupProvider,
  onIdToken: (idToken: string) => void,
  onError?: (message: string) => void
): {
  start: () => void;
  available: boolean;
} {
  const config = PROVIDERS[provider];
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
    if (!config.clientId) return;
    teardown();

    const width = 600;
    const height = 700;
    const left = window.screenX + (window.outerWidth - width) / 2;
    const top = window.screenY + (window.outerHeight - height) / 2;
    const popup = window.open(
      "about:blank",
      `${config.label}Login`,
      `width=${width},height=${height},left=${left},top=${top},resizable,scrollbars`
    );
    if (!popup) {
      errorRef.current?.(
        `Your browser blocked the ${config.label} sign-in window. Allow pop-ups and try again.`
      );
      return;
    }
    popupRef.current = popup;
    const state = crypto.randomUUID();

    const listener = (event: MessageEvent) => {
      if (event.origin !== window.location.origin) return;
      if (event.source !== popupRef.current) return;
      if (!isOAuthCallbackMessage(event.data)) return;
      if (event.data.provider !== provider || event.data.state !== state) {
        return;
      }
      teardown();
      callbackRef.current(event.data.token);
    };
    listenerRef.current = listener;
    window.addEventListener("message", listener);

    authApi
      .oauthNonce(provider)
      .then(({ data }) => {
        if (popupRef.current !== popup) return; // superseded or cancelled
        const params = new URLSearchParams({
          client_id: config.clientId,
          redirect_uri: `${getFrontendUrl()}/auth/${provider}`,
          response_type: "id_token",
          scope: "openid email profile",
          nonce: data.nonce,
          state,
          ...config.extraParams,
        });
        popup.location.href = `${config.authorizeUrl()}?${params}`;
      })
      .catch(() => {
        if (popupRef.current !== popup) return;
        teardown();
        errorRef.current?.(
          `We couldn't start ${config.label} sign-in. Please try again.`
        );
      });
  }, [config, provider, teardown]);

  return { start, available: !!config.clientId };
}
