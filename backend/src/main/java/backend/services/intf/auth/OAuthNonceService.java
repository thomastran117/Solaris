package backend.services.intf.auth;

/**
 * Server-issued, single-use nonces that bind an OAuth ID token to a sign-in this server
 * started. The browser asks for a nonce, passes it to the provider's authorize request, and
 * the provider embeds it in the ID token's {@code nonce} claim. Sign-in succeeds only if the
 * verified claim matches an outstanding nonce for the same provider, so a captured or
 * injected ID token cannot be replayed.
 */
public interface OAuthNonceService {

    record IssuedNonce(String nonce, long expiresInSeconds) {}

    /** Issues a nonce for {@code provider} (google, microsoft, apple). */
    IssuedNonce issue(String provider);

    /**
     * Atomically consumes the nonce. Returns true only for an outstanding nonce issued for
     * the same provider; a missing, expired, reused or cross-provider nonce returns false.
     */
    boolean consume(String provider, String nonce);
}
