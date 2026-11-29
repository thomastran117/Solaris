package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.services.intf.CacheService;
import backend.services.intf.auth.TokenService;
import backend.utilities.TokenHashing;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.DecodingException;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.*;
import java.util.function.Function;

@Service
public class TokenServiceImpl implements TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenServiceImpl.class);

    /** refresh:token:{sha256(token)} -> sid */
    static final String REFRESH_TOKEN_PREFIX = "refresh:token:";
    /** refresh:spent:{sha256(token)} -> "{sid}|{consumedAtMillis}" */
    static final String REFRESH_SPENT_PREFIX = "refresh:spent:";
    /** refresh:session:{sid} -> JSON {@link StoredSession} */
    static final String REFRESH_SESSION_PREFIX = "refresh:session:";
    /** refresh:user:{userId} -> set of sids */
    static final String REFRESH_USER_SET_PREFIX = "refresh:user:";
    /** auth:session:revoked:{sid} -> "1", TTL = access-token TTL */
    static final String SESSION_REVOKED_PREFIX = "auth:session:revoked:";
    /** auth:user:not-before:{userId} -> epoch seconds, TTL = access-token TTL */
    static final String USER_NOT_BEFORE_PREFIX = "auth:user:not-before:";
    /** auth:blacklist:access:{sha256(jwt)} -> "1" */
    static final String ACCESS_TOKEN_BLACKLIST_PREFIX = "auth:blacklist:access:";

    private static final int REFRESH_TOKEN_BYTES = 32;
    private static final int SID_BYTES = 16;
    /** HS512 requires a key of at least 512 bits / 64 bytes. */
    private static final int MIN_SECRET_BYTES = 64;

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final EnvironmentSetting env;
    private final CacheService cache;
    private final Clock clock;
    private final SecureRandom rng = new SecureRandom();
    private volatile Key signingKey;

    /**
     * Session metadata. Field names are part of the cache format; add fields rather than
     * renaming them so sessions created by an older build keep deserialising.
     */
    record StoredSession(
            String userId,
            String role,
            String email,
            String deviceFingerprint,
            String userAgent,
            String ip,
            long createdAt,
            long lastUsedAt,
            String tokenHash
    ) {}

    @Autowired
    public TokenServiceImpl(EnvironmentSetting env, CacheService cache) {
        this(env, cache, Clock.systemUTC());
    }

    TokenServiceImpl(EnvironmentSetting env, CacheService cache, Clock clock) {
        this.env = env;
        this.cache = cache;
        this.clock = clock;
    }

    /**
     * Validates JWT secret strength at startup so a misconfigured deployment fails fast
     * instead of silently signing tokens with a weak key.
     */
    @PostConstruct
    void validateJwtSecret() {
        this.signingKey = buildSigningKey();
    }

    private Key buildSigningKey() {
        String secret = env.getSecurity().getJwt().getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT secret is not configured. Set the JWT_SECRET environment variable to a "
                            + "BASE64-encoded value of at least " + MIN_SECRET_BYTES + " bytes "
                            + "(e.g. `openssl rand -base64 64`).");
        }

        byte[] keyBytes;
        try {
            keyBytes = Decoders.BASE64.decode(secret);
        } catch (DecodingException | IllegalArgumentException ignored) {
            // Allow a raw (non-BASE64) value as long as it has enough entropy. Useful for
            // dev environments where operators paste a long random string directly.
            keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        }

        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT secret is too short (" + keyBytes.length + " bytes); HS512 requires at "
                            + "least " + MIN_SECRET_BYTES + " bytes. Generate a stronger secret with "
                            + "`openssl rand -base64 64`.");
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }

    // ---------------------------------------------------------------- access tokens

    @Override
    public UUID getUserIdFromToken(HttpServletRequest request) {
        String token = request.getHeader("Authorization");
        if (token == null || !token.startsWith("Bearer ")) {
            throw new IllegalArgumentException("Token is missing or improperly formatted");
        }
        String tokenWithoutBearer = token.substring(7);
        return UUID.fromString(getClaimFromToken(tokenWithoutBearer, Claims::getSubject));
    }

    @Override
    public <T> T getClaimFromToken(String token, Function<Claims, T> claimsResolver) {
        Claims claims = getAllClaimsFromToken(token);
        return claimsResolver.apply(claims);
    }

    @Override
    public Authentication getAuthentication(String token) {
        return toAuthentication(getAllClaimsFromToken(token));
    }

    @Override
    public Authentication authenticateAccessToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return null;
        Claims claims = getAllClaimsFromToken(rawToken);
        if (isAccessTokenBlacklisted(rawToken)) return null;

        String sid = claims.get(SID_CLAIM, String.class);
        if (sid != null && !sid.isBlank()) {
            if (cache.exists(SESSION_REVOKED_PREFIX + sid)) return null;
        } else if (isBeforeWatermark(claims)) {
            return null;
        }
        return toAuthentication(claims);
    }

    private boolean isBeforeWatermark(Claims claims) {
        String raw = cache.get(USER_NOT_BEFORE_PREFIX + claims.getSubject());
        if (raw == null) return false;
        Date issuedAt = claims.getIssuedAt();
        if (issuedAt == null) return true;
        try {
            // JWT iat has second precision. A token minted in the same second as the
            // revocation is rejected: sid-less tokens are legacy, so erring towards
            // revocation costs nothing.
            return issuedAt.getTime() / 1000 <= Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return true;
        }
    }

    private static Authentication toAuthentication(Claims claims) {
        UUID userId = UUID.fromString(claims.getSubject());
        String role = claims.get("role", String.class);

        Collection<GrantedAuthority> authorities = new ArrayList<>();
        if (role != null) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
        }
        return new UsernamePasswordAuthenticationToken(userId, null, authorities);
    }

    private Key getSigningKey() {
        Key key = this.signingKey;
        if (key == null) {
            // Defensive: should only happen if a caller invokes getSigningKey() before
            // Spring runs @PostConstruct (e.g. from another bean's constructor). Build
            // on demand so we still fail fast on a weak/missing secret.
            key = buildSigningKey();
            this.signingKey = key;
        }
        return key;
    }

    private Claims getAllClaimsFromToken(String token) {
        // requireIssuer rejects tokens minted by any other service that happens to share
        // the signing key (defense-in-depth against key compromise across deployments).
        return Jwts.parserBuilder()
                .setSigningKey(getSigningKey())
                .requireIssuer(env.getSecurity().getJwt().getIssuer())
                .setClock(() -> Date.from(clock.instant()))
                .build()
                .parseClaimsJws(token)
                .getBody();
    }

    @Override
    public String generateAccessToken(UUID userId, String role, String email) {
        return generateAccessToken(userId, role, email, null);
    }

    @Override
    public String generateAccessToken(UUID userId, String role, String email, String sid) {
        long ttlMs = accessTtlSeconds() * 1000L;
        long now = clock.millis();
        var builder = Jwts.builder()
                .setIssuer(env.getSecurity().getJwt().getIssuer())
                .setSubject(userId.toString())
                .claim("role", role)
                .claim("email", email)
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + ttlMs));
        if (sid != null) {
            builder.claim(SID_CLAIM, sid);
        }
        return builder.signWith(getSigningKey(), SignatureAlgorithm.HS512).compact();
    }

    @Override
    public long getAccessTokenExpiresInSeconds() {
        return accessTtlSeconds();
    }

    // ---------------------------------------------------------------- sessions

    @Override
    public IssuedSession startSession(UUID userId, String role, String email, SessionClient client) {
        SessionClient c = client != null ? client : SessionClient.UNKNOWN;
        String sid = randomToken(SID_BYTES);
        String refreshToken = randomToken(REFRESH_TOKEN_BYTES);
        long now = clock.millis();

        StoredSession session = new StoredSession(
                userId.toString(), nullToEmpty(role), nullToEmpty(email),
                c.deviceFingerprint(), c.userAgent(), c.ip(),
                now, now, TokenHashing.sha256(refreshToken));
        writeSession(sid, session, refreshToken);

        String accessToken = generateAccessToken(userId, role, email, sid);
        return new IssuedSession(sid, accessToken, refreshToken, accessTtlSeconds());
    }

    @Override
    public String generateRefreshToken(UUID userId, String role, String email) {
        return startSession(userId, role, email, SessionClient.UNKNOWN).refreshToken();
    }

    @Override
    public Map<String, Object> generateTokenPair(UUID userId, String role, String email) {
        IssuedSession issued = startSession(userId, role, email, SessionClient.UNKNOWN);
        Map<String, Object> tokens = new HashMap<>();
        tokens.put("accessToken", issued.accessToken());
        tokens.put("refreshToken", issued.refreshToken());
        tokens.put("sid", issued.sid());
        tokens.put("tokenType", "Bearer");
        tokens.put("expiresIn", issued.accessTokenExpiresInSeconds());
        return tokens;
    }

    @Override
    public ConsumeResult consumeRefreshToken(String token) {
        if (token == null || token.isBlank()) return ConsumeResult.INVALID;
        String hash = TokenHashing.sha256(token);

        // GETDEL is the single-use gate: exactly one concurrent caller receives the sid.
        String sid = cache.getAndDelete(REFRESH_TOKEN_PREFIX + hash);
        if (sid != null) {
            StoredSession session = readSession(sid);
            RefreshTokenPayload payload = session != null && !isRevoked(sid) ? toPayload(sid, session) : null;
            if (payload == null) {
                // The session was revoked between issuing this token and now.
                return ConsumeResult.INVALID;
            }
            cache.set(REFRESH_SPENT_PREFIX + hash, sid + "|" + clock.millis(), refreshTtlSeconds());
            return new ConsumeResult(ConsumeStatus.VALID, payload);
        }

        String spent = cache.get(REFRESH_SPENT_PREFIX + hash);
        if (spent == null) return ConsumeResult.INVALID;

        int sep = spent.lastIndexOf('|');
        String spentSid = sep > 0 ? spent.substring(0, sep) : spent;
        long spentAt;
        try {
            spentAt = sep > 0 ? Long.parseLong(spent.substring(sep + 1)) : 0L;
        } catch (NumberFormatException e) {
            spentAt = 0L;
        }

        long graceMs = env.getSecurity().getJwt().getRefreshReuseGraceSeconds() * 1000L;
        if (clock.millis() - spentAt <= graceMs) {
            // Two requests carried the same cookie at nearly the same time (a retry or two
            // tabs). Reject the loser but keep the session: the winner already rotated it.
            return ConsumeResult.INVALID;
        }

        StoredSession session = readSession(spentSid);
        RefreshTokenPayload payload = session != null ? toPayload(spentSid, session) : null;
        log.warn("Refresh token reuse detected; revoking session family");
        revokeSession(spentSid);
        return new ConsumeResult(ConsumeStatus.REUSED, payload);
    }

    @Override
    public String continueSession(String sid, String role, String email) {
        StoredSession current = readSession(sid);
        if (current == null || isRevoked(sid)) return null;

        String refreshToken = randomToken(REFRESH_TOKEN_BYTES);
        StoredSession next = new StoredSession(
                current.userId(), nullToEmpty(role), nullToEmpty(email),
                current.deviceFingerprint(), current.userAgent(), current.ip(),
                current.createdAt(), clock.millis(), TokenHashing.sha256(refreshToken));
        writeSession(sid, next, refreshToken);

        // A concurrent revokeSession (e.g. reuse detected on an older token) may have run
        // between the read above and the write. It sets the revoked marker before deleting
        // anything, so either it sees and deletes what we just wrote, or we see its marker
        // here and undo the write. The session can never be resurrected.
        if (isRevoked(sid)) {
            cache.delete(REFRESH_TOKEN_PREFIX + next.tokenHash());
            cache.delete(REFRESH_SESSION_PREFIX + sid);
            cache.setRemove(REFRESH_USER_SET_PREFIX + current.userId(), sid);
            return null;
        }
        return refreshToken;
    }

    private boolean isRevoked(String sid) {
        return cache.exists(SESSION_REVOKED_PREFIX + sid);
    }

    @Override
    public void revokeRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) return;
        String sid = cache.getAndDelete(REFRESH_TOKEN_PREFIX + TokenHashing.sha256(refreshToken));
        if (sid != null) {
            revokeSession(sid);
        }
    }

    @Override
    public void revokeSession(String sid) {
        if (sid == null || sid.isBlank()) return;
        // Marker first: a continueSession racing with this revocation re-checks it after
        // writing, so it cannot leave a recreated session behind. The marker also makes
        // access tokens minted for the sid stop working immediately rather than at expiry.
        // It outlives the refresh TTL so no stray record of this sid can ever refresh again.
        cache.set(SESSION_REVOKED_PREFIX + sid, "1", Math.max(accessTtlSeconds(), refreshTtlSeconds()));
        String raw = cache.getAndDelete(REFRESH_SESSION_PREFIX + sid);
        StoredSession session = parseSession(raw);
        if (session != null) {
            if (session.tokenHash() != null) {
                cache.delete(REFRESH_TOKEN_PREFIX + session.tokenHash());
            }
            cache.setRemove(REFRESH_USER_SET_PREFIX + session.userId(), sid);
        }
    }

    @Override
    public void revokeAllSessions(UUID userId, String exceptSid) {
        Set<String> sids = cache.setMembers(REFRESH_USER_SET_PREFIX + userId);
        for (String sid : sids) {
            if (!sid.equals(exceptSid)) {
                revokeSession(sid);
            }
        }
        if (exceptSid == null) {
            cache.delete(REFRESH_USER_SET_PREFIX + userId);
        }
        // Always reject sid-less (legacy) access tokens issued so far, including when the
        // caller's session is kept: tokens that carry a sid are exempt from the watermark,
        // so the kept session's tokens keep working.
        cache.set(USER_NOT_BEFORE_PREFIX + userId,
                Long.toString(clock.millis() / 1000), accessTtlSeconds());
    }

    @Override
    public void revokeAllRefreshTokensForUser(UUID userId) {
        revokeAllSessions(userId, null);
    }

    @Override
    public List<SessionInfo> listSessions(UUID userId) {
        List<SessionInfo> sessions = new ArrayList<>();
        for (String sid : cache.setMembers(REFRESH_USER_SET_PREFIX + userId)) {
            StoredSession s = readSession(sid);
            if (s == null || !userId.toString().equals(s.userId())) {
                continue; // expired or revoked; the set entry is stale
            }
            sessions.add(new SessionInfo(sid, s.userAgent(), s.ip(), s.deviceFingerprint(),
                    java.time.Instant.ofEpochMilli(s.createdAt()),
                    java.time.Instant.ofEpochMilli(s.lastUsedAt())));
        }
        sessions.sort(Comparator.comparing(SessionInfo::lastUsedAt).reversed());
        return sessions;
    }

    @Override
    public boolean revokeSessionOwnedBy(UUID userId, String sid) {
        if (sid == null || sid.isBlank()) return false;
        StoredSession s = readSession(sid);
        if (s == null || !userId.toString().equals(s.userId())) return false;
        revokeSession(sid);
        return true;
    }

    @Override
    public void revokeSessionsForDevice(UUID userId, String deviceFingerprint) {
        if (deviceFingerprint == null) return;
        for (SessionInfo session : listSessions(userId)) {
            if (deviceFingerprint.equals(session.deviceFingerprint())) {
                revokeSession(session.sid());
            }
        }
    }

    @Override
    public String sessionIdOf(String accessToken) {
        if (accessToken == null || accessToken.isBlank()) return null;
        try {
            return getAllClaimsFromToken(accessToken).get(SID_CLAIM, String.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- blacklist

    @Override
    public void blacklistAccessToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return;
        // After one access-token TTL the token would have expired anyway.
        cache.set(ACCESS_TOKEN_BLACKLIST_PREFIX + TokenHashing.sha256(rawToken), "1", accessTtlSeconds());
    }

    @Override
    public boolean isAccessTokenBlacklisted(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return false;
        return cache.exists(ACCESS_TOKEN_BLACKLIST_PREFIX + TokenHashing.sha256(rawToken));
    }

    // ---------------------------------------------------------------- helpers

    private void writeSession(String sid, StoredSession session, String refreshToken) {
        long ttl = refreshTtlSeconds();
        cache.set(REFRESH_SESSION_PREFIX + sid, serialize(session), ttl);
        cache.set(REFRESH_TOKEN_PREFIX + TokenHashing.sha256(refreshToken), sid, ttl);
        // The set TTL refreshes on each add, so it lives as long as the newest session.
        cache.setAdd(REFRESH_USER_SET_PREFIX + session.userId(), sid, ttl);
    }

    private StoredSession readSession(String sid) {
        return parseSession(cache.get(REFRESH_SESSION_PREFIX + sid));
    }

    private static StoredSession parseSession(String raw) {
        if (raw == null) return null;
        try {
            return JSON.readValue(raw, StoredSession.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static String serialize(StoredSession session) {
        try {
            return JSON.writeValueAsString(session);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise session", e);
        }
    }

    private static RefreshTokenPayload toPayload(String sid, StoredSession s) {
        try {
            return new RefreshTokenPayload(UUID.fromString(s.userId()), s.role(), s.email(), sid);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private long accessTtlSeconds() {
        return env.getSecurity().getJwt().getAccessTokenTtlSeconds();
    }

    private long refreshTtlSeconds() {
        return env.getSecurity().getJwt().getRefreshTokenTtlSeconds();
    }

    private String randomToken(int bytes) {
        byte[] buf = new byte[bytes];
        rng.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
    }
}
