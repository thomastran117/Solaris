package backend.services.intf.auth;

/**
 * Self-service recovery: resending the email-verification link and resetting a forgotten
 * password. Request methods never reveal whether an account exists. They do nothing for
 * unknown or ineligible emails, and the controller answers 202 either way.
 */
public interface AccountRecoveryService {

    /** Sends a fresh verification link if the email belongs to an account still pending verification. */
    void resendVerification(String email);

    /** Sends a single-use password reset link if the email belongs to an accessible account. */
    void requestPasswordReset(String email);

    /**
     * Redeems a reset link and sets the new password, signing out every session. Throws
     * {@code TOKEN_EXPIRED}, {@code TOKEN_USED} or {@code TOKEN_INVALID} for bad links.
     */
    void resetPassword(String token, String newPassword);
}
