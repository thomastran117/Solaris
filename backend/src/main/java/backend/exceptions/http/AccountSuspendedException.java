package backend.exceptions.http;

/**
 * The account is suspended. Only raised after a successful credential check or for an existing session. Error code {@code ACCOUNT_SUSPENDED}.
 */
public class AccountSuspendedException extends ForbiddenException {

    public AccountSuspendedException() {
        super("This account has been suspended. Contact support for help.", "Account is suspended");
    }

    @Override
    public String errorCode() {
        return "ACCOUNT_SUSPENDED";
    }
}
