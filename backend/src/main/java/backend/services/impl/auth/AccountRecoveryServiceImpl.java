package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.TokenInvalidException;
import backend.models.core.User;
import backend.models.enums.UserStatus;
import backend.services.intf.AuthAuditLogger;
import backend.services.intf.auth.AccountRecoveryService;
import backend.services.intf.auth.EmailVerificationService;
import backend.services.intf.auth.OneTimeTokenService;
import backend.services.intf.auth.UserService;
import backend.services.intf.support.EmailService;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

@Service
public class AccountRecoveryServiceImpl implements AccountRecoveryService {

    private final UserService userService;
    private final EmailVerificationService emailVerificationService;
    private final OneTimeTokenService oneTimeTokens;
    private final EmailService emailService;
    private final EnvironmentSetting env;
    private final AuthAuditLogger audit;

    public AccountRecoveryServiceImpl(UserService userService,
                                      EmailVerificationService emailVerificationService,
                                      OneTimeTokenService oneTimeTokens,
                                      EmailService emailService,
                                      EnvironmentSetting env,
                                      AuthAuditLogger audit) {
        this.userService = userService;
        this.emailVerificationService = emailVerificationService;
        this.oneTimeTokens = oneTimeTokens;
        this.emailService = emailService;
        this.env = env;
        this.audit = audit;
    }

    @Override
    public void resendVerification(String email) {
        Optional<User> user = userService.findByEmail(email);
        if (user.isEmpty() || user.get().getStatus() != UserStatus.PENDING_VERIFICATION) {
            return; // indistinguishable from success for the caller
        }
        emailVerificationService.initiateVerification(user.get().getId(), user.get().getEmail());
        audit.log(AuthAuditLogger.Event.VERIFICATION_RESENT, user.get().getId().toString(), null);
    }

    @Override
    public void requestPasswordReset(String email) {
        Optional<User> user = userService.findByEmail(email);
        if (user.isEmpty()) return;
        UserStatus status = user.get().getStatus();
        // Suspended and deleted accounts cannot regain access this way; pending accounts
        // must verify first (resetting would otherwise double as email verification).
        if (status != UserStatus.ACTIVE && status != UserStatus.INACTIVE) return;

        long ttl = env.getEmail().getPasswordResetTokenTtlSeconds();
        String token = oneTimeTokens.issue(OneTimeTokenService.PASSWORD_RESET, user.get().getId().toString(), ttl);
        emailService.sendPasswordResetEmail(user.get().getEmail(), token, Math.max(1, ttl / 60));
        audit.log(AuthAuditLogger.Event.PASSWORD_RESET_REQUESTED, user.get().getId().toString(), null);
    }

    @Override
    public void resetPassword(String token, String newPassword) {
        String subject = oneTimeTokens.consume(OneTimeTokenService.PASSWORD_RESET, token);
        UUID userId;
        try {
            userId = UUID.fromString(subject);
        } catch (IllegalArgumentException e) {
            throw new TokenInvalidException();
        }
        userService.resetPassword(userId, newPassword);
    }
}
