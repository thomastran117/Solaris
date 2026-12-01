package backend.exceptions.http;

/**
 * A password change was attempted on an account that only signs in through a provider. Error code {@code PASSWORD_NOT_SET}.
 */
public class PasswordNotSetException extends BadRequestException {

    public PasswordNotSetException() {
        super("Your account doesn't have a password yet. Use \"Forgot password\" to set one.", "This account has no password; it signs in with Google, Microsoft or Apple.");
    }

    @Override
    public String errorCode() {
        return "PASSWORD_NOT_SET";
    }
}
