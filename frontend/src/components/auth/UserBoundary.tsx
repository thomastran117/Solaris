"use client";

import { Fragment, useState, type ReactNode } from "react";
import { useAppSelector } from "../../stores/hooks";

/**
 * Remounts the page tree whenever the signed-in user changes away from someone: a
 * sign-out, or a switch to another account (for example after a sign-in in another
 * tab). Clearing the query cache isn't enough on its own, because mounted
 * components can hold the previous user's data in their own state; `DashboardPage`,
 * for instance, keeps analytics in React state keyed by company, not by user.
 *
 * Signing in from anonymous does not remount, so the login flow and the page-load
 * session restore aren't interrupted. The server render and first client render use
 * the same key, so hydration is unaffected.
 */
export function UserBoundary({ children }: { children: ReactNode }) {
  const userId = useAppSelector((s) => s.auth.userId);
  const [seen, setSeen] = useState({ userId, generation: 0 });

  if (userId !== seen.userId) {
    // Adjusting state while rendering (React's "derived state" pattern): the new key
    // applies in this same render, so stale children never paint for the new user.
    setSeen({
      userId,
      generation: seen.userId !== null ? seen.generation + 1 : seen.generation,
    });
  }

  return <Fragment key={seen.generation}>{children}</Fragment>;
}
