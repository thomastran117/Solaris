"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { XCircle } from "lucide-react";
import { AuthCard } from "../components/auth/AuthShell";
import { Button } from "../components/ui/Button";
import { Spinner } from "../components/ui/Spinner";
import {
  OAUTH_CALLBACK_MESSAGE,
  type OAuthCallbackMessage,
  type PopupProvider,
} from "../hooks/useOAuthPopup";

const LABELS: Record<PopupProvider, string> = {
  google: "Google",
  microsoft: "Microsoft",
};

/**
 * OAuth popup redirect target (`/auth/google`, `/auth/microsoft`). Reads
 * `id_token` and `state` from the URL fragment (which never reaches the
 * server), scrubs the fragment from the address bar and history, posts both to
 * the opener window, and closes. The opener only accepts the message from the
 * popup it opened, for the same provider and state. Opened directly (no
 * opener), the token is discarded.
 */
export default function AuthCallback({
  provider,
}: {
  provider: PopupProvider;
}) {
  const label = LABELS[provider];
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    try {
      const hash = new URLSearchParams(window.location.hash.substring(1));
      // Never leave a bearer token in the URL, even if this window stays open.
      window.history.replaceState(
        null,
        "",
        window.location.pathname + window.location.search
      );
      const idToken = hash.get("id_token");
      const state = hash.get("state");
      if (hash.get("error")) {
        // e.g. access_denied when the user cancels at the provider.
        setError(
          `${label} sign-in was cancelled or refused. Please try again.`
        );
      } else if (idToken && state && window.opener) {
        const message: OAuthCallbackMessage = {
          type: OAUTH_CALLBACK_MESSAGE,
          provider,
          token: idToken,
          state,
        };
        window.opener.postMessage(message, window.location.origin);
        window.close();
      } else {
        setError(
          `We didn't receive a sign-in token from ${label}. Please try again.`
        );
      }
    } catch {
      setError("Something went wrong. Please try again.");
    }
  }, [label, provider]);

  if (error) {
    return (
      <AuthCard title={`${label} sign-in failed`} description={error}>
        <div className="flex flex-col items-center gap-6 py-2">
          <XCircle className="size-10 text-danger" aria-hidden />
          <Button asChild className="w-full">
            <Link href="/login">Back to sign in</Link>
          </Button>
        </div>
      </AuthCard>
    );
  }

  return (
    <AuthCard
      title="Finishing sign-in…"
      description={`Completing your ${label} sign-in. This window closes on its own.`}
    >
      <div
        className="flex justify-center py-6"
        role="status"
        aria-label="Signing in"
      >
        <Spinner className="size-6 text-muted-foreground" />
      </div>
    </AuthCard>
  );
}
