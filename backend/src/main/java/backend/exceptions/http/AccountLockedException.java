package backend.exceptions.http;

/**
 * Login is temporarily locked for this email after too many failed attempts. Error code
 * {@code ACCOUNT_LOCKED}; {@link #getRetryAfterSeconds()} is sent as {@code Retry-After}.
 * Raised before the password is checked, for any email that crossed the failure threshold,
 * so it says nothing about whether the account exists.
 */
public class AccountLockedException extends TooManyRequestException {

    private final long retryAfterSeconds;

    public AccountLockedException(long retryAfterSeconds) {
        super("Too many failed sign-in attempts. Try again later.",
                "Too many failed login attempts. Please try again later.");
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    @Override
    public String errorCode() {
        return "ACCOUNT_LOCKED";
    }
}
