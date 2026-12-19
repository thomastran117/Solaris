/**
 * A guest's order token, kept for the browser tab so a reload keeps working. Emailed links carry it
 * in the URL fragment, which browsers never send to a server.
 */
const KEY_PREFIX = "shopwave.guestOrder.";
/** `#token=…` in an emailed link. */
export const GUEST_TOKEN_FRAGMENT = /(?:^|[#&])token=([\w-]+)/;

/** Used when sessionStorage is unavailable, so the token still lasts for this page view. */
const memory = new Map<string, string>();
const listeners = new Set<() => void>();

export function subscribeGuestOrderTokens(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function saveGuestOrderToken(orderId: string, token: string): void {
  try {
    window.sessionStorage.setItem(KEY_PREFIX + orderId, token);
  } catch {
    memory.set(orderId, token);
  }
  listeners.forEach((listener) => listener());
}

export function readGuestOrderToken(orderId: string): string | null {
  try {
    return window.sessionStorage.getItem(KEY_PREFIX + orderId);
  } catch {
    return memory.get(orderId) ?? null;
  }
}

/**
 * Takes `#token=…` out of the address bar, so it is not left in history or shared by accident,
 * and remembers it for this tab. Returns the token, or the one remembered earlier.
 */
export function takeGuestOrderToken(orderId: string): string | null {
  const match = GUEST_TOKEN_FRAGMENT.exec(window.location.hash);
  if (match) {
    window.history.replaceState(
      window.history.state,
      "",
      window.location.pathname + window.location.search
    );
    saveGuestOrderToken(orderId, match[1]);
    return match[1];
  }
  return readGuestOrderToken(orderId);
}
