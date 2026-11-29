package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.TokenExpiredException;
import backend.exceptions.http.TokenInvalidException;
import backend.exceptions.http.TokenUsedException;
import backend.services.intf.support.EmailService;
import backend.testutil.InMemoryCacheService;
import backend.testutil.MutableClock;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class EmailVerificationServiceImplTest {

    private static final long TTL = 86_400L;

    private MutableClock clock;
    private InMemoryCacheService cache;
    private EmailService emailService;
    private EmailVerificationServiceImpl service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.now());
        cache = new InMemoryCacheService(clock);
        emailService = mock(EmailService.class);
        EnvironmentSetting env = mock(EnvironmentSetting.class);
        EnvironmentSetting.Email emailConf = mock(EnvironmentSetting.Email.class);
        when(env.getEmail()).thenReturn(emailConf);
        when(emailConf.getVerificationTokenTtlSeconds()).thenReturn(TTL);
        service = new EmailVerificationServiceImpl(cache, emailService, env, new OneTimeTokenServiceImpl(cache));
    }

    private String sentVerificationToken() {
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendVerificationEmail(eq("user@example.com"), token.capture());
        return token.getValue();
    }

    // ─── initiateVerification ────────────────────────────────────────────────

    @Test
    void initiateVerification_emailsASingleUseToken_storedOnlyHashed() {
        UUID userId = TestIds.uuid(1);

        service.initiateVerification(userId, "user@example.com");

        String token = sentVerificationToken();
        cache.keys().forEach(k -> assertFalse(k.contains(token), "raw token in key " + k));
        assertEquals(userId, service.consumeVerificationToken(token));
    }

    @Test
    void token_isSingleUse_andTheSecondUseSaysSo() {
        service.initiateVerification(TestIds.uuid(1), "user@example.com");
        String token = sentVerificationToken();

        service.consumeVerificationToken(token);

        assertThrows(TokenUsedException.class, () -> service.consumeVerificationToken(token));
    }

    @Test
    void token_afterItsLifetime_isExpired() {
        service.initiateVerification(TestIds.uuid(1), "user@example.com");
        String token = sentVerificationToken();
        clock.advance(Duration.ofSeconds(TTL + 1));

        assertThrows(TokenExpiredException.class, () -> service.consumeVerificationToken(token));
    }

    @Test
    void unknownNullOrBlankToken_isInvalid() {
        assertThrows(TokenInvalidException.class, () -> service.consumeVerificationToken("never-issued"));
        assertThrows(TokenInvalidException.class, () -> service.consumeVerificationToken(null));
        assertThrows(TokenInvalidException.class, () -> service.consumeVerificationToken(" "));
    }

    @Test
    void tokenErrors_areBadRequests_soExistingCallersKeepWorking() {
        // OrderServiceImpl's risk step-up catches RuntimeException; others catch BadRequest.
        assertInstanceOf(BadRequestException.class,
                assertThrows(RuntimeException.class, () -> service.consumeVerificationToken("x")));
    }

    // ─── legacy raw-token links sent before the migration ────────────────────

    @Test
    void legacyRawTokenKey_isStillRedeemedOnce() {
        UUID userId = TestIds.uuid(4);
        cache.set(EmailVerificationServiceImpl.LEGACY_EMAIL_VERIFY_PREFIX + "legacy-uuid", userId.toString(), TTL);

        assertEquals(userId, service.consumeVerificationToken("legacy-uuid"));
        assertThrows(TokenInvalidException.class, () -> service.consumeVerificationToken("legacy-uuid"));
    }

    @Test
    void legacyMalformedSubject_isBadRequest() {
        cache.set(EmailVerificationServiceImpl.LEGACY_EMAIL_VERIFY_PREFIX + "bad", "not-a-uuid", TTL);
        assertThrows(BadRequestException.class, () -> service.consumeVerificationToken("bad"));
    }

    // ─── checkout step-up shares the store ───────────────────────────────────

    @Test
    void initiateCheckoutStepUp_sendsCheckoutEmail_withATokenConsumableForTheSameUser() {
        UUID userId = TestIds.uuid(2);

        service.initiateCheckoutStepUp(userId, "buyer@example.com");

        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendCheckoutVerificationEmail(eq("buyer@example.com"), token.capture());
        verify(emailService, never()).sendVerificationEmail(anyString(), anyString());
        assertEquals(userId, service.consumeVerificationToken(token.getValue()));
    }
}
