"use client";

import { useState } from "react";
import Link from "next/link";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { MailCheck } from "lucide-react";
import { authApi } from "../api/auth";
import { AuthCard, FormAlert } from "../components/auth/AuthShell";
import { Button } from "../components/ui/Button";
import { Field } from "../components/ui/Field";
import { Input } from "../components/ui/Input";
import { useCaptcha } from "../hooks/useCaptcha";
import { apiErrorMessage } from "../lib/apiError";
import { emailOnlySchema, type EmailOnlyValues } from "../schemas/auth";

/**
 * Asks for a password reset link. The confirmation is identical whether or not the
 * address has an account, so this page can't be used to discover accounts.
 */
export default function ForgotPasswordPage() {
  const captcha = useCaptcha();
  const [sentTo, setSentTo] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);

  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<EmailOnlyValues>({
    resolver: zodResolver(emailOnlySchema),
    defaultValues: { email: "" },
  });

  const onSubmit = handleSubmit(async (values) => {
    setFormError(null);
    try {
      const token = await captcha.getToken();
      await authApi.forgotPassword({ email: values.email, captcha: token });
      setSentTo(values.email);
    } catch (error) {
      setFormError(
        apiErrorMessage(error, "We couldn't send the link. Please try again.")
      );
    }
  });

  const backToSignIn = (
    <Link
      href="/login"
      className="font-medium text-link underline-offset-4 hover:underline"
    >
      Back to sign in
    </Link>
  );

  if (sentTo) {
    return (
      <AuthCard
        title="Check your inbox"
        description={`If an account uses ${sentTo}, we've sent it a link to choose a new password.`}
        footer={backToSignIn}
      >
        <div className="flex flex-col items-center gap-4 py-2 text-center">
          <span className="flex size-12 items-center justify-center rounded-full bg-success-subtle text-success">
            <MailCheck className="size-6" aria-hidden />
          </span>
          <p className="text-sm text-muted-foreground">
            The link works once and expires soon. Can&apos;t find it? Check your
            spam folder.
          </p>
        </div>
      </AuthCard>
    );
  }

  return (
    <AuthCard
      title="Reset your password"
      description="Enter the email you sign in with and we'll send you a link to choose a new password."
      footer={backToSignIn}
    >
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {formError && <FormAlert>{formError}</FormAlert>}
        <Field label="Email" error={errors.email}>
          <Input
            type="email"
            autoComplete="email"
            inputMode="email"
            {...register("email")}
          />
        </Field>
        {captcha.widget}
        <Button type="submit" className="w-full" loading={isSubmitting}>
          Send reset link
        </Button>
      </form>
    </AuthCard>
  );
}
