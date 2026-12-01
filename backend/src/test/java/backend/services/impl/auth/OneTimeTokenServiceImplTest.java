package backend.services.impl.auth;

import backend.exceptions.http.TokenExpiredException;
import backend.exceptions.http.TokenInvalidException;
import backend.exceptions.http.TokenUsedException;
import backend.services.intf.auth.OneTimeTokenService;
import backend.testutil.InMemoryCacheService;
import backend.testutil.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class OneTimeTokenServiceImplTest {

    private static final String PURPOSE = OneTimeTokenService.PASSWORD_RESET;

    private MutableClock clock;
    private InMemoryCacheService cache;
    private OneTimeTokenServiceImpl service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.now());
        cache = new InMemoryCacheService(clock);
        service = new OneTimeTokenServiceImpl(cache);
    }

    @Test
    void issuedToken_redeemsToItsSubjectOnce() {
        String token = service.issue(PURPOSE, "user-1", 600);

        assertEquals("user-1", service.consume(PURPOSE, token));
        TokenUsedException used = assertThrows(TokenUsedException.class, () -> service.consume(PURPOSE, token));
        assertEquals("TOKEN_USED", used.errorCode());
        assertEquals(400, used.getStatus().value());
    }

    @Test
    void tokensAreRandomUrlSafe_andNeverStoredRaw() {
        String a = service.issue(PURPOSE, "s", 600);
        String b = service.issue(PURPOSE, "s", 600);

        assertNotEquals(a, b);
        assertTrue(a.matches("[A-Za-z0-9_-]{43}"));
        for (String key : cache.keys()) {
            assertFalse(key.contains(a) || key.contains(b), "raw token in key " + key);
        }
    }

    @Test
    void afterItsLifetime_theTokenIsExpired_notInvalid() {
        String token = service.issue(PURPOSE, "user-1", 600);
        clock.advance(Duration.ofSeconds(601));

        TokenExpiredException expired = assertThrows(TokenExpiredException.class, () -> service.consume(PURPOSE, token));
        assertEquals("TOKEN_EXPIRED", expired.errorCode());
    }

    @Test
    void theExplanationIsForgottenAfterTheRetentionPeriod() {
        String token = service.issue(PURPOSE, "user-1", 600);
        clock.advance(Duration.ofSeconds(600 + OneTimeTokenServiceImpl.STATUS_RETENTION_SECONDS + 1));

        assertThrows(TokenInvalidException.class, () -> service.consume(PURPOSE, token));
    }

    @Test
    void aTokenOfOnePurposeCannotBeRedeemedForAnother() {
        String token = service.issue(OneTimeTokenService.EMAIL_VERIFICATION, "user-1", 600);

        assertThrows(TokenInvalidException.class, () -> service.consume(OneTimeTokenService.PASSWORD_RESET, token));
        // …and it is still good for its own purpose.
        assertEquals("user-1", service.consume(OneTimeTokenService.EMAIL_VERIFICATION, token));
    }

    @Test
    void unknownBlankNullOrOversizedTokens_areInvalid() {
        TokenInvalidException invalid = assertThrows(TokenInvalidException.class, () -> service.consume(PURPOSE, "never"));
        assertEquals("TOKEN_INVALID", invalid.errorCode());
        assertThrows(TokenInvalidException.class, () -> service.consume(PURPOSE, null));
        assertThrows(TokenInvalidException.class, () -> service.consume(PURPOSE, ""));
        assertThrows(TokenInvalidException.class, () -> service.consume(PURPOSE, "x".repeat(257)));
    }

    @Test
    void nullSubject_isRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.issue(PURPOSE, null, 600));
    }
}
