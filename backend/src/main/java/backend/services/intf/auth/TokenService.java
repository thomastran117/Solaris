package backend.services.intf.auth;

import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;

import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Issues and validates access tokens (short-lived JWTs) and refresh tokens (opaque,
 * single-use, cache-backed).
 *
 * <h2>Session families</h2>
 * Every sign-in starts a <em>session</em> identified by a random {@code sid}. The sid
 * survives refresh-token rotation, is embedded in every access token as the {@code sid}
 * claim, and is the unit of revocation:
 * <ul>
 *   <li>Refresh tokens are stored only as SHA-256 hashes and map to their sid.</li>
 *   <li>A consumed token leaves a "spent" marker. Presenting a spent token again after the
 *       reuse grace window is treated as theft: the whole session is revoked.</li>
 *   <li>Revoking a session marks the sid revoked (for at least the refresh-token TTL), then
 *       deletes its live refresh token. Outstanding access tokens for that session stop
 *       working, and a refresh racing with the revocation cannot recreate the session.</li>
 * </ul>
 */
public interface TokenService {

    /** JWT claim carrying the session id. */
    String SID_CLAIM = "sid";

    UUID getUserIdFromToken(HttpServletRequest request);

    <T> T getClaimFromToken(String token, Function<Claims, T> claimsResolver);

    /**
     * Parses the token and builds an {@link Authentication} without any revocation checks.
     * Request authentication must use {@link #authenticateAccessToken(String)} instead.
     */
    Authentication getAuthentication(String token);

    /**
     * Validates an access token for request authentication: signature, issuer and expiry,
     * then the logout blacklist, the session revocation marker (tokens with a {@code sid})
     * or the per-user not-before watermark (legacy tokens without a {@code sid}).
     *
     * @return the authentication, or {@code null} when the token is revoked
     * @throws RuntimeException when the token cannot be parsed or has expired
     */
    Authentication authenticateAccessToken(String rawToken);

    /** Access token without a session id. Kept for tooling and tests; sign-in uses the sid overload. */
    String generateAccessToken(UUID userId, String role, String email);

    String generateAccessToken(UUID userId, String role, String email, String sid);

    /** Client attributes recorded with a session for display and device binding. */
    record SessionClient(String deviceFingerprint, String userAgent, String ip) {
        public static final SessionClient UNKNOWN = new SessionClient(null, null, null);
    }

    /** Tokens issued when a session starts. */
    record IssuedSession(String sid, String accessToken, String refreshToken, long accessTokenExpiresInSeconds) {}

    /** Starts a new session family and returns its first access/refresh token pair. */
    IssuedSession startSession(UUID userId, String role, String email, SessionClient client);

    /**
     * Starts a new session and returns only its refresh token. Convenience for tests and
     * tooling; equivalent to {@link #startSession} with an unknown client.
     */
    String generateRefreshToken(UUID userId, String role, String email);

    /** Payload stored with a session. */
    record RefreshTokenPayload(UUID userId, String role, String email, String sid) {}

    enum ConsumeStatus { VALID, INVALID, REUSED }

    /**
     * Outcome of consuming a refresh token. {@code payload} is set for {@code VALID}; for
     * {@code REUSED} it carries the user and the (now revoked) session for auditing.
     */
    record ConsumeResult(ConsumeStatus status, RefreshTokenPayload payload) {
        public static final ConsumeResult INVALID = new ConsumeResult(ConsumeStatus.INVALID, null);
    }

    /**
     * Atomically consumes a refresh token (GETDEL). Exactly one concurrent caller receives
     * {@code VALID}. A replay of an already-consumed token inside the reuse grace window is
     * {@code INVALID}; after it, the session is revoked and the result is {@code REUSED}.
     */
    ConsumeResult consumeRefreshToken(String token);

    /**
     * Issues the next refresh token in an existing session after a successful
     * {@link #consumeRefreshToken}. Returns {@code null} if the session was revoked meanwhile.
     */
    String continueSession(String sid, String role, String email);

    Map<String, Object> generateTokenPair(UUID userId, String role, String email);

    long getAccessTokenExpiresInSeconds();

    /** Revokes the session that owns this refresh token (logout). */
    void revokeRefreshToken(String refreshToken);

    /** Revokes one session and its outstanding access tokens. */
    void revokeSession(String sid);

    /**
     * Revokes every session of a user except {@code exceptSid} (may be null), and sets a
     * not-before watermark so sid-less (legacy) access tokens issued so far are rejected
     * too. Tokens that carry a sid are exempt from the watermark, so the kept session works.
     */
    void revokeAllSessions(UUID userId, String exceptSid);

    /** Revokes every session for a user (security reset, role change, suspension). */
    void revokeAllRefreshTokensForUser(UUID userId);

    /** A signed-in session as shown to its owner. {@code sid} is not a credential. */
    record SessionInfo(String sid, String userAgent, String ip, String deviceFingerprint,
                       java.time.Instant createdAt, java.time.Instant lastUsedAt) {}

    /** The user's live sessions, most recently used first. */
    java.util.List<SessionInfo> listSessions(UUID userId);

    /**
     * Revokes {@code sid} only if it belongs to {@code userId}. Returns false (and changes
     * nothing) for another user's or an unknown session, so callers can answer 404.
     */
    boolean revokeSessionOwnedBy(UUID userId, String sid);

    /** Revokes every session of the user that was started from the given device. */
    void revokeSessionsForDevice(UUID userId, String deviceFingerprint);

    /** The {@code sid} claim of an access token, or null when it has none or cannot be read. */
    String sessionIdOf(String accessToken);

    /**
     * Adds the access token to a short-lived blacklist so it cannot be re-used after
     * logout, even within its remaining TTL. Stored as a hash, never the raw token.
     */
    void blacklistAccessToken(String rawToken);

    /** Returns true if this access token has been explicitly revoked via {@link #blacklistAccessToken}. */
    boolean isAccessTokenBlacklisted(String rawToken);
}
