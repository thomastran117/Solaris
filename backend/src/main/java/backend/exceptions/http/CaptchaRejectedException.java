package backend.exceptions.http;

/**
 * 400 {@code CAPTCHA_REJECTED}. A captcha token works once, so a client retrying a request whose
 * outcome it never learned can get this while the first attempt is still running.
 */
public class CaptchaRejectedException extends BadRequestException {
    public CaptchaRejectedException() {
        super("Captcha verification failed.");
    }
}
