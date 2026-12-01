package backend.services.impl.auth;

import backend.services.intf.CacheService;
import backend.services.intf.auth.OAuthNonceService;
import backend.utilities.TokenHashing;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Base64;

@Service
public class OAuthNonceServiceImpl implements OAuthNonceService {

    /** oauth:nonce:{sha256(nonce)} -> provider */
    static final String NONCE_PREFIX = "oauth:nonce:";
    /** Long enough to finish a provider sign-in, short enough to limit a leaked nonce. */
    static final long NONCE_TTL_SECONDS = 600;
    private static final int NONCE_BYTES = 32;

    private final CacheService cache;
    private final SecureRandom rng = new SecureRandom();

    public OAuthNonceServiceImpl(CacheService cache) {
        this.cache = cache;
    }

    @Override
    public IssuedNonce issue(String provider) {
        byte[] buf = new byte[NONCE_BYTES];
        rng.nextBytes(buf);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
        cache.set(NONCE_PREFIX + TokenHashing.sha256(nonce), provider, NONCE_TTL_SECONDS);
        return new IssuedNonce(nonce, NONCE_TTL_SECONDS);
    }

    @Override
    public boolean consume(String provider, String nonce) {
        if (provider == null || nonce == null || nonce.isBlank() || nonce.length() > 256) {
            return false;
        }
        String stored = cache.getAndDelete(NONCE_PREFIX + TokenHashing.sha256(nonce));
        return provider.equals(stored);
    }
}
