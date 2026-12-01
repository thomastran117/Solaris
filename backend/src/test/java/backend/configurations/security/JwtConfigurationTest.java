package backend.configurations.security;

import backend.services.intf.auth.TokenService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtConfigurationTest {

    private TokenService tokenService;
    private JwtConfiguration filter;
    private FilterChain chain;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        tokenService = mock(TokenService.class);
        filter = new JwtConfiguration(tokenService);
        chain = mock(FilterChain.class);
        response = new MockHttpServletResponse();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest withBearer(String token) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/orders");
        req.addHeader("Authorization", "Bearer " + token);
        return req;
    }

    @Test
    void validToken_setsAuthentication() throws Exception {
        Authentication auth = new UsernamePasswordAuthenticationToken(UUID.randomUUID(), null, List.of());
        when(tokenService.authenticateAccessToken("good")).thenReturn(auth);

        MockHttpServletRequest req = withBearer("good");
        filter.doFilter(req, response, chain);

        verify(chain).doFilter(req, response);
        // The context is captured inside the chain in real requests; here it survives the call.
        assertSame(auth, SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void revokedToken_leavesRequestAnonymous() throws Exception {
        when(tokenService.authenticateAccessToken("revoked")).thenReturn(null);

        filter.doFilter(withBearer("revoked"), response, chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(chain).doFilter(any(), any());
    }

    @Test
    void unparsableToken_leavesRequestAnonymous_andContinues() throws Exception {
        when(tokenService.authenticateAccessToken("junk")).thenThrow(new RuntimeException("bad"));

        filter.doFilter(withBearer("junk"), response, chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(chain).doFilter(any(), any());
    }

    @Test
    void noBearerHeader_skipsTokenService() throws Exception {
        filter.doFilter(new MockHttpServletRequest("GET", "/api/products"), response, chain);

        verifyNoInteractions(tokenService);
        verify(chain).doFilter(any(), any());
    }
}
