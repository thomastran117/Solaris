package backend.exceptions.http;

/**
 * The account exists and the password matched, but the email address is not verified yet. Only raised after a successful credential check, so it reveals nothing to a caller without the password. Error code {@code ACCOUNT_PENDING_VERIFICATION}.
 */
public class AccountPendingVerificationException extends ForbiddenException {

    public AccountPendingVerificationException() {
        super("Please verify your email address before signing in.", "Account is pending verification");
    }

    @Override
    public String errorCode() {
        return "ACCOUNT_PENDING_VERIFICATION";
    }
}
