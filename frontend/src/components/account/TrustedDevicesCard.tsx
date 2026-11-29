"use client";

import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { accountApi } from "../../api/account";
import { accountKeys } from "../../api/keys";
import { apiErrorMessage } from "../../lib/apiError";
import { formatRelativeTime } from "../../lib/format";
import type { TrustedDevice } from "../../types/account";
import { Button } from "../ui/Button";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "../ui/Card";
import { ConfirmDialog } from "../ui/ConfirmDialog";
import { EmptyState } from "../ui/EmptyState";
import { ErrorState } from "../ui/ErrorState";
import { Skeleton } from "../ui/Skeleton";
import { toast } from "../ui/toast";
import { describeSession } from "./SessionsCard";

/**
 * Devices approved by email. Removing one means the next sign-in from it needs email
 * approval again, and signs out its current sessions.
 */
export function TrustedDevicesCard() {
  const queryClient = useQueryClient();
  const [confirm, setConfirm] = useState<TrustedDevice | null>(null);
  const devices = useQuery({
    queryKey: accountKeys.devices(),
    queryFn: accountApi.devices,
  });

  const remove = useMutation({
    mutationFn: (device: TrustedDevice) => accountApi.removeDevice(device.id),
    onSuccess: () => {
      toast.success("Device removed");
      setConfirm(null);
      void queryClient.invalidateQueries({ queryKey: accountKeys.devices() });
      // Removing a device also signs out its sessions.
      void queryClient.invalidateQueries({ queryKey: accountKeys.sessions() });
    },
    onError: (error) => {
      toast.error("Couldn't remove that device", {
        description: apiErrorMessage(error, "Please try again."),
      });
    },
  });

  return (
    <Card>
      <CardHeader>
        <CardTitle>Trusted devices</CardTitle>
        <CardDescription>
          Devices you&apos;ve approved by email. Signing in from anywhere else
          asks for email approval first.
        </CardDescription>
      </CardHeader>
      <CardContent>
        {devices.isPending ? (
          <div className="space-y-3" aria-hidden>
            <Skeleton className="h-12 w-full" />
          </div>
        ) : devices.isError ? (
          <ErrorState
            description="We couldn't load your trusted devices."
            onRetry={() => void devices.refetch()}
            retrying={devices.isFetching}
          />
        ) : devices.data.length === 0 ? (
          <EmptyState
            title="No trusted devices"
            description="Devices appear here after you approve a sign-in from your email."
          />
        ) : (
          <ul
            className="divide-y rounded-lg border"
            aria-label="Trusted devices"
          >
            {devices.data.map((d) => (
              <li
                key={d.id}
                className="flex flex-wrap items-center gap-3 px-4 py-3"
              >
                <div className="min-w-0 flex-1">
                  <p className="text-sm font-medium text-foreground">
                    {describeSession(d)}
                  </p>
                  <p className="text-xs text-muted-foreground">
                    {d.lastIp ? `${d.lastIp} · ` : ""}Last seen{" "}
                    {formatRelativeTime(d.lastSeenAt)}
                  </p>
                </div>
                <Button
                  variant="ghost"
                  size="sm"
                  onClick={() => setConfirm(d)}
                  aria-label={`Remove ${describeSession(d)}`}
                >
                  Remove
                </Button>
              </li>
            ))}
          </ul>
        )}
      </CardContent>

      <ConfirmDialog
        open={confirm !== null}
        onOpenChange={(open) => !open && setConfirm(null)}
        title="Remove this device?"
        description={
          confirm
            ? `${describeSession(confirm)} will be signed out, and its next sign-in will need email approval.`
            : undefined
        }
        confirmLabel="Remove device"
        destructive
        loading={remove.isPending}
        onConfirm={() => confirm && remove.mutate(confirm)}
      />
    </Card>
  );
}
