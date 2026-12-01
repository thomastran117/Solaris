package backend.annotations.csrf;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an endpoint that is authenticated by the {@code refreshToken} cookie, not by a
 * Bearer token, so it needs CSRF protection beyond {@code SameSite}. Enforced by
 * {@link CsrfGuardAspect}. A request is accepted only when:
 * <ol>
 *   <li>it carries {@code X-Requested-With: XMLHttpRequest}. A cross-site page cannot add a
 *       custom header without a CORS preflight, and the preflight only succeeds for
 *       {@code CORS_ALLOWED_ORIGINS}. A plain form post cannot set it at all;</li>
 *   <li>{@code Sec-Fetch-Site}, when sent, is not {@code cross-site};</li>
 *   <li>{@code Origin}, when sent, is one of {@code CORS_ALLOWED_ORIGINS}.</li>
 * </ol>
 * Failures return 403 {@code CSRF_REJECTED}.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface CsrfGuarded {
    String REQUIRED_HEADER = "X-Requested-With";
    String REQUIRED_VALUE = "XMLHttpRequest";
}
