"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { MailCheck } from "lucide-react";
import { authApi, needsDeviceVerification } from "../api/auth";
import { AuthCard, FormAlert } from "../components/auth/AuthShell";
import { Button } from "../components/ui/Button";
import { Field } from "../components/ui/Field";
import { Input } from "../components/ui/Input";
import { PasswordInput } from "../components/ui/PasswordInput";
import { useCaptcha } from "../hooks/useCaptcha";
import {
  postLoginDestination,
  useCompleteSignIn,
  withNext,
} from "../hooks/useCompleteSignIn";
import { OAuthButtons } from "../components/auth/OAuthButtons";
import {
  apiErrorCode,
  apiErrorMessage,
  apiErrorRetryAfter,
  apiErrorStatus,
  retryAfterPhrase,
} from "../lib/apiError";
import { ResendVerification } from "../components/auth/ResendVerification";
import { loginSchema, type LoginValues } from "../schemas/auth";
import { useAppSelector } from "../stores/hooks";

/**
 * What to tell the user about a failed sign-in. Account-status codes are only sent
 * after the password matched, so naming them reveals nothing to someone without it;
 * a plain 401 keeps the same wording whether or not the account exists.
 */
export function loginErrorMessage(error: unknown): string {
  switch (apiErrorCode(error)) {
    case "ACCOUNT_PENDING_VERIFICATION":
      return "Verify your email address before signing in. We can send you a new link.";
    case "ACCOUNT_SUSPENDED":
      return "This account has been suspended. Contact support for help.";
    case "ACCOUNT_DELETED":
      return "This account has been deleted.";
    case "ACCOUNT_LOCKED": {
      const retry = apiErrorRetryAfter(error);
      return `Too many failed sign-in attempts. Try again ${retry ? retryAfterPhrase(retry) : "later"}, or reset your password.`;
    }
  }
  const status = apiErrorStatus(error);
  if (status === 401 || status === 403) return "Invalid email or password.";
  return apiErrorMessage(error, "Something went wrong. Please try again.");
}

export default function LoginPage() {
  const router = useRouter();
  const auth = useAppSelector((state) => state.auth);
  const completeSignIn = useCompleteSignIn();
  const captcha = useCaptcha();
  const [formError, setFormError] = useState<string | null>(null);
  // Email of an account that signed in correctly but isn't verified yet.
  const [pendingEmail, setPendingEmail] = useState<string | null>(null);
  const [deviceCheck, setDeviceCheck] = useState(false);
  const [oauthPending, setOauthPending] = useState(false);

  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<LoginValues>({
    resolver: zodResolver(loginSchema),
    defaultValues: { email: "", password: "" },
  });

  const busy = isSubmitting || oauthPending;

  // Already signed in (e.g. the session was restored from the refresh cookie
  // after a cross-site return): go straight to the destination. Waits while a
  // sign-in is in flight; that handler navigates once the company is loaded.
  useEffect(() => {
    if (auth.sessionRestored && auth.accessToken && !busy) {
      router.replace(postLoginDestination());
    }
  }, [auth.sessionRestored, auth.accessToken, busy, router]);

  const onSubmit = handleSubmit(async (values) => {
    setFormError(null);
    setPendingEmail(null);
    setDeviceCheck(false);
    try {
      const token = await captcha.getToken();
      const res = await authApi.login({ ...values, captcha: token });
      if (needsDeviceVerification(res.data)) {
        setDeviceCheck(true);
        return;
      }
      await completeSignIn(res.data);
    } catch (error) {
      setFormError(loginErrorMessage(error));
      if (apiErrorCode(error) === "ACCOUNT_PENDING_VERIFICATION") {
        setPendingEmail(values.email);
      }
    }
  });

  return (
    <AuthCard
      title="Sign in"
      description="Welcome back. Sign in to your ShopWave account."
      footer={
        <>
          New to ShopWave?{" "}
          <Link
            href="/signup"
            // Carry ?next= over; read at click time so the page stays prerenderable.
            onClick={(e) => {
              e.preventDefault();
              router.push(withNext("/signup"));
            }}
            className="font-medium text-link underline-offset-4 hover:underline"
          >
            Create an account
          </Link>
        </>
      }
    >
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {formError && <FormAlert>{formError}</FormAlert>}
        {deviceCheck && (
          <FormAlert variant="info">
            <span className="flex gap-2">
              <MailCheck className="mt-0.5 size-4 shrink-0" aria-hidden />
              <span>
                We don&apos;t recognise this device. We&apos;ve emailed you a
                link to approve it and finish signing in.
              </span>
            </span>
          </FormAlert>
        )}

        <Field label="Email" error={errors.email}>
          <Input
            type="email"
            autoComplete="email username"
            inputMode="email"
            {...register("email")}
          />
        </Field>
        <Field label="Password" error={errors.password}>
          <PasswordInput
            autoComplete="current-password"
            {...register("password")}
          />
        </Field>
        <div className="-mt-2 flex justify-end">
          <Link
            href="/forgot-password"
            className="text-sm font-medium text-link underline-offset-4 hover:underline"
          >
            Forgot password?
          </Link>
        </div>

        {captcha.widget}

        <Button
          type="submit"
          className="w-full"
          loading={isSubmitting}
          disabled={busy}
        >
          Sign in
        </Button>
      </form>

      {pendingEmail && (
        <div className="mt-4">
          <ResendVerification email={pendingEmail} />
        </div>
      )}

      <OAuthButtons
        mode="signin"
        disabled={isSubmitting}
        onPendingChange={setOauthPending}
        onStart={() => {
          setFormError(null);
          setDeviceCheck(false);
        }}
        onDeviceCheck={() => setDeviceCheck(true)}
        onError={setFormError}
      />
    </AuthCard>
  );
}
