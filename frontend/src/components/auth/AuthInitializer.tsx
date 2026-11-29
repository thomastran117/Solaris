"use client";

import { useEffect } from "react";
import { loadCompanyId } from "../../api/companyMembership";
import { refreshSession } from "../../api/session";
import { sessionRestoreSettled, setCredentials } from "../../stores/authSlice";
import { useAppDispatch } from "../../stores/hooks";

/**
 * Restores the session from the `refreshToken` cookie once per page load, then loads
 * the user's company membership, and finally marks the restore as settled.
 *
 * Children render immediately, so server-rendered pages show their public content
 * without waiting for the browser-only refresh. Guards such as `RequireAuth` wait for
 * `auth.sessionRestored` before treating a visitor as anonymous.
 *
 * The refresh runs only in the browser and goes through the shared `refreshSession()`
 * so that StrictMode's double effect and the 401 interceptor cannot burn the
 * single-use refresh token twice.
 */
export default function AuthInitializer({
  children,
}: {
  children: React.ReactNode;
}) {
  const dispatch = useAppDispatch();

  useEffect(() => {
    let cancelled = false;

    refreshSession()
      .then(async (accessToken) => {
        const companyId = await loadCompanyId(accessToken);
        if (!cancelled) dispatch(setCredentials({ companyId }));
      })
      .catch(() => {
        // Anonymous visitor or expired session; refreshSession cleared credentials.
      })
      .finally(() => {
        if (!cancelled) dispatch(sessionRestoreSettled());
      });

    return () => {
      cancelled = true;
    };
  }, [dispatch]);

  return <>{children}</>;
}
