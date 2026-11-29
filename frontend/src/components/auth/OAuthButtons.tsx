"use client";

import { useState } from "react";
import { authApi, needsDeviceVerification } from "../../api/auth";
import { useCompleteSignIn } from "../../hooks/useCompleteSignIn";
import { useOAuthPopup, type PopupProvider } from "../../hooks/useOAuthPopup";
import { apiErrorMessage } from "../../lib/apiError";
import { Button } from "../ui/Button";
import { AuthDivider, GoogleIcon, MicrosoftIcon } from "./AuthShell";

const LABELS: Record<PopupProvider, string> = {
  google: "Google",
  microsoft: "Microsoft",
};

interface OAuthButtonsProps {
  /** Button wording: "Continue with …" on sign-in, "Sign up with …" on sign-up. */
  mode: "signin" | "signup";
  /** Disables the buttons while the page's own form is submitting. */
  disabled?: boolean;
  /** Reports whether a provider sign-in is in flight, so the page can disable its form. */
  onPendingChange?: (pending: boolean) => void;
  /** Called when a provider sign-in starts; pages clear their alerts here. */
  onStart?: () => void;
  /** The account needs device verification; an email has been sent. */
  onDeviceCheck: () => void;
  /** A user-facing error message to show in the page's form alert. */
  onError: (message: string) => void;
}

/**
 * "Continue with Google / Microsoft" buttons for the sign-in and sign-up pages.
 * Each provider whose client ID is configured gets a button; nothing renders
 * when none is. A successful sign-in goes through `useCompleteSignIn`.
 */
export function OAuthButtons({
  mode,
  disabled,
  onPendingChange,
  onStart,
  onDeviceCheck,
  onError,
}: OAuthButtonsProps) {
  const completeSignIn = useCompleteSignIn();
  const [pending, setPending] = useState<PopupProvider | null>(null);

  const setPendingProvider = (provider: PopupProvider | null) => {
    setPending(provider);
    onPendingChange?.(provider !== null);
  };

  const signIn = (provider: PopupProvider) => async (idToken: string) => {
    setPendingProvider(provider);
    try {
      const res = await authApi[provider](idToken);
      if (needsDeviceVerification(res.data)) {
        onDeviceCheck();
        return;
      }
      await completeSignIn(res.data);
    } catch (error) {
      onError(
        apiErrorMessage(
          error,
          `${LABELS[provider]} sign-in failed. Please try again.`
        )
      );
    } finally {
      setPendingProvider(null);
    }
  };

  const google = useOAuthPopup("google", signIn("google"), onError);
  const microsoft = useOAuthPopup("microsoft", signIn("microsoft"), onError);

  const buttons = [
    { provider: "google" as const, popup: google, icon: <GoogleIcon /> },
    {
      provider: "microsoft" as const,
      popup: microsoft,
      icon: <MicrosoftIcon />,
    },
  ].filter((b) => b.popup.available);

  if (buttons.length === 0) return null;

  const verb = mode === "signin" ? "Continue with" : "Sign up with";
  return (
    <>
      <AuthDivider />
      <div className="flex flex-col gap-3">
        {buttons.map(({ provider, popup, icon }) => (
          <Button
            key={provider}
            variant="outline"
            className="w-full"
            onClick={() => {
              onStart?.();
              popup.start();
            }}
            loading={pending === provider}
            disabled={disabled || pending !== null}
          >
            {pending !== provider && icon}
            {verb} {LABELS[provider]}
          </Button>
        ))}
      </div>
    </>
  );
}
