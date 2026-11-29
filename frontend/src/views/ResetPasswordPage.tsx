"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useForm, useWatch } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { CheckCircle2, Clock, XCircle } from "lucide-react";
import { authApi } from "../api/auth";
import { AuthCard, FormAlert } from "../components/auth/AuthShell";
import { PasswordChecklist } from "../components/auth/PasswordChecklist";
import { Button } from "../components/ui/Button";
import { Field } from "../components/ui/Field";
import { PasswordInput } from "../components/ui/PasswordInput";
import { Spinner } from "../components/ui/Spinner";
import { apiErrorCode, apiErrorMessage } from "../lib/apiError";
import { takeLinkToken } from "../lib/linkToken";
import { resetPasswordSchema, type ResetPasswordValues } from "../schemas/auth";

type LinkProblem = "expired" | "used" | "invalid";
type State =
  | { status: "reading" }
  | { status: "form"; token: string }
  | { status: "done" }
  | { status: "link"; problem: LinkProblem };

const LINK_COPY: Record<LinkProblem, { title: string; body: string }> = {
  expired: {
    title: "This reset link has expired",
    body: "Reset links work for 30 minutes. Ask for a new one below.",
  },
  used: {
    title: "This reset link has already been used",
    body: "If you didn't finish choosing a password, ask for a new link.",
  },
  invalid: {
    title: "This reset link isn't valid",
    body: "Open the most recent reset email, or ask for a new link.",
  },
};

function problemFor(error: unknown): LinkProblem | null {
  switch (apiErrorCode(error)) {
    case "TOKEN_EXPIRED":
      return "expired";
    case "TOKEN_USED":
      return "used";
    case "TOKEN_INVALID":
      return "invalid";
    default:
      return null;
  }
}

/**
 * Target of the reset email (`/reset-password#token=…`). The token is lifted out of
 * the fragment and the URL scrubbed before anything renders, then kept in memory
 * only for the form submission.
 */
export default function ResetPasswordPage() {
  const [state, setState] = useState<State>({ status: "reading" });
  const [formError, setFormError] = useState<string | null>(null);

  // takeLinkToken() scrubs the URL, so a second effect run (React StrictMode in
  // development) would find nothing. Read once and keep the token across replays.
  const linkToken = useRef<string | null | undefined>(undefined);

  useEffect(() => {
    if (linkToken.current === undefined) linkToken.current = takeLinkToken();
    const token = linkToken.current;
    // Reading the URL is the external system this effect syncs from.
    setState(
      token ? { status: "form", token } : { status: "link", problem: "invalid" }
    );
  }, []);

  const {
    register,
    handleSubmit,
    control,
    formState: { errors, isSubmitting },
  } = useForm<ResetPasswordValues>({
    resolver: zodResolver(resetPasswordSchema),
    defaultValues: { password: "", confirmPassword: "" },
  });
  const password = useWatch({ control, name: "password" }) ?? "";

  const onSubmit = handleSubmit(async (values) => {
    if (state.status !== "form") return;
    setFormError(null);
    try {
      await authApi.resetPassword({
        token: state.token,
        password: values.password,
      });
      setState({ status: "done" });
    } catch (error) {
      const problem = problemFor(error);
      if (problem) {
        setState({ status: "link", problem });
        return;
      }
      setFormError(
        apiErrorMessage(
          error,
          "We couldn't update your password. Please try again."
        )
      );
    }
  });

  if (state.status === "reading") {
    return (
      <AuthCard title="Reset your password">
        <div
          className="flex justify-center py-6"
          role="status"
          aria-label="Loading"
        >
          <Spinner className="size-6 text-muted-foreground" />
        </div>
      </AuthCard>
    );
  }

  if (state.status === "done") {
    return (
      <AuthCard
        title="Password updated"
        description="You've been signed out everywhere. Sign in with your new password."
      >
        <div className="flex flex-col items-center gap-6 py-2">
          <CheckCircle2 className="size-10 text-success" aria-hidden />
          <Button asChild className="w-full">
            <Link href="/login">Sign in</Link>
          </Button>
        </div>
      </AuthCard>
    );
  }

  if (state.status === "link") {
    const copy = LINK_COPY[state.problem];
    const Icon = state.problem === "expired" ? Clock : XCircle;
    return (
      <AuthCard title={copy.title} description={copy.body}>
        <div className="flex flex-col items-center gap-6 py-2">
          <Icon
            className={`size-10 ${state.problem === "expired" ? "text-warning" : "text-danger"}`}
            aria-hidden
          />
          <div className="flex w-full flex-col gap-3">
            <Button asChild className="w-full">
              <Link href="/forgot-password">Send a new reset link</Link>
            </Button>
            <Button asChild variant="outline" className="w-full">
              <Link href="/login">Back to sign in</Link>
            </Button>
          </div>
        </div>
      </AuthCard>
    );
  }

  return (
    <AuthCard
      title="Choose a new password"
      description="Every device signed in to your account will be signed out."
    >
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {formError && <FormAlert>{formError}</FormAlert>}
        <Field label="New password" error={errors.password}>
          <PasswordInput
            autoComplete="new-password"
            aria-describedby="password-rules"
            {...register("password")}
          />
        </Field>
        <PasswordChecklist password={password} />
        <Field label="Confirm new password" error={errors.confirmPassword}>
          <PasswordInput
            autoComplete="new-password"
            {...register("confirmPassword")}
          />
        </Field>
        <Button type="submit" className="w-full" loading={isSubmitting}>
          Update password
        </Button>
      </form>
    </AuthCard>
  );
}
