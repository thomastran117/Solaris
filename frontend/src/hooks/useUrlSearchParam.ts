"use client";

import { useCallback, useSyncExternalStore } from "react";

/**
 * One query-string value that survives refresh and can be shared, without `useSearchParams`.
 *
 * `useSearchParams` makes an ISR/static page bail out to client rendering up to the nearest
 * Suspense boundary, which would drop server-rendered product text. This hook reads
 * `window.location` after hydration instead (the server snapshot is always `null`) and writes
 * with `history.replaceState`, so changing the selection doesn't add history entries or
 * trigger a navigation.
 */
const listeners = new Set<() => void>();

function subscribe(listener: () => void) {
  listeners.add(listener);
  window.addEventListener("popstate", listener);
  return () => {
    listeners.delete(listener);
    window.removeEventListener("popstate", listener);
  };
}

export function useUrlSearchParam(
  name: string
): [string | null, (value: string | null) => void] {
  const value = useSyncExternalStore(
    subscribe,
    () => new URLSearchParams(window.location.search).get(name),
    () => null
  );

  const setValue = useCallback(
    (next: string | null) => {
      const url = new URL(window.location.href);
      if (next == null) url.searchParams.delete(name);
      else url.searchParams.set(name, next);
      window.history.replaceState(window.history.state, "", url);
      listeners.forEach((l) => l());
    },
    [name]
  );

  return [value, setValue];
}
