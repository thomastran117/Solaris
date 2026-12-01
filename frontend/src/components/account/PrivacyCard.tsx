"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { accountApi } from "../../api/account";
import { accountKeys } from "../../api/keys";
import { apiErrorMessage } from "../../lib/apiError";
import type { UserPreferences } from "../../types/account";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "../ui/Card";
import { Checkbox } from "../ui/Checkbox";
import { ErrorState } from "../ui/ErrorState";
import { Skeleton } from "../ui/Skeleton";
import { toast } from "../ui/toast";

/** Opt out of personalised recommendations based on browsing activity. */
export function PrivacyCard() {
  const queryClient = useQueryClient();
  const prefs = useQuery({
    queryKey: accountKeys.preferences(),
    queryFn: accountApi.preferences,
  });

  const setOptOut = useMutation({
    mutationFn: (optOut: boolean) => accountApi.setTrackingOptOut(optOut),
    onMutate: async (optOut) => {
      await queryClient.cancelQueries({ queryKey: accountKeys.preferences() });
      const previous = queryClient.getQueryData<UserPreferences>(
        accountKeys.preferences()
      );
      queryClient.setQueryData<UserPreferences>(accountKeys.preferences(), {
        trackingOptOut: optOut,
      });
      return { previous };
    },
    onError: (error, _optOut, context) => {
      if (context?.previous)
        queryClient.setQueryData(accountKeys.preferences(), context.previous);
      toast.error("Couldn't update your privacy setting", {
        description: apiErrorMessage(error, "Please try again."),
      });
    },
    onSettled: () =>
      queryClient.invalidateQueries({ queryKey: accountKeys.preferences() }),
  });

  return (
    <Card>
      <CardHeader>
        <CardTitle>Privacy</CardTitle>
        <CardDescription>
          Control whether your browsing on ShopWave shapes the recommendations
          you see.
        </CardDescription>
      </CardHeader>
      <CardContent>
        {prefs.isPending ? (
          <Skeleton className="h-6 w-72" aria-hidden />
        ) : prefs.isError ? (
          <ErrorState
            description="We couldn't load your privacy settings."
            onRetry={() => void prefs.refetch()}
            retrying={prefs.isFetching}
          />
        ) : (
          <Checkbox
            id="tracking-opt-out"
            label="Don't use my browsing activity for recommendations"
            checked={prefs.data.trackingOptOut}
            disabled={setOptOut.isPending}
            onChange={(e) => setOptOut.mutate(e.target.checked)}
          />
        )}
      </CardContent>
    </Card>
  );
}
