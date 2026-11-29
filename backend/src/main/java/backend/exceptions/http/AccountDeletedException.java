package backend.exceptions.http;

/**
 * The account is deleted. Only raised after a successful credential check or for an existing session. Error code {@code ACCOUNT_DELETED}.
 */
public class AccountDeletedException extends ForbiddenException {

    public AccountDeletedException() {
        super("This account has been deleted.", "Account is deleted");
    }

    @Override
    public String errorCode() {
        return "ACCOUNT_DELETED";
    }
}
