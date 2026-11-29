package backend.exceptions.http;

/**
 * A one-time link (email verification, device verification, password reset) was never issued, or was mistyped. Error code {@code TOKEN_INVALID}.
 */
public class TokenInvalidException extends BadRequestException {

    public TokenInvalidException() {
        super("This link is invalid.", "The link is not valid. It may be incomplete or was never issued.");
    }

    @Override
    public String errorCode() {
        return "TOKEN_INVALID";
    }
}
