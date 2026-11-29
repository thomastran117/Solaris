package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.TokenInvalidException;
import backend.exceptions.http.TokenUsedException;
import backend.models.core.User;
import backend.models.enums.UserStatus;
import backend.services.intf.AuthAuditLogger;
import backend.services.intf.auth.EmailVerificationService;
import backend.services.intf.auth.OneTimeTokenService;
import backend.services.intf.auth.UserService;
import backend.services.intf.support.EmailService;
import backend.testutil.InMemoryCacheService;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AccountRecoveryServiceImplTest {

    private static final UUID USER_ID = TestIds.uuid(1);

    private UserService userService;
    private EmailVerificationService emailVerificationService;
    private OneTimeTokenServiceImpl oneTimeTokens;
    private EmailService emailService;
    private AuthAuditLogger audit;
    private AccountRecoveryServiceImpl service;

    @BeforeEach
    void setUp() {
        userService = mock(UserService.class);
        emailVerificationService = mock(EmailVerificationService.class);
        oneTimeTokens = new OneTimeTokenServiceImpl(new InMemoryCacheService());
        emailService = mock(EmailService.class);
        audit = mock(AuthAuditLogger.class);
        EnvironmentSetting env = mock(EnvironmentSetting.class);
        EnvironmentSetting.Email email = mock(EnvironmentSetting.Email.class);
        when(env.getEmail()).thenReturn(email);
        when(email.getPasswordResetTokenTtlSeconds()).thenReturn(1800L);
        service = new AccountRecoveryServiceImpl(userService, emailVerificationService, oneTimeTokens,
                emailService, env, audit);
    }

    private User user(UserStatus status) {
        User u = new User();
        u.setId(USER_ID);
        u.setEmail("sam@example.test");
        u.setStatus(status);
        when(userService.findByEmail("sam@example.test")).thenReturn(Optional.of(u));
        return u;
    }

    // ─── resendVerification ──────────────────────────────────────────────────

    @Test
    void resend_forAPendingAccount_sendsANewLink() {
        user(UserStatus.PENDING_VERIFICATION);
        service.resendVerification("sam@example.test");
        verify(emailVerificationService).initiateVerification(USER_ID, "sam@example.test");
    }

    @Test
    void resend_forUnknownOrAlreadyVerified_doesNothingVisible() {
        service.resendVerification("nobody@example.test");
        user(UserStatus.ACTIVE);
        service.resendVerification("sam@example.test");
        verifyNoInteractions(emailVerificationService);
    }

    // ─── requestPasswordReset ────────────────────────────────────────────────

    @Test
    void reset_forAnAccessibleAccount_emailsAWorkingLink() {
        user(UserStatus.ACTIVE);

        service.requestPasswordReset("sam@example.test");

        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPasswordResetEmail(eq("sam@example.test"), token.capture(), eq(30L));
        assertEquals(USER_ID.toString(), oneTimeTokens.consume(OneTimeTokenService.PASSWORD_RESET, token.getValue()));
    }

    @Test
    void reset_forAnUnknownEmail_sendsNothing() {
        service.requestPasswordReset("nobody@example.test");
        verifyNoInteractions(emailService);
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"SUSPENDED", "DELETED", "PENDING_VERIFICATION"})
    void reset_forInaccessibleAccounts_sendsNothing(UserStatus status) {
        user(status);
        service.requestPasswordReset("sam@example.test");
        verifyNoInteractions(emailService);
    }

    // ─── resetPassword ───────────────────────────────────────────────────────

    @Test
    void resetPassword_withAValidLink_setsThePassword_once() {
        String token = oneTimeTokens.issue(OneTimeTokenService.PASSWORD_RESET, USER_ID.toString(), 1800);

        service.resetPassword(token, "N3w-pass!");

        verify(userService).resetPassword(USER_ID, "N3w-pass!");
        assertThrows(TokenUsedException.class, () -> service.resetPassword(token, "Again-1!x"));
    }

    @Test
    void resetPassword_withAVerificationToken_isInvalid() {
        String token = oneTimeTokens.issue(OneTimeTokenService.EMAIL_VERIFICATION, USER_ID.toString(), 1800);

        assertThrows(TokenInvalidException.class, () -> service.resetPassword(token, "N3w-pass!"));
        verify(userService, never()).resetPassword(any(), any());
    }
}
