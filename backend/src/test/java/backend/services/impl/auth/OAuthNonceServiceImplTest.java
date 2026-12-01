package backend.services.impl.auth;

import backend.services.intf.auth.OAuthNonceService.IssuedNonce;
import backend.testutil.InMemoryCacheService;
import backend.testutil.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class OAuthNonceServiceImplTest {

    private MutableClock clock;
    private InMemoryCacheService cache;
    private OAuthNonceServiceImpl service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.now());
        cache = new InMemoryCacheService(clock);
        service = new OAuthNonceServiceImpl(cache);
    }

    @Test
    void issue_returnsRandomNonce_storedOnlyAsHash() {
        IssuedNonce a = service.issue("google");
        IssuedNonce b = service.issue("google");

        assertNotEquals(a.nonce(), b.nonce());
        assertTrue(a.nonce().length() >= 43);
        assertEquals(OAuthNonceServiceImpl.NONCE_TTL_SECONDS, a.expiresInSeconds());
        cache.keys().forEach(k -> assertFalse(k.contains(a.nonce())));
    }

    @Test
    void consume_isSingleUse() {
        String nonce = service.issue("google").nonce();
        assertTrue(service.consume("google", nonce));
        assertFalse(service.consume("google", nonce));
    }

    @Test
    void consume_wrongProvider_failsAndBurnsTheNonce() {
        String nonce = service.issue("google").nonce();
        assertFalse(service.consume("microsoft", nonce));
        assertFalse(service.consume("google", nonce));
    }

    @Test
    void consume_afterExpiry_fails() {
        String nonce = service.issue("microsoft").nonce();
        clock.advance(Duration.ofSeconds(OAuthNonceServiceImpl.NONCE_TTL_SECONDS + 1));
        assertFalse(service.consume("microsoft", nonce));
    }

    @Test
    void consume_rejectsNullBlankOversizedAndUnknown() {
        assertFalse(service.consume("google", null));
        assertFalse(service.consume("google", " "));
        assertFalse(service.consume(null, "x"));
        assertFalse(service.consume("google", "x".repeat(257)));
        assertFalse(service.consume("google", "never-issued"));
    }
}
