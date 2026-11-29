package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.services.intf.CacheService;
import backend.services.intf.auth.TokenService;
import backend.services.intf.auth.TokenService.ConsumeResult;
import backend.services.intf.auth.TokenService.ConsumeStatus;
import backend.services.intf.auth.TokenService.IssuedSession;
import backend.services.intf.auth.TokenService.SessionClient;
import backend.testutil.InMemoryCacheService;
import backend.testutil.MutableClock;
import backend.testutil.TestIds;
import backend.utilities.TokenHashing;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.security.Key;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TokenServiceImplTest {

    // 88 'A' characters: valid standard Base64 that decodes to 66 zero-bytes (≥ 64 required for HS512).
    private static final String TEST_SECRET =
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    private static final String TEST_ISSUER = "shopwave-api";
    private static final long ACCESS_TTL = 900L;
    private static final long REFRESH_TTL = 604800L;
    private static final long GRACE = 10L;
    private static final UUID USER = TestIds.uuid(1);
    private static final SessionClient CLIENT = new SessionClient("fp-1", "Mozilla/5.0", "203.0.113.9");

    private EnvironmentSetting env;
    private EnvironmentSetting.Security.Jwt jwt;
    private MutableClock clock;
    private InMemoryCacheService cache;
    private TokenServiceImpl service;

    @BeforeEach
    void setUp() {
        env = mock(EnvironmentSetting.class);
        EnvironmentSetting.Security security = mock(EnvironmentSetting.Security.class);
        jwt = mock(EnvironmentSetting.Security.Jwt.class);

        when(env.getSecurity()).thenReturn(security);
        when(security.getJwt()).thenReturn(jwt);
        when(jwt.getSecret()).thenReturn(TEST_SECRET);
        when(jwt.getIssuer()).thenReturn(TEST_ISSUER);
        when(jwt.getAccessTokenTtlSeconds()).thenReturn(ACCESS_TTL);
        when(jwt.getRefreshTokenTtlSeconds()).thenReturn(REFRESH_TTL);
        when(jwt.getRefreshReuseGraceSeconds()).thenReturn(GRACE);

        clock = new MutableClock(Instant.now());
        cache = new InMemoryCacheService(clock);
        service = new TokenServiceImpl(env, cache, clock);
        // @PostConstruct is not called in plain unit tests — invoke manually
        service.validateJwtSecret();
    }

    // ─── access tokens ───────────────────────────────────────────────────────

    @Nested
    class AccessTokens {

        @Test
        void containsSubjectRoleEmailAndIssuer() {
            String token = service.generateAccessToken(USER, "USER", "u@test.com");

            assertEquals(USER, UUID.fromString(service.getClaimFromToken(token, Claims::getSubject)));
            assertEquals("USER", service.getClaimFromToken(token, c -> c.get("role", String.class)));
            assertEquals("u@test.com", service.getClaimFromToken(token, c -> c.get("email", String.class)));
            assertEquals(TEST_ISSUER, service.getClaimFromToken(token, Claims::getIssuer));
            assertNull(service.getClaimFromToken(token, c -> c.get(TokenService.SID_CLAIM, String.class)));
        }

        @Test
        void sessionTokensCarryTheSid() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);

            assertEquals(s.sid(), service.getClaimFromToken(s.accessToken(), c -> c.get(TokenService.SID_CLAIM, String.class)));
            assertEquals(ACCESS_TTL, s.accessTokenExpiresInSeconds());
        }

        @Test
        void getAuthentication_extractsUserIdAsSubjectAndRole() {
            UUID userId = TestIds.uuid(9);
            String token = service.generateAccessToken(userId, "ADMIN", "a@test.com");

            Authentication auth = service.getAuthentication(token);

            assertInstanceOf(UsernamePasswordAuthenticationToken.class, auth);
            assertEquals(userId, auth.getPrincipal());
            assertTrue(auth.getAuthorities().contains(new SimpleGrantedAuthority("ROLE_ADMIN")));
        }

        @Test
        void wrongIssuer_throws() {
            String token = signed(Jwts.builder().setIssuer("attacker-service"));
            assertThrows(JwtException.class, () -> service.getAuthentication(token));
        }

        @Test
        void missingIssuer_throws() {
            String token = signed(Jwts.builder());
            assertThrows(JwtException.class, () -> service.getAuthentication(token));
        }

        @Test
        void expired_throws() {
            String token = service.generateAccessToken(USER, "USER", "u@test.com");
            clock.advance(Duration.ofSeconds(ACCESS_TTL + 1));
            assertThrows(ExpiredJwtException.class, () -> service.authenticateAccessToken(token));
        }

        private String signed(io.jsonwebtoken.JwtBuilder builder) {
            Key key = Keys.hmacShaKeyFor(Decoders.BASE64.decode(TEST_SECRET));
            return builder
                    .setSubject(USER.toString())
                    .setIssuedAt(new Date())
                    .setExpiration(new Date(System.currentTimeMillis() + 900_000L))
                    .signWith(key, SignatureAlgorithm.HS512)
                    .compact();
        }
    }

    // ─── authenticateAccessToken: revocation ─────────────────────────────────

    @Nested
    class Revocation {

        @Test
        void validSessionToken_authenticates() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            Authentication auth = service.authenticateAccessToken(s.accessToken());
            assertNotNull(auth);
            assertEquals(USER, auth.getPrincipal());
        }

        @Test
        void blacklistedToken_isRejected_andStoredHashed() {
            String token = service.generateAccessToken(USER, "USER", "u@test.com");
            service.blacklistAccessToken(token);

            assertTrue(service.isAccessTokenBlacklisted(token));
            assertNull(service.authenticateAccessToken(token));
            assertTrue(cache.exists(TokenServiceImpl.ACCESS_TOKEN_BLACKLIST_PREFIX + TokenHashing.sha256(token)));
            assertNoKeyContains(token);
        }

        @Test
        void blacklist_ignoresNullOrBlank() {
            service.blacklistAccessToken(null);
            service.blacklistAccessToken(" ");
            assertFalse(service.isAccessTokenBlacklisted(null));
            assertTrue(cache.keys().isEmpty());
        }

        @Test
        void revokedSession_rejectsItsAccessTokens_only() {
            IssuedSession a = service.startSession(USER, "USER", "u@test.com", CLIENT);
            IssuedSession b = service.startSession(USER, "USER", "u@test.com", CLIENT);

            service.revokeSession(a.sid());

            assertNull(service.authenticateAccessToken(a.accessToken()));
            assertNotNull(service.authenticateAccessToken(b.accessToken()));
        }

        @Test
        void revokedMarker_outlivesEveryTokenOfTheSession() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.revokeSession(s.sid());
            assertEquals(Math.max(ACCESS_TTL, REFRESH_TTL),
                    cache.getTtlSeconds(TokenServiceImpl.SESSION_REVOKED_PREFIX + s.sid()));
        }

        @Test
        void revokeAll_setsWatermark_rejectingSidlessTokens() {
            String legacy = service.generateAccessToken(USER, "USER", "u@test.com");
            service.revokeAllSessions(USER, null);
            assertNull(service.authenticateAccessToken(legacy));

            // A sid-less token minted after the watermark second is accepted.
            clock.advance(Duration.ofSeconds(1));
            String later = service.generateAccessToken(USER, "USER", "u@test.com");
            assertNotNull(service.authenticateAccessToken(later));
        }

        @Test
        void watermark_doesNotAffectOtherUsers() {
            UUID other = TestIds.uuid(2);
            String token = service.generateAccessToken(other, "USER", "o@test.com");
            service.revokeAllSessions(USER, null);
            assertNotNull(service.authenticateAccessToken(token));
        }

        @Test
        void revokeAll_withExcept_keepsThatSession_butRejectsLegacyTokens() {
            IssuedSession keep = service.startSession(USER, "USER", "u@test.com", CLIENT);
            IssuedSession drop = service.startSession(USER, "USER", "u@test.com", CLIENT);
            String legacy = service.generateAccessToken(USER, "USER", "u@test.com");

            service.revokeAllSessions(USER, keep.sid());

            assertNotNull(service.authenticateAccessToken(keep.accessToken()));
            assertNull(service.authenticateAccessToken(drop.accessToken()));
            // A sid-less token can't be told apart from "other sessions", so it goes too.
            assertNull(service.authenticateAccessToken(legacy));
            assertEquals(ConsumeStatus.VALID, service.consumeRefreshToken(keep.refreshToken()).status());
            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(drop.refreshToken()).status());
        }

        @Test
        void nullOrBlankToken_returnsNull() {
            assertNull(service.authenticateAccessToken(null));
            assertNull(service.authenticateAccessToken(""));
        }
    }

    // ─── sessions and refresh rotation ───────────────────────────────────────

    @Nested
    class Sessions {

        @Test
        void startSession_storesOnlyHashes() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);

            assertNoKeyContains(s.refreshToken());
            assertEquals(s.sid(), cache.get(TokenServiceImpl.REFRESH_TOKEN_PREFIX + TokenHashing.sha256(s.refreshToken())));
            assertEquals(REFRESH_TTL, cache.getTtlSeconds(TokenServiceImpl.REFRESH_SESSION_PREFIX + s.sid()));
            assertTrue(cache.setMembers(TokenServiceImpl.REFRESH_USER_SET_PREFIX + USER).contains(s.sid()));
            String session = cache.get(TokenServiceImpl.REFRESH_SESSION_PREFIX + s.sid());
            assertTrue(session.contains("\"userAgent\":\"Mozilla/5.0\""));
            assertTrue(session.contains("\"deviceFingerprint\":\"fp-1\""));
            assertFalse(session.contains(s.refreshToken()));
        }

        @Test
        void consume_valid_returnsPayloadWithSid() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);

            ConsumeResult r = service.consumeRefreshToken(s.refreshToken());

            assertEquals(ConsumeStatus.VALID, r.status());
            assertEquals(new TokenService.RefreshTokenPayload(USER, "USER", "u@test.com", s.sid()), r.payload());
        }

        @Test
        void consume_usesAtomicGetDelete() {
            CacheService spy = spy(cache);
            TokenServiceImpl svc = new TokenServiceImpl(env, spy, clock);
            svc.validateJwtSecret();
            IssuedSession s = svc.startSession(USER, "USER", "u@test.com", CLIENT);

            svc.consumeRefreshToken(s.refreshToken());

            verify(spy).getAndDelete(TokenServiceImpl.REFRESH_TOKEN_PREFIX + TokenHashing.sha256(s.refreshToken()));
            verify(spy, never()).get(TokenServiceImpl.REFRESH_TOKEN_PREFIX + TokenHashing.sha256(s.refreshToken()));
        }

        @Test
        void consume_unknownNullOrBlank_isInvalid() {
            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken("nope").status());
            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(null).status());
            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(" ").status());
        }

        @Test
        void continueSession_keepsSidAndCreatedAt_rotatesToken() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.consumeRefreshToken(s.refreshToken());
            clock.advance(Duration.ofMinutes(5));

            String next = service.continueSession(s.sid(), "ADMIN", "u@test.com");

            assertNotNull(next);
            assertNotEquals(s.refreshToken(), next);
            ConsumeResult r = service.consumeRefreshToken(next);
            assertEquals(ConsumeStatus.VALID, r.status());
            assertEquals(s.sid(), r.payload().sid());
            assertEquals("ADMIN", r.payload().role());
        }

        @Test
        void continueSession_racingWithRevocation_neverResurrectsTheSession() {
            // Revocation lands between continueSession's read and its write.
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.consumeRefreshToken(s.refreshToken());
            String sessionKey = TokenServiceImpl.REFRESH_SESSION_PREFIX + s.sid();
            InMemoryCacheService racing = new InMemoryCacheService(clock) {
                boolean fired;
                @Override public String get(String key) {
                    String v = cache.get(key);
                    if (!fired && key.equals(sessionKey)) {
                        fired = true;
                        service.revokeSession(s.sid()); // the reuse-detection path
                    }
                    return v;
                }
                @Override public void set(String key, String value, long ttl) { cache.set(key, value, ttl); }
                @Override public boolean exists(String key) { return cache.exists(key); }
                @Override public Boolean delete(String key) { return cache.delete(key); }
                @Override public void setAdd(String k, String m, long ttl) { cache.setAdd(k, m, ttl); }
                @Override public Long setRemove(String k, String... m) { return cache.setRemove(k, m); }
            };
            TokenServiceImpl racer = new TokenServiceImpl(env, racing, clock);
            racer.validateJwtSecret();

            String next = racer.continueSession(s.sid(), "USER", "u@test.com");

            assertNull(next, "a revoked session must not be continued");
            assertNull(cache.get(sessionKey), "the session record must not be recreated");
            assertTrue(cache.keys().stream().noneMatch(k -> k.startsWith(TokenServiceImpl.REFRESH_TOKEN_PREFIX)),
                    "no usable refresh token may remain");
        }

        @Test
        void revokedSid_cannotBeRefreshedEvenIfARecordSurvived() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            // Simulate a stray record: marker set, session and token still present.
            cache.set(TokenServiceImpl.SESSION_REVOKED_PREFIX + s.sid(), "1", REFRESH_TTL);

            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(s.refreshToken()).status());
        }

        @Test
        void continueSession_afterRevoke_returnsNull() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.consumeRefreshToken(s.refreshToken());
            service.revokeSession(s.sid());
            assertNull(service.continueSession(s.sid(), "USER", "u@test.com"));
        }

        @Test
        void replayInsideGraceWindow_isInvalid_andKeepsSession() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.consumeRefreshToken(s.refreshToken());
            String next = service.continueSession(s.sid(), "USER", "u@test.com");
            clock.advance(Duration.ofSeconds(GRACE));

            ConsumeResult replay = service.consumeRefreshToken(s.refreshToken());

            assertEquals(ConsumeStatus.INVALID, replay.status());
            assertEquals(ConsumeStatus.VALID, service.consumeRefreshToken(next).status());
        }

        @Test
        void replayAfterGraceWindow_isReuse_andRevokesTheFamily() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.consumeRefreshToken(s.refreshToken());
            String next = service.continueSession(s.sid(), "USER", "u@test.com");
            clock.advance(Duration.ofSeconds(GRACE + 1));

            ConsumeResult replay = service.consumeRefreshToken(s.refreshToken());

            assertEquals(ConsumeStatus.REUSED, replay.status());
            assertEquals(USER, replay.payload().userId());
            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(next).status(),
                    "the attacker's or victim's newer token dies with the family");
            assertNull(service.authenticateAccessToken(s.accessToken()));
            assertFalse(cache.setMembers(TokenServiceImpl.REFRESH_USER_SET_PREFIX + USER).contains(s.sid()));
        }

        @Test
        void reuseOfOneSession_leavesOtherSessionsAlone() {
            IssuedSession a = service.startSession(USER, "USER", "u@test.com", CLIENT);
            IssuedSession b = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.consumeRefreshToken(a.refreshToken());
            clock.advance(Duration.ofSeconds(GRACE + 1));

            service.consumeRefreshToken(a.refreshToken());

            assertEquals(ConsumeStatus.VALID, service.consumeRefreshToken(b.refreshToken()).status());
        }

        @Test
        void revokeRefreshToken_revokesItsSession() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);

            service.revokeRefreshToken(s.refreshToken());

            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(s.refreshToken()).status());
            assertNull(service.authenticateAccessToken(s.accessToken()));
            assertNull(cache.get(TokenServiceImpl.REFRESH_SESSION_PREFIX + s.sid()));
        }

        @Test
        void revokeRefreshToken_ignoresNullBlankAndUnknown() {
            service.revokeRefreshToken(null);
            service.revokeRefreshToken("");
            service.revokeRefreshToken("unknown");
            assertTrue(cache.keys().isEmpty());
        }

        @Test
        void revokeSession_deletesLiveTokenAndIndex() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);

            service.revokeSession(s.sid());

            assertNull(cache.get(TokenServiceImpl.REFRESH_TOKEN_PREFIX + TokenHashing.sha256(s.refreshToken())));
            assertFalse(cache.setMembers(TokenServiceImpl.REFRESH_USER_SET_PREFIX + USER).contains(s.sid()));
        }

        @Test
        void revokeSession_ignoresNullAndBlank() {
            service.revokeSession(null);
            service.revokeSession("");
            assertTrue(cache.keys().isEmpty());
        }

        @Test
        void revokeAllRefreshTokensForUser_revokesEverySession() {
            IssuedSession a = service.startSession(USER, "USER", "u@test.com", CLIENT);
            IssuedSession b = service.startSession(USER, "USER", "u@test.com", CLIENT);

            service.revokeAllRefreshTokensForUser(USER);

            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(a.refreshToken()).status());
            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(b.refreshToken()).status());
            assertTrue(cache.setMembers(TokenServiceImpl.REFRESH_USER_SET_PREFIX + USER).isEmpty());
        }

        @Test
        void corruptSessionRecord_isInvalid() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            cache.set(TokenServiceImpl.REFRESH_SESSION_PREFIX + s.sid(), "{not json", REFRESH_TTL);
            assertEquals(ConsumeStatus.INVALID, service.consumeRefreshToken(s.refreshToken()).status());
        }

        @Test
        void convenienceGenerators_startSessions() {
            String refresh = service.generateRefreshToken(USER, "USER", "u@test.com");
            assertEquals(ConsumeStatus.VALID, service.consumeRefreshToken(refresh).status());

            Map<String, Object> pair = service.generateTokenPair(USER, "USER", "u@test.com");
            assertEquals("Bearer", pair.get("tokenType"));
            assertEquals(ACCESS_TTL, pair.get("expiresIn"));
            assertNotNull(service.authenticateAccessToken((String) pair.get("accessToken")));
            assertEquals(pair.get("sid"),
                    service.consumeRefreshToken((String) pair.get("refreshToken")).payload().sid());
        }

        @Test
        void startSession_nullClient_isAccepted() {
            IssuedSession s = service.startSession(USER, null, null, null);
            ConsumeResult r = service.consumeRefreshToken(s.refreshToken());
            assertEquals("", r.payload().role());
            assertEquals("", r.payload().email());
        }
    }

    // ─── session listing and targeted revocation ─────────────────────────────

    @Nested
    class Listing {

        @Test
        void listSessions_returnsLiveSessions_mostRecentFirst() {
            IssuedSession older = service.startSession(USER, "USER", "u@test.com", CLIENT);
            clock.advance(Duration.ofMinutes(1));
            IssuedSession newer = service.startSession(USER, "USER", "u@test.com",
                    new SessionClient("fp-2", "Firefox", "198.51.100.7"));
            service.startSession(TestIds.uuid(2), "USER", "o@test.com", CLIENT);

            var sessions = service.listSessions(USER);

            assertEquals(2, sessions.size());
            assertEquals(newer.sid(), sessions.get(0).sid());
            assertEquals("Firefox", sessions.get(0).userAgent());
            assertEquals("198.51.100.7", sessions.get(0).ip());
            assertEquals(older.sid(), sessions.get(1).sid());
        }

        @Test
        void listSessions_skipsRevokedSessions() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            service.revokeSession(s.sid());
            assertTrue(service.listSessions(USER).isEmpty());
        }

        @Test
        void revokeSessionOwnedBy_onlyRevokesTheOwnersSession() {
            IssuedSession mine = service.startSession(USER, "USER", "u@test.com", CLIENT);

            assertFalse(service.revokeSessionOwnedBy(TestIds.uuid(2), mine.sid()));
            assertNotNull(service.authenticateAccessToken(mine.accessToken()));

            assertTrue(service.revokeSessionOwnedBy(USER, mine.sid()));
            assertNull(service.authenticateAccessToken(mine.accessToken()));
            assertFalse(service.revokeSessionOwnedBy(USER, "unknown"));
            assertFalse(service.revokeSessionOwnedBy(USER, null));
        }

        @Test
        void revokeSessionsForDevice_revokesOnlyThatDevicesSessions() {
            IssuedSession laptop = service.startSession(USER, "USER", "u@test.com", CLIENT);
            IssuedSession phone = service.startSession(USER, "USER", "u@test.com",
                    new SessionClient("fp-phone", "Mobile", "203.0.113.10"));

            service.revokeSessionsForDevice(USER, "fp-1");

            assertNull(service.authenticateAccessToken(laptop.accessToken()));
            assertNotNull(service.authenticateAccessToken(phone.accessToken()));
            service.revokeSessionsForDevice(USER, null); // no-op
        }

        @Test
        void sessionIdOf_readsTheSidClaim() {
            IssuedSession s = service.startSession(USER, "USER", "u@test.com", CLIENT);
            assertEquals(s.sid(), service.sessionIdOf(s.accessToken()));
            assertNull(service.sessionIdOf(service.generateAccessToken(USER, "USER", "u@test.com")));
            assertNull(service.sessionIdOf("garbage"));
            assertNull(service.sessionIdOf(null));
        }
    }

    // ─── validateJwtSecret (startup guard) ───────────────────────────────────

    @Test
    void validateJwtSecret_blankSecret_throwsIllegalState() {
        when(jwt.getSecret()).thenReturn("");
        TokenServiceImpl svc = new TokenServiceImpl(env, cache);
        assertThrows(IllegalStateException.class, svc::validateJwtSecret);
    }

    @Test
    void validateJwtSecret_tooShortSecret_throwsIllegalState() {
        // Valid Base64 that decodes to only 16 bytes — too short for HS512
        when(jwt.getSecret()).thenReturn("dGVzdC1zaG9ydA==");
        TokenServiceImpl svc = new TokenServiceImpl(env, cache);
        assertThrows(IllegalStateException.class, svc::validateJwtSecret);
    }

    @Test
    void validateJwtSecret_rawNonBase64Secret_isAccepted() {
        when(jwt.getSecret()).thenReturn("this is not base64 but it is a long enough raw secret value ".repeat(2));
        TokenServiceImpl svc = new TokenServiceImpl(env, cache);
        assertDoesNotThrow(svc::validateJwtSecret);
    }

    private void assertNoKeyContains(String secret) {
        for (String key : cache.keys()) {
            assertFalse(key.contains(secret), "cache key leaks a raw secret: " + key);
        }
        verifyNoSecretInValues(secret);
    }

    private void verifyNoSecretInValues(String secret) {
        for (String key : cache.keys()) {
            String v = cache.get(key);
            if (v != null) assertFalse(v.contains(secret), "cache value leaks a raw secret under " + key);
        }
    }
}
