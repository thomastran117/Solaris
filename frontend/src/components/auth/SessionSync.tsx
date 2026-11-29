"use client";

import { useEffect } from "react";
import { loadCompanyId } from "../../api/companyMembership";
import { endSession, refreshSession } from "../../api/session";
import { setCredentials } from "../../stores/authSlice";
import { subscribeSession } from "../../api/sessionChannel";
import { useAppStore } from "../../stores/hooks";

/**
 * Keeps this tab's session in step with the others:
 * - `signed-out` elsewhere ends the session here too (credentials and cached data
 *   cleared; `RequireAuth` then sends protected pages to /login).
 * - `signed-in` elsewhere as a different user (or while this tab is anonymous)
 *   restores the session from the shared cookie and reloads the company
 *   membership. `refreshSession` wipes and refetches cached data when the user
 *   changed.
 */
export default function SessionSync() {
  const store = useAppStore();

  useEffect(
    () =>
      subscribeSession((message) => {
        const auth = store.getState().auth;
        if (message.type === "signed-out") {
          if (auth.accessToken || auth.userId) endSession();
          return;
        }
        if (message.userId !== auth.userId) {
          refreshSession()
            // A different user may belong to a different company (or none).
            .then(async (token) => {
              store.dispatch(
                setCredentials({ companyId: await loadCompanyId(token) })
              );
            })
            .catch(() => {
              // The other tab's session is already gone; refreshSession cleared ours.
            });
        }
      }),
    [store]
  );

  return null;
}
