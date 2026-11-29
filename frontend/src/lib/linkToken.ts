/**
 * Reads the one-time token from an emailed link and removes it from the address bar
 * and history, so it isn't left in the URL, synced history or a later Referer.
 *
 * New links carry the token in the fragment (`#token=…`), which browsers never send
 * to the server. Links emailed before that change use `?token=`; both are accepted.
 * Browser only: call from an effect or event handler.
 */
export function takeLinkToken(): string | null {
  const { pathname, search, hash } = window.location;
  const hashParams = new URLSearchParams(
    hash.startsWith("#") ? hash.slice(1) : hash
  );
  const queryParams = new URLSearchParams(search);
  const token = hashParams.get("token") || queryParams.get("token");

  if (hashParams.has("token") || queryParams.has("token")) {
    hashParams.delete("token");
    queryParams.delete("token");
    const query = queryParams.toString();
    const fragment = hashParams.toString();
    window.history.replaceState(
      window.history.state,
      "",
      `${pathname}${query ? `?${query}` : ""}${fragment ? `#${fragment}` : ""}`
    );
  }
  return token && token.trim() ? token : null;
}
