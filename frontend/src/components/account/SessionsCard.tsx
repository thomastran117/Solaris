"use client";

import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Laptop, Smartphone, Tablet } from "lucide-react";
import { accountApi } from "../../api/account";
import { accountKeys } from "../../api/keys";
import { apiErrorMessage } from "../../lib/apiError";
import { formatRelativeTime } from "../../lib/format";
import type { AccountSession } from "../../types/account";
import { Badge } from "../ui/Badge";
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

function DeviceIcon({ type }: { type: string }) {
  const Icon =
    type === "MOBILE" ? Smartphone : type === "TABLET" ? Tablet : Laptop;
  return <Icon className="size-5 shrink-0 text-muted-foreground" aria-hidden />;
}

export function describeSession(
  s: Pick<AccountSession, "browser" | "os">
): string {
  const known = (v: string) => v && v !== "Unknown";
  if (known(s.browser) && known(s.os)) return `${s.browser} on ${s.os}`;
  if (known(s.browser)) return s.browser;
  if (known(s.os)) return s.os;
  return "Unknown device";
}

/** Signed-in sessions: see where you're signed in, sign one out, or all others. */
export function SessionsCard() {
  const queryClient = useQueryClient();
  const [confirm, setConfirm] = useState<AccountSession | "others" | null>(
    null
  );
  const sessions = useQuery({
    queryKey: accountKeys.sessions(),
    queryFn: accountApi.sessions,
  });

  const revoke = useMutation({
    mutationFn: (target: AccountSession | "others") =>
      target === "others"
        ? accountApi.revokeOtherSessions()
        : accountApi.revokeSession(target.id),
    onSuccess: (_data, target) => {
      toast.success(
        target === "others"
          ? "Signed out of all other sessions"
          : "Session signed out"
      );
      setConfirm(null);
      void queryClient.invalidateQueries({ queryKey: accountKeys.sessions() });
    },
    onError: (error) => {
      toast.error("Couldn't sign out that session", {
        description: apiErrorMessage(error, "Please try again."),
      });
    },
  });

  const others = (sessions.data ?? []).filter((s) => !s.current);

  return (
    <Card>
      <CardHeader className="flex-row flex-wrap items-start justify-between gap-3 space-y-0">
        <div className="space-y-1.5">
          <CardTitle>Where you&apos;re signed in</CardTitle>
          <CardDescription>
            Sign out any session you don&apos;t recognise, then change your
            password.
          </CardDescription>
        </div>
        {others.length > 0 && (
          <Button
            variant="outline"
            size="sm"
            onClick={() => setConfirm("others")}
          >
            Sign out other sessions
          </Button>
        )}
      </CardHeader>
      <CardContent>
        {sessions.isPending ? (
          <div className="space-y-3" aria-hidden>
            <Skeleton className="h-12 w-full" />
            <Skeleton className="h-12 w-full" />
          </div>
        ) : sessions.isError ? (
          <ErrorState
            description="We couldn't load your sessions."
            onRetry={() => void sessions.refetch()}
            retrying={sessions.isFetching}
          />
        ) : sessions.data.length === 0 ? (
          <EmptyState title="No active sessions" />
        ) : (
          <ul className="divide-y rounded-lg border" aria-label="Sessions">
            {sessions.data.map((s) => (
              <li
                key={s.id}
                className="flex flex-wrap items-center gap-3 px-4 py-3"
              >
                <DeviceIcon type={s.deviceType} />
                <div className="min-w-0 flex-1">
                  <p className="flex flex-wrap items-center gap-2 text-sm font-medium text-foreground">
                    {describeSession(s)}
                    {s.current && <Badge variant="success">This device</Badge>}
                  </p>
                  <p className="text-xs text-muted-foreground">
                    {s.ipAddress ? `${s.ipAddress} · ` : ""}
                    {s.current
                      ? "Active now"
                      : `Last active ${formatRelativeTime(s.lastUsedAt)}`}
                  </p>
                </div>
                {!s.current && (
                  <Button
                    variant="ghost"
                    size="sm"
                    onClick={() => setConfirm(s)}
                    aria-label={`Sign out ${describeSession(s)}`}
                  >
                    Sign out
                  </Button>
                )}
              </li>
            ))}
          </ul>
        )}
      </CardContent>

      <ConfirmDialog
        open={confirm !== null}
        onOpenChange={(open) => !open && setConfirm(null)}
        title={
          confirm === "others"
            ? "Sign out of all other sessions?"
            : "Sign out this session?"
        }
        description={
          confirm === "others"
            ? "Every other browser and device will need to sign in again. This one stays signed in."
            : confirm
              ? `${describeSession(confirm)} will need to sign in again.`
              : undefined
        }
        confirmLabel="Sign out"
        destructive
        loading={revoke.isPending}
        onConfirm={() => confirm && revoke.mutate(confirm)}
      />
    </Card>
  );
}
