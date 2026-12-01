package backend.annotations.csrf;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.CsrfRejectedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CsrfGuardAspectTest {

    private static final List<String> ALLOWED = List.of("http://localhost:3000", "https://shop.example");

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/refresh");
        req.addHeader("X-Requested-With", "XMLHttpRequest");
        return req;
    }

    @Test
    void sameOriginFetch_isAccepted() {
        MockHttpServletRequest req = request();
        req.addHeader("Sec-Fetch-Site", "same-origin");
        req.addHeader("Origin", "http://localhost:3000");
        assertDoesNotThrow(() -> CsrfGuardAspect.check(req, ALLOWED));
    }

    @Test
    void noOriginNoFetchMetadata_isAccepted() {
        // Non-browser clients and older browsers send neither header.
        assertDoesNotThrow(() -> CsrfGuardAspect.check(request(), ALLOWED));
    }

    @Test
    void sameSiteFetch_fromAllowedOrigin_isAccepted() {
        MockHttpServletRequest req = request();
        req.addHeader("Sec-Fetch-Site", "same-site");
        req.addHeader("Origin", "https://shop.example/");
        assertDoesNotThrow(() -> CsrfGuardAspect.check(req, ALLOWED));
    }

    @Test
    void missingMarkerHeader_isRejected() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/refresh");
        CsrfRejectedException ex = assertThrows(CsrfRejectedException.class,
                () -> CsrfGuardAspect.check(req, ALLOWED));
        assertEquals("CSRF_REJECTED", ex.errorCode());
        assertEquals(403, ex.getStatus().value());
    }

    @Test
    void wrongMarkerValue_isRejected() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/refresh");
        req.addHeader("X-Requested-With", "fetch");
        assertThrows(CsrfRejectedException.class, () -> CsrfGuardAspect.check(req, ALLOWED));
    }

    @Test
    void crossSiteFetch_isRejected_evenWithMarker() {
        MockHttpServletRequest req = request();
        req.addHeader("Sec-Fetch-Site", "cross-site");
        assertThrows(CsrfRejectedException.class, () -> CsrfGuardAspect.check(req, ALLOWED));
    }

    @Test
    void foreignOrigin_isRejected() {
        MockHttpServletRequest req = request();
        req.addHeader("Origin", "https://evil.example");
        assertThrows(CsrfRejectedException.class, () -> CsrfGuardAspect.check(req, ALLOWED));
    }

    @Test
    void nullOrigin_isRejected() {
        MockHttpServletRequest req = request();
        req.addHeader("Origin", "null");
        assertThrows(CsrfRejectedException.class, () -> CsrfGuardAspect.check(req, ALLOWED));
    }

    @Test
    void enforce_readsCurrentRequestAndConfiguredOrigins() {
        EnvironmentSetting env = mock(EnvironmentSetting.class);
        EnvironmentSetting.Cors cors = mock(EnvironmentSetting.Cors.class);
        when(env.getCors()).thenReturn(cors);
        when(cors.getAllowedOrigins()).thenReturn(ALLOWED);
        MockHttpServletRequest req = request();
        req.addHeader("Origin", "https://evil.example");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));

        assertThrows(CsrfRejectedException.class, () -> new CsrfGuardAspect(env).enforce());
    }

    @Test
    void enforce_outsideRequest_isNoOp() {
        EnvironmentSetting env = mock(EnvironmentSetting.class);
        assertDoesNotThrow(() -> new CsrfGuardAspect(env).enforce());
        verifyNoInteractions(env);
    }
}
