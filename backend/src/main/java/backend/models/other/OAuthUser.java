package backend.models.other;

/**
 * Represents a user authenticated via an OAuth provider (Google, Microsoft, etc.).
 * The client obtains an ID token from the provider and sends it to the backend for verification.
 *
 * @param nonce the verified token's {@code nonce} claim, or null when the token carries none.
 *              {@code AuthService} checks it against a server-issued nonce before signing in.
 */
public record OAuthUser(
        String sub,
        String email,
        String name,
        String provider,
        String nonce
) {
    public OAuthUser(String sub, String email, String name, String provider) {
        this(sub, email, name, provider, null);
    }
}
