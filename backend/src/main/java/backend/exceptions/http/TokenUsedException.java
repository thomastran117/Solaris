package backend.exceptions.http;

/**
 * A one-time link was already consumed. Links are single-use. Error code {@code TOKEN_USED}.
 */
public class TokenUsedException extends BadRequestException {

    public TokenUsedException() {
        super("This link has already been used.", "The link has already been used.");
    }

    @Override
    public String errorCode() {
        return "TOKEN_USED";
    }
}
