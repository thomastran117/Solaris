package backend.services.impl.auth;

import backend.exceptions.http.TokenExpiredException;
import backend.exceptions.http.TokenInvalidException;
import backend.exceptions.http.TokenUsedException;
import backend.services.intf.CacheService;
import backend.services.intf.auth.OneTimeTokenService;
import backend.utilities.TokenHashing;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Base64;

@Service
public class OneTimeTokenServiceImpl implements OneTimeTokenService {

    /** ott:{purpose}:live:{sha256} -> subject, TTL = token lifetime. */
    static final String LIVE = ":live:";
    /** ott:{purpose}:status:{sha256} -> "issued" | "used", kept a while after expiry. */
    static final String STATUS = ":status:";
    static final String PREFIX = "ott:";
    /** How long after expiry (or use) a redemption still gets a specific explanation. */
    static final long STATUS_RETENTION_SECONDS = 7 * 24 * 3600;
    private static final int TOKEN_BYTES = 32;
    private static final int MAX_TOKEN_LENGTH = 256;

    private final CacheService cache;
    private final SecureRandom rng = new SecureRandom();

    public OneTimeTokenServiceImpl(CacheService cache) {
        this.cache = cache;
    }

    @Override
    public String issue(String purpose, String subject, long ttlSeconds) {
        if (subject == null) throw new IllegalArgumentException("subject must not be null");
        byte[] buf = new byte[TOKEN_BYTES];
        rng.nextBytes(buf);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
        String hash = TokenHashing.sha256(token);
        cache.set(key(purpose, LIVE, hash), subject, ttlSeconds);
        cache.set(key(purpose, STATUS, hash), "issued", ttlSeconds + STATUS_RETENTION_SECONDS);
        return token;
    }

    @Override
    public String consume(String purpose, String token) {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) {
            throw new TokenInvalidException();
        }
        String hash = TokenHashing.sha256(token);
        String subject = cache.getAndDelete(key(purpose, LIVE, hash));
        if (subject != null) {
            cache.set(key(purpose, STATUS, hash), "used", STATUS_RETENTION_SECONDS);
            return subject;
        }
        String status = cache.get(key(purpose, STATUS, hash));
        if ("used".equals(status)) throw new TokenUsedException();
        if ("issued".equals(status)) throw new TokenExpiredException();
        throw new TokenInvalidException();
    }

    private static String key(String purpose, String kind, String hash) {
        return PREFIX + purpose + kind + hash;
    }
}
