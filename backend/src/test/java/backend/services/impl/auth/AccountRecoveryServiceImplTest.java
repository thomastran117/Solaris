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
        u.setPassword("$2a$10$original-hash");
        u.setStatus(status);
        when(userService.findByEmail("sam@example.test")).thenReturn(Optional.of(u));
        when(userService.getUserByID(USER_ID)).thenReturn(u);
        return u;
    }

    private String requestLink() {
        clearInvocations(emailService);
        service.requestPasswordReset("sam@example.test");
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPasswordResetEmail(eq("sam@example.test"), token.capture(), anyLong());
        return token.getValue();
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
        service.resetPassword(token.getValue(), "N3w-pass!");
        verify(userService).resetPassword(USER_ID, "N3w-pass!");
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
        user(UserStatus.ACTIVE);
        String token = requestLink();

        service.resetPassword(token, "N3w-pass!");

        verify(userService).resetPassword(USER_ID, "N3w-pass!");
        assertThrows(TokenUsedException.class, () -> service.resetPassword(token, "Again-1!x"));
    }

    @Test
    void anOlderLink_stopsWorking_onceThePasswordHasChanged() {
        User sam = user(UserStatus.ACTIVE);
        String first = requestLink();
        String second = requestLink();

        service.resetPassword(second, "N3w-pass!");
        sam.setPassword("$2a$10$new-hash"); // what userService.resetPassword persisted

        assertThrows(TokenInvalidException.class, () -> service.resetPassword(first, "Attacker-1!"));
        verify(userService, never()).resetPassword(USER_ID, "Attacker-1!");
    }

    @Test
    void aLinkIssuedForAProviderOnlyAccount_isInvalidAfterAPasswordIsSet() {
        User sam = user(UserStatus.ACTIVE);
        sam.setPassword(null);
        String link = requestLink();
        sam.setPassword("$2a$10$set-elsewhere");

        assertThrows(TokenInvalidException.class, () -> service.resetPassword(link, "N3w-pass!"));
    }

    @Test
    void aLinkWithAnOldStyleSubject_isInvalid() {
        String legacy = oneTimeTokens.issue(OneTimeTokenService.PASSWORD_RESET, USER_ID.toString(), 1800);
        assertThrows(TokenInvalidException.class, () -> service.resetPassword(legacy, "N3w-pass!"));
    }

    @Test
    void resetPassword_withAVerificationToken_isInvalid() {
        user(UserStatus.ACTIVE);
        String token = oneTimeTokens.issue(OneTimeTokenService.EMAIL_VERIFICATION,
                USER_ID + AccountRecoveryServiceImpl.SUBJECT_SEPARATOR
                        + AccountRecoveryServiceImpl.credentialStamp(userService.getUserByID(USER_ID)), 1800);

        assertThrows(TokenInvalidException.class, () -> service.resetPassword(token, "N3w-pass!"));
        verify(userService, never()).resetPassword(any(), any());
    }
}
