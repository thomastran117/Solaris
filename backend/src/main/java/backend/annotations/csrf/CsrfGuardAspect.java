package backend.annotations.csrf;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.CsrfRejectedException;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

@Aspect
@Component
public class CsrfGuardAspect {

    private final EnvironmentSetting env;

    public CsrfGuardAspect(EnvironmentSetting env) {
        this.env = env;
    }

    @Before("@annotation(backend.annotations.csrf.CsrfGuarded)")
    public void enforce() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return; // not an HTTP request (e.g. a direct call from a unit test)
        }
        check(attrs.getRequest(), env.getCors().getAllowedOrigins());
    }

    static void check(HttpServletRequest request, List<String> allowedOrigins) {
        String marker = request.getHeader(CsrfGuarded.REQUIRED_HEADER);
        if (!CsrfGuarded.REQUIRED_VALUE.equalsIgnoreCase(marker)) {
            throw new CsrfRejectedException("Missing " + CsrfGuarded.REQUIRED_HEADER + " header.");
        }

        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if ("cross-site".equalsIgnoreCase(fetchSite)) {
            throw new CsrfRejectedException("Cross-site request.");
        }

        String origin = request.getHeader("Origin");
        if (origin != null && !allowedOrigins.contains(stripTrailingSlash(origin))) {
            throw new CsrfRejectedException("Origin not allowed.");
        }
    }

    private static String stripTrailingSlash(String origin) {
        return origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
    }
}
