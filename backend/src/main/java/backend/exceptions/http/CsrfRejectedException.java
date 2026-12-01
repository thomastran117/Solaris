package backend.exceptions.http;

import org.springframework.http.HttpStatus;

/**
 * A cookie-authenticated request failed the same-origin checks enforced by
 * {@code @CsrfGuarded}. Error code {@code CSRF_REJECTED}.
 */
public class CsrfRejectedException extends AppHttpException {
    private static final HttpStatus DEFAULT_STATUS = HttpStatus.FORBIDDEN;
    private static final String DEFAULT_MESSAGE = "Request rejected";

    public CsrfRejectedException(String detail) {
        super(DEFAULT_STATUS, DEFAULT_MESSAGE, null, detail);
    }
}
