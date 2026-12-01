package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.TokenInvalidException;
import backend.services.intf.CacheService;
import backend.services.intf.auth.EmailVerificationService;
import backend.services.intf.auth.OneTimeTokenService;
import backend.services.intf.support.EmailService;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class EmailVerificationServiceImpl implements EmailVerificationService {

    /**
     * Raw-token keys written before tokens moved to {@link OneTimeTokenService}. Links
     * already sent still redeem through this fallback until they expire
     * (EMAIL_VERIFICATION_TTL_SECONDS, one day by default); then it can be removed.
     */
    static final String LEGACY_EMAIL_VERIFY_PREFIX = "email:verify:";

    private final CacheService cache;
    private final EmailService emailService;
    private final EnvironmentSetting env;
    private final OneTimeTokenService oneTimeTokens;

    public EmailVerificationServiceImpl(CacheService cache,
                                        EmailService emailService,
                                        EnvironmentSetting env,
                                        OneTimeTokenService oneTimeTokens) {
        this.cache = cache;
        this.emailService = emailService;
        this.env = env;
        this.oneTimeTokens = oneTimeTokens;
    }

    @Override
    public void initiateVerification(UUID userId, String email) {
        emailService.sendVerificationEmail(email, issueToken(userId));
    }

    @Override
    public void initiateCheckoutStepUp(UUID userId, String email) {
        emailService.sendCheckoutVerificationEmail(email, issueToken(userId));
    }

    private String issueToken(UUID userId) {
        long ttl = env.getEmail().getVerificationTokenTtlSeconds();
        return oneTimeTokens.issue(OneTimeTokenService.EMAIL_VERIFICATION, userId.toString(), ttl);
    }

    @Override
    public UUID consumeVerificationToken(String token) {
        if (token == null || token.isBlank()) {
            throw new TokenInvalidException();
        }
        String subject;
        try {
            subject = oneTimeTokens.consume(OneTimeTokenService.EMAIL_VERIFICATION, token);
        } catch (TokenInvalidException e) {
            subject = cache.getAndDelete(LEGACY_EMAIL_VERIFY_PREFIX + token);
            if (subject == null) throw e;
        }
        try {
            return UUID.fromString(subject);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Malformed verification token.");
        }
    }
}
