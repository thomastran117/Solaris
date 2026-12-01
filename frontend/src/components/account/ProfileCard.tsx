"use client";

import { useState } from "react";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Pencil, User } from "lucide-react";
import { accountApi } from "../../api/account";
import { accountKeys } from "../../api/keys";
import { apiErrorMessage } from "../../lib/apiError";
import { profileSchema, type ProfileValues } from "../../schemas/auth";
import type { Profile, ProfileUpdate } from "../../types/account";
import { FormAlert } from "../auth/AuthShell";
import { Button } from "../ui/Button";
import { Card, CardContent } from "../ui/Card";
import { ErrorState } from "../ui/ErrorState";
import { Field } from "../ui/Field";
import { Input } from "../ui/Input";
import { Skeleton } from "../ui/Skeleton";
import { toast } from "../ui/toast";

function displayName(p: Profile): string {
  const name = `${p.firstName ?? ""} ${p.lastName ?? ""}`.trim();
  return name || "Your profile";
}

/** Only send fields the backend accepts; an empty phone number fails its pattern. */
export function toProfileUpdate(values: ProfileValues): ProfileUpdate {
  const update: ProfileUpdate = {
    firstName: values.firstName,
    lastName: values.lastName,
    address: values.address,
  };
  if (values.phoneNumber) update.phoneNumber = values.phoneNumber;
  return update;
}

/** Name, phone and address, with an inline edit form. The email can't be changed here. */
export function ProfileCard() {
  const queryClient = useQueryClient();
  const [editing, setEditing] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const profile = useQuery({
    queryKey: accountKeys.profile(),
    queryFn: accountApi.profile,
  });

  const {
    register,
    handleSubmit,
    reset,
    formState: { errors, isSubmitting },
  } = useForm<ProfileValues>({ resolver: zodResolver(profileSchema) });

  const save = useMutation({
    mutationFn: (values: ProfileValues) =>
      accountApi.updateProfile(toProfileUpdate(values)),
    onSuccess: (updated) => {
      queryClient.setQueryData(accountKeys.profile(), updated);
      setEditing(false);
      toast.success("Profile saved");
    },
    onError: (error) =>
      setFormError(apiErrorMessage(error, "We couldn't save your profile.")),
  });

  const startEditing = (p: Profile) => {
    setFormError(null);
    reset({
      firstName: p.firstName ?? "",
      lastName: p.lastName ?? "",
      phoneNumber: p.phoneNumber ?? "",
      address: p.address ?? "",
    });
    setEditing(true);
  };

  if (profile.isPending) {
    return (
      <Card>
        <CardContent className="space-y-2 pt-6" aria-hidden>
          <Skeleton className="h-6 w-48" />
          <Skeleton className="h-4 w-64" />
        </CardContent>
      </Card>
    );
  }
  if (profile.isError) {
    return (
      <ErrorState
        description="We couldn't load your profile."
        onRetry={() => void profile.refetch()}
        retrying={profile.isFetching}
      />
    );
  }

  const p = profile.data;
  return (
    <Card>
      <CardContent className="pt-6">
        <div className="flex items-start gap-4">
          <div className="flex size-12 shrink-0 items-center justify-center rounded-xl border bg-primary/10">
            <User className="size-6 text-link" aria-hidden />
          </div>
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div className="min-w-0">
                <h2 className="text-lg font-semibold text-foreground">
                  {displayName(p)}
                </h2>
                <p className="mt-0.5 text-sm text-muted-foreground">
                  {p.email}
                </p>
              </div>
              {!editing && (
                <Button
                  variant="outline"
                  size="sm"
                  onClick={() => startEditing(p)}
                >
                  <Pencil aria-hidden />
                  Edit profile
                </Button>
              )}
            </div>

            {!editing ? (
              <div className="mt-2 space-y-0.5 text-sm text-muted-foreground">
                {p.phoneNumber && <p>{p.phoneNumber}</p>}
                {p.address && <p>{p.address}</p>}
              </div>
            ) : (
              <form
                onSubmit={handleSubmit((values) => {
                  setFormError(null);
                  save.mutate(values);
                })}
                noValidate
                className="mt-4 grid gap-4 sm:grid-cols-2"
              >
                {formError && (
                  <div className="sm:col-span-2">
                    <FormAlert>{formError}</FormAlert>
                  </div>
                )}
                <Field label="First name" error={errors.firstName}>
                  <Input autoComplete="given-name" {...register("firstName")} />
                </Field>
                <Field label="Last name" error={errors.lastName}>
                  <Input autoComplete="family-name" {...register("lastName")} />
                </Field>
                <Field label="Phone" error={errors.phoneNumber}>
                  <Input
                    type="tel"
                    autoComplete="tel"
                    {...register("phoneNumber")}
                  />
                </Field>
                <Field label="Address" error={errors.address}>
                  <Input
                    autoComplete="street-address"
                    {...register("address")}
                  />
                </Field>
                <div className="flex gap-2 sm:col-span-2">
                  <Button
                    type="submit"
                    loading={isSubmitting || save.isPending}
                  >
                    Save profile
                  </Button>
                  <Button
                    type="button"
                    variant="ghost"
                    onClick={() => setEditing(false)}
                  >
                    Cancel
                  </Button>
                </div>
              </form>
            )}
          </div>
        </div>
      </CardContent>
    </Card>
  );
}
