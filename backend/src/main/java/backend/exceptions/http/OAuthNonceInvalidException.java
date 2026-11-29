package backend.exceptions.http;

import org.springframework.http.HttpStatus;

/**
 * The verified OAuth ID token's {@code nonce} claim is missing, expired, already used, or was
 * issued for another provider. Error code {@code OAUTH_NONCE_INVALID}. The client should
 * request a new nonce and restart the provider sign-in.
 */
public class OAuthNonceInvalidException extends AppHttpException {
    private static final HttpStatus DEFAULT_STATUS = HttpStatus.UNAUTHORIZED;
    private static final String DEFAULT_MESSAGE = "Sign-in expired. Please try again.";

    public OAuthNonceInvalidException() {
        super(DEFAULT_STATUS, DEFAULT_MESSAGE, null,
                "The sign-in request was not started by this site or has already been used.");
    }

    /** The derived name would be {@code O_AUTH_NONCE_INVALID}. */
    @Override
    public String errorCode() {
        return "OAUTH_NONCE_INVALID";
    }
}
