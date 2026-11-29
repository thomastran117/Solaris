"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { CheckCircle2, Clock, XCircle } from "lucide-react";
import { authApi, needsDeviceVerification } from "../api/auth";
import { AuthCard } from "../components/auth/AuthShell";
import { ResendVerification } from "../components/auth/ResendVerification";
import { Button } from "../components/ui/Button";
import { Spinner } from "../components/ui/Spinner";
import { useCompleteSignIn } from "../hooks/useCompleteSignIn";
import { apiErrorCode, apiErrorMessage } from "../lib/apiError";
import { takeLinkToken } from "../lib/linkToken";
import { useAppSelector } from "../stores/hooks";

type Kind = "email" | "device";
type Failure = "expired" | "used" | "invalid" | "missing" | "error";
type State =
  | { status: "verifying" }
  | { status: "verified" }
  | { status: "failed"; reason: Failure; message?: string };

const COPY = {
  email: {
    verifying: "Verifying your email…",
    verified: "Email verified",
    verifiedBody: "Your account is active. Sign in to start shopping.",
    expired: "This verification link has expired",
    expiredBody:
      "Links work for a limited time. Send yourself a new one below.",
    used: "This email is already verified",
    usedBody: "The link has been used. You can sign in now.",
    invalid: "We couldn't verify your email",
    invalidBody:
      "This link isn't valid. Make sure you opened the most recent email, or send a new link.",
  },
  device: {
    verifying: "Approving this device…",
    verified: "Device approved",
    verifiedBody: "Signing you in…",
    expired: "This approval link has expired",
    expiredBody: "Sign in again on this device and we'll email you a new link.",
    used: "This device link has already been used",
    usedBody:
      "If this device isn't signed in yet, sign in again to get a new link.",
    invalid: "We couldn't approve this device",
    invalidBody:
      "This link isn't valid. Sign in again on this device and we'll email you a new one.",
  },
} as const;

function failureFor(error: unknown): Failure {
  switch (apiErrorCode(error)) {
    case "TOKEN_EXPIRED":
      return "expired";
    case "TOKEN_USED":
      return "used";
    case "TOKEN_INVALID":
      return "invalid";
    default:
      return "error";
  }
}

/**
 * Landing page for emailed `/verify-email#token=` and `/verify-device#token=` links
 * (`?token=` from older emails still works). The token is removed from the URL
 * straight away and sent in the request body. Tokens are single-use, so the request
 * runs exactly once even though React StrictMode runs effects twice in development.
 */
export default function VerifyTokenPage({ kind }: { kind: Kind }) {
  const completeSignIn = useCompleteSignIn();
  // AuthInitializer refreshes the session on page load and clears credentials
  // when that fails (no refresh cookie yet). Signing the device in before it
  // settles would let that late failure wipe the new session, so wait for it.
  const sessionRestored = useAppSelector((s) => s.auth.sessionRestored);
  const [state, setState] = useState<State>({ status: "verifying" });
  const started = useRef(false);
  const copy = COPY[kind];

  useEffect(() => {
    if (started.current || !sessionRestored) return;
    started.current = true;
    const token = takeLinkToken();

    const run = async () => {
      if (!token) {
        setState({ status: "failed", reason: "missing" });
        return;
      }
      try {
        if (kind === "email") {
          await authApi.verifyEmail(token);
          setState({ status: "verified" });
          return;
        }
        const res = await authApi.verifyDevice(token);
        if (needsDeviceVerification(res.data)) {
          throw new Error("Device verification is still required.");
        }
        setState({ status: "verified" });
        await completeSignIn(res.data);
      } catch (error) {
        const reason = failureFor(error);
        setState({
          status: "failed",
          reason,
          message:
            reason === "error"
              ? apiErrorMessage(
                  error,
                  "Something went wrong. Please try again."
                )
              : undefined,
        });
      }
    };
    void run();
  }, [kind, completeSignIn, sessionRestored]);

  if (state.status === "verifying") {
    return (
      <AuthCard title={copy.verifying}>
        <div
          className="flex justify-center py-6"
          role="status"
          aria-label={copy.verifying}
        >
          <Spinner className="size-6 text-muted-foreground" />
        </div>
      </AuthCard>
    );
  }

  if (state.status === "verified") {
    return (
      <AuthCard title={copy.verified} description={copy.verifiedBody}>
        <div className="flex flex-col items-center gap-6 py-2">
          <CheckCircle2 className="size-10 text-success" aria-hidden />
          {kind === "email" && (
            <Button asChild className="w-full">
              <Link href="/login">Sign in</Link>
            </Button>
          )}
        </div>
      </AuthCard>
    );
  }

  const { reason } = state;
  const title =
    reason === "expired"
      ? copy.expired
      : reason === "used"
        ? copy.used
        : copy.invalid;
  const description =
    reason === "expired"
      ? copy.expiredBody
      : reason === "used"
        ? copy.usedBody
        : reason === "missing"
          ? "This link is missing its verification code. Open the link from your email again."
          : (state.message ?? copy.invalidBody);
  const Icon =
    reason === "expired" ? Clock : reason === "used" ? CheckCircle2 : XCircle;
  const iconTone =
    reason === "expired"
      ? "text-warning"
      : reason === "used"
        ? "text-success"
        : "text-danger";
  // An already-used email link usually means the account is verified: sign in is
  // the next step. Otherwise offer a fresh link.
  const offerResend = kind === "email" && reason !== "used";

  return (
    <AuthCard title={title} description={description}>
      <div className="flex flex-col items-center gap-6 py-2">
        <Icon className={`size-10 ${iconTone}`} aria-hidden />
        <div className="flex w-full flex-col gap-3">
          {offerResend && <ResendVerification variant="primary" />}
          <Button
            asChild
            variant={offerResend ? "outline" : "primary"}
            className="w-full"
          >
            <Link href="/login">
              {reason === "used" ? "Sign in" : "Back to sign in"}
            </Link>
          </Button>
        </div>
      </div>
    </AuthCard>
  );
}
