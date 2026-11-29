package backend.services.intf.auth;

/**
 * Single-use secrets delivered by email: account verification, device verification,
 * password reset. Tokens are stored only as SHA-256 hashes and are namespaced by
 * {@code purpose}, so a token issued for one flow can never be redeemed in another.
 *
 * <p>Besides the live entry, each token leaves a short-lived status record so a failed
 * redemption can tell the user <em>why</em>: {@code TOKEN_EXPIRED} (send a new link),
 * {@code TOKEN_USED} (already done), or {@code TOKEN_INVALID} (never issued or mistyped).
 */
public interface OneTimeTokenService {

    /** Purposes in use. Keep the strings stable: they are part of the cache keys. */
    String EMAIL_VERIFICATION = "email-verify";
    String DEVICE_VERIFICATION = "device-verify";
    String PASSWORD_RESET = "password-reset";

    /**
     * Issues a token that redeems to {@code subject} once, within {@code ttlSeconds}.
     * The raw token is returned for the email link and never stored.
     */
    String issue(String purpose, String subject, long ttlSeconds);

    /**
     * Atomically redeems a token and returns its subject. Throws
     * {@code TokenExpiredException}, {@code TokenUsedException} or
     * {@code TokenInvalidException} (all 400) otherwise.
     */
    String consume(String purpose, String token);
}
