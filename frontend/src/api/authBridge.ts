import type { QueryClient } from "@tanstack/react-query";
import type { AppStore } from "../stores";

/**
 * Connects non-React modules (the axios client, session refresh) to the browser's
 * Redux store and TanStack Query client without importing module-level singletons,
 * which would be shared between requests when Next.js renders on the server.
 *
 * `StoreProvider` and `Providers` bind during their first browser render. Nothing
 * binds on the server, so server-side code can never read a user's access token or
 * cached private data from here.
 */
let boundStore: AppStore | null = null;
let boundQueryClient: QueryClient | null = null;

export function bindApiStore(store: AppStore): void {
  boundStore = store;
}

export function getBoundStore(): AppStore | null {
  return boundStore;
}

export function bindApiQueryClient(client: QueryClient): void {
  boundQueryClient = client;
}

export function getBoundQueryClient(): QueryClient | null {
  return boundQueryClient;
}

export function getAccessToken(): string | null {
  return boundStore?.getState().auth.accessToken ?? null;
}
