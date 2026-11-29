import axios from "axios";
import Environment from "../configuration/Environment";
import { clearCredentials, setCredentials } from "../stores/authSlice";
import type { UserTier } from "../types/user";
import { getBoundQueryClient, getBoundStore } from "./authBridge";
import { envelopeData } from "./envelope";
import { CSRF_HEADERS } from "./csrf";
import { broadcastSession } from "./sessionChannel";

interface RefreshPayload {
  accessToken?: string;
  email?: string | null;
  role?: string | null;
  tier?: UserTier | null;
}

/** Web Lock that serialises refreshes across every tab of this origin. */
export const REFRESH_LOCK_NAME = "shopwave-auth-refresh";

let inFlight: Promise<string> | null = null;

/**
 * Exchanges the `refreshToken` cookie for a new access token and stores the result.
 *
 * Refresh tokens are single-use: the backend consumes the presented token and sets a
 * replacement cookie. Two overlapping refresh requests would therefore race, and the
 * loser would fail and log the user out.
 * - Within a tab, every caller (session restore on load, the 401 retry interceptor,
 *   React StrictMode's double effects) shares one in-flight request.
 * - Across tabs, the request runs inside a Web Lock, so a second tab only sends the
 *   cookie after the first tab's replacement has been stored.
 *
 * If the refreshed session belongs to a different user than the one this tab had
 * (someone signed in as another account in another tab), every cached server
 * response is dropped before the new user's pages render.
 *
 * Resolves with the new access token; rejects (after ending the local session) when
 * the session cannot be restored.
 */
export function refreshSession(): Promise<string> {
  if (inFlight) return inFlight;
  inFlight = withRefreshLock(doRefresh).finally(() => {
    inFlight = null;
  });
  return inFlight;
}

function withRefreshLock<T>(task: () => Promise<T>): Promise<T> {
  const locks = typeof navigator !== "undefined" ? navigator.locks : undefined;
  if (!locks?.request) return task();
  return locks.request(REFRESH_LOCK_NAME, task);
}

async function doRefresh(): Promise<string> {
  const store = getBoundStore();
  const previousUser = store?.getState().auth.userId ?? null;
  try {
    const resp = await axios.post(
      `${Environment.backend_url}/auth/refresh`,
      {},
      { withCredentials: true, headers: { ...CSRF_HEADERS } }
    );
    const payload = envelopeData<RefreshPayload | null>(resp.data);
    const accessToken = payload?.accessToken;
    if (!accessToken)
      throw new Error("Refresh response did not include a token");
    store?.dispatch(
      setCredentials({
        accessToken,
        email: payload?.email ?? null,
        role: payload?.role ?? null,
        tier: payload?.tier ?? null,
      })
    );
    const currentUser = store?.getState().auth.userId ?? null;
    if (previousUser && currentUser !== previousUser) {
      switchUserData();
    }
    return accessToken;
  } catch (err: unknown) {
    endSession();
    throw err;
  }
}

/**
 * Ends the session in this tab: clears credentials and, if someone was signed in,
 * every cached server response so the next user never sees this one's data. Guards
 * (`RequireAuth`) then send protected pages to `/login`.
 *
 * `broadcast` tells the other tabs to do the same. Use it for an explicit sign-out
 * only; a failed refresh in one tab says nothing certain about the others.
 */
export function endSession(options: { broadcast?: boolean } = {}): void {
  const store = getBoundStore();
  const auth = store?.getState().auth;
  const wasSignedIn = !!(auth?.accessToken || auth?.userId);
  store?.dispatch(clearCredentials());
  // Anonymous visitors keep their cache: it holds only public, server-hydrated data.
  if (wasSignedIn) getBoundQueryClient()?.clear();
  if (options.broadcast) broadcastSession({ type: "signed-out" });
}

/**
 * The signed-in user changed while pages stay mounted (another account signed in
 * in another tab, or here without signing out first). Wipes every cached response
 * and refetches the ones on screen with the new user's token. Unlike `clear()`,
 * which leaves mounted components showing their last result, nothing of the
 * previous user stays visible.
 */
export function switchUserData(): void {
  const client = getBoundQueryClient();
  if (!client) return;
  client.getMutationCache().clear();
  void client.resetQueries();
}

/** Tells other tabs that this tab signed in, so they adopt (or switch to) the session. */
export function announceSignIn(userId: string | null): void {
  if (userId) broadcastSession({ type: "signed-in", userId });
}
