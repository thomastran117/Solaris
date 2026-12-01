package backend.utilities;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * Hashes bearer secrets (refresh tokens, access tokens, nonces, one-time links) before they
 * are used as cache keys, so a cache dump or key listing never reveals a usable credential.
 */
public final class TokenHashing {

    private TokenHashing() {}

    /** SHA-256 of the UTF-8 bytes, base64url without padding (43 characters). */
    public static String sha256(String value) {
        if (value == null) {
            throw new IllegalArgumentException("value must not be null");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
