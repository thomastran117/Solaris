package backend.exceptions.http;

/**
 * A one-time link was issued but its lifetime ran out before it was used. The client should offer to send a new one. Error code {@code TOKEN_EXPIRED}.
 */
public class TokenExpiredException extends BadRequestException {

    public TokenExpiredException() {
        super("This link has expired.", "The link has expired.");
    }

    @Override
    public String errorCode() {
        return "TOKEN_EXPIRED";
    }
}
