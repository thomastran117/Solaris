"use client";

import { useEffect, useState } from "react";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { authApi } from "../../api/auth";
import { useCaptcha } from "../../hooks/useCaptcha";
import { apiErrorMessage } from "../../lib/apiError";
import { emailOnlySchema, type EmailOnlyValues } from "../../schemas/auth";
import { Button } from "../ui/Button";
import { Field } from "../ui/Field";
import { Input } from "../ui/Input";
import { FormAlert } from "./AuthShell";

/** Seconds before another resend is offered (the backend also rate-limits). */
export const RESEND_COOLDOWN_SECONDS = 30;

/**
 * "Send a new verification link". With `email` it is a single button (signup inbox
 * step, pending-account sign-in); without, it asks for the address first
 * (an expired link). The backend answers the same way for any address, so the
 * confirmation never says whether an account exists.
 */
export function ResendVerification({
  email,
  variant = "outline",
}: {
  email?: string;
  variant?: "primary" | "outline";
}) {
  const captcha = useCaptcha();
  const [sent, setSent] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [cooldown, setCooldown] = useState(0);

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = window.setTimeout(() => setCooldown((c) => c - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [cooldown]);

  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<EmailOnlyValues>({
    resolver: zodResolver(emailOnlySchema),
    defaultValues: { email: email ?? "" },
  });

  const onSubmit = handleSubmit(async (values) => {
    setError(null);
    try {
      const token = await captcha.getToken();
      await authApi.resendVerification({ email: values.email, captcha: token });
      setSent(true);
      setCooldown(RESEND_COOLDOWN_SECONDS);
    } catch (e) {
      setError(
        apiErrorMessage(e, "We couldn't send a new link. Please try again.")
      );
    }
  });

  const label =
    cooldown > 0
      ? `Send another link (${cooldown}s)`
      : sent
        ? "Send another link"
        : "Send a new verification link";

  return (
    <form onSubmit={onSubmit} noValidate className="w-full space-y-3">
      {sent && (
        <FormAlert variant="info">
          If that account still needs verifying, a new link is on its way.
        </FormAlert>
      )}
      {error && <FormAlert>{error}</FormAlert>}
      {!email && (
        <Field label="Email" error={errors.email}>
          <Input
            type="email"
            autoComplete="email"
            inputMode="email"
            {...register("email")}
          />
        </Field>
      )}
      {captcha.widget}
      <Button
        type="submit"
        variant={variant}
        className="w-full"
        loading={isSubmitting}
        disabled={isSubmitting || cooldown > 0}
      >
        {label}
      </Button>
    </form>
  );
}
