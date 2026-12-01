"use client";

import { useState } from "react";
import Link from "next/link";
import { useForm, useWatch } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { useQueryClient } from "@tanstack/react-query";
import { accountApi } from "../../api/account";
import { accountKeys } from "../../api/keys";
import { apiErrorCode, apiErrorMessage } from "../../lib/apiError";
import {
  changePasswordSchema,
  type ChangePasswordValues,
} from "../../schemas/auth";
import { FormAlert } from "../auth/AuthShell";
import { PasswordChecklist } from "../auth/PasswordChecklist";
import { Button } from "../ui/Button";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "../ui/Card";
import { Field } from "../ui/Field";
import { PasswordInput } from "../ui/PasswordInput";
import { toast } from "../ui/toast";

/** Change password for the signed-in user; other sessions are signed out. */
export function ChangePasswordCard() {
  const queryClient = useQueryClient();
  const [formError, setFormError] = useState<string | null>(null);
  const [noPassword, setNoPassword] = useState(false);

  const {
    register,
    handleSubmit,
    control,
    reset,
    setError,
    formState: { errors, isSubmitting },
  } = useForm<ChangePasswordValues>({
    resolver: zodResolver(changePasswordSchema),
    defaultValues: {
      currentPassword: "",
      newPassword: "",
      confirmPassword: "",
    },
  });
  const newPassword = useWatch({ control, name: "newPassword" }) ?? "";

  const onSubmit = handleSubmit(async (values) => {
    setFormError(null);
    try {
      await accountApi.changePassword({
        currentPassword: values.currentPassword,
        newPassword: values.newPassword,
      });
      reset();
      toast.success("Password changed", {
        description: "Your other devices have been signed out.",
      });
      // Other sessions were revoked server-side.
      void queryClient.invalidateQueries({ queryKey: accountKeys.sessions() });
    } catch (error) {
      const code = apiErrorCode(error);
      if (code === "CURRENT_PASSWORD_INCORRECT") {
        setError("currentPassword", {
          message: "That isn't your current password",
        });
      } else if (code === "PASSWORD_NOT_SET") {
        setNoPassword(true);
      } else {
        setFormError(
          apiErrorMessage(
            error,
            "We couldn't change your password. Please try again."
          )
        );
      }
    }
  });

  return (
    <Card>
      <CardHeader>
        <CardTitle>Password</CardTitle>
        <CardDescription>
          Changing your password signs out every other device.
        </CardDescription>
      </CardHeader>
      <CardContent>
        {noPassword ? (
          <FormAlert variant="info">
            You sign in with Google or Microsoft, so there&apos;s no password to
            change.{" "}
            <Link href="/forgot-password" className="font-medium underline">
              Set a password
            </Link>{" "}
            to sign in with your email too.
          </FormAlert>
        ) : (
          <form onSubmit={onSubmit} noValidate className="max-w-md space-y-4">
            {formError && <FormAlert>{formError}</FormAlert>}
            <Field label="Current password" error={errors.currentPassword}>
              <PasswordInput
                autoComplete="current-password"
                {...register("currentPassword")}
              />
            </Field>
            <Field label="New password" error={errors.newPassword}>
              <PasswordInput
                autoComplete="new-password"
                aria-describedby="new-password-rules"
                {...register("newPassword")}
              />
            </Field>
            <PasswordChecklist password={newPassword} id="new-password-rules" />
            <Field label="Confirm new password" error={errors.confirmPassword}>
              <PasswordInput
                autoComplete="new-password"
                {...register("confirmPassword")}
              />
            </Field>
            <Button type="submit" loading={isSubmitting}>
              Change password
            </Button>
          </form>
        )}
      </CardContent>
    </Card>
  );
}
