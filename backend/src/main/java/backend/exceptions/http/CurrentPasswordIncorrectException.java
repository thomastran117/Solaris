package backend.exceptions.http;

/**
 * A password change supplied the wrong current password. Error code {@code CURRENT_PASSWORD_INCORRECT}.
 */
public class CurrentPasswordIncorrectException extends ForbiddenException {

    public CurrentPasswordIncorrectException() {
        super("Your current password is incorrect.", "Current password is incorrect");
    }

    @Override
    public String errorCode() {
        return "CURRENT_PASSWORD_INCORRECT";
    }
}
