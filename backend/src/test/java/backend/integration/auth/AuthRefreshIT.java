package backend.integration.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.User;
import backend.models.enums.UserStatus;
import backend.services.intf.auth.TokenService;
import backend.utilities.TokenHashing;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthRefreshIT extends AbstractIntegrationIT {

    private static final String REFRESH_URL = "/auth/refresh";
    private static final String LOGOUT_URL  = "/auth/logout";
    private static final String PASSWORD    = "Password123!";

    @Autowired private EnvironmentSetting env;

    /**
     * A same-origin browser request as the frontend sends it. The Origin is the first
     * configured frontend origin (CORS_ALLOWED_ORIGINS may be overridden locally).
     */
    private MockHttpServletRequestBuilder browserPost(String url) {
        return post(url)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Sec-Fetch-Site", "same-origin")
                .header("Origin", env.getCors().getAllowedOrigins().get(0));
    }

    private String newSession(User user) {
        return tokenService.generateRefreshToken(user.getId(), user.getRole().name(), user.getEmail());
    }

    // ── Refresh happy path ────────────────────────────────────────────────────

    @Test
    void refresh_validCookie_returns200WithNewAccessToken() throws Exception {
        User user = createActiveUser("refresh@example.com", PASSWORD);

        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", newSession(user))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value(notNullValue()))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").isNumber())
                .andExpect(header().string("Set-Cookie", containsString("refreshToken=")));
    }

    @Test
    void refresh_rotatesToken_oldTokenIsInvalidated() throws Exception {
        User user = createActiveUser("rotate@example.com", PASSWORD);
        String oldToken = newSession(user);

        String newToken = refresh(oldToken);
        assertNotEquals(oldToken, newToken);

        // Reusing the old token must now fail
        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", oldToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refresh_newTokenIsUsable() throws Exception {
        User user = createActiveUser("reuse@example.com", PASSWORD);
        String second = refresh(newSession(user));

        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", second)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value(notNullValue()));
    }

    @Test
    void refresh_keepsTheSessionId_acrossRotation() throws Exception {
        User user = createActiveUser("sid@example.com", PASSWORD);
        TokenService.IssuedSession session = tokenService.startSession(
                user.getId(), user.getRole().name(), user.getEmail(), TokenService.SessionClient.UNKNOWN);

        MvcResult r = mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", session.refreshToken())))
                .andExpect(status().isOk())
                .andReturn();
        String access = objectMapper.readTree(r.getResponse().getContentAsString()).at("/data/accessToken").asText();

        assertEquals(session.sid(), tokenService.getClaimFromToken(access, c -> c.get("sid", String.class)));
    }

    // ── Reuse detection ───────────────────────────────────────────────────────

    @Test
    void refresh_replayInsideGraceWindow_rejectsReplay_butKeepsSession() throws Exception {
        User user = createActiveUser("grace@example.com", PASSWORD);
        String first = newSession(user);
        String second = refresh(first);

        mockMvc.perform(browserPost(REFRESH_URL).cookie(new Cookie("refreshToken", first)))
                .andExpect(status().isUnauthorized());

        // The rotated token is still good: a benign race must not log the user out.
        mockMvc.perform(browserPost(REFRESH_URL).cookie(new Cookie("refreshToken", second)))
                .andExpect(status().isOk());
    }

    @Test
    void refresh_replayAfterGraceWindow_revokesTheWholeSession() throws Exception {
        User user = createActiveUser("theft@example.com", PASSWORD);
        TokenService.IssuedSession session = tokenService.startSession(
                user.getId(), user.getRole().name(), user.getEmail(), TokenService.SessionClient.UNKNOWN);
        String stolen = session.refreshToken();
        String current = refresh(stolen);
        ageSpentMarker(stolen);

        mockMvc.perform(browserPost(REFRESH_URL).cookie(new Cookie("refreshToken", stolen)))
                .andExpect(status().isUnauthorized());

        // Both the replayed and the legitimately rotated token are dead now…
        mockMvc.perform(browserPost(REFRESH_URL).cookie(new Cookie("refreshToken", current)))
                .andExpect(status().isUnauthorized());
        // …and so is every access token minted for the session.
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(session.accessToken())))
                .andExpect(status().isUnauthorized());
    }

    // ── Refresh failure cases ─────────────────────────────────────────────────

    @Test
    void refresh_noCookie_returns401() throws Exception {
        mockMvc.perform(browserPost(REFRESH_URL))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refresh_invalidToken_returns401() throws Exception {
        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", "completely-bogus-token")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refresh_revokedToken_returns401() throws Exception {
        User user = createActiveUser("revoked@example.com", PASSWORD);
        String token = newSession(user);
        tokenService.revokeRefreshToken(token);

        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isUnauthorized());
    }

    // ── CSRF guard ────────────────────────────────────────────────────────────

    @Test
    void refresh_withoutRequestedWithHeader_returns403_andKeepsTheToken() throws Exception {
        User user = createActiveUser("csrf1@example.com", PASSWORD);
        String token = newSession(user);

        mockMvc.perform(post(REFRESH_URL).cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("CSRF_REJECTED"));

        // A rejected request must not consume the single-use token.
        mockMvc.perform(browserPost(REFRESH_URL).cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isOk());
    }

    @Test
    void refresh_crossSite_returns403() throws Exception {
        User user = createActiveUser("csrf2@example.com", PASSWORD);

        mockMvc.perform(post(REFRESH_URL)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .header("Sec-Fetch-Site", "cross-site")
                        .cookie(new Cookie("refreshToken", newSession(user))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("CSRF_REJECTED"));
    }

    @Test
    void refresh_foreignOrigin_returns403() throws Exception {
        User user = createActiveUser("csrf3@example.com", PASSWORD);

        mockMvc.perform(post(REFRESH_URL)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .header("Origin", "https://evil.example")
                        .cookie(new Cookie("refreshToken", newSession(user))))
                .andExpect(status().isForbidden());
    }

    @Test
    void logout_withoutRequestedWithHeader_returns403_andKeepsTheSession() throws Exception {
        User user = createActiveUser("csrf4@example.com", PASSWORD);
        String token = newSession(user);

        mockMvc.perform(post(LOGOUT_URL).cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isForbidden());

        mockMvc.perform(browserPost(REFRESH_URL).cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isOk());
    }

    // ── Logout ────────────────────────────────────────────────────────────────

    @Test
    void logout_validCookie_returns200AndClearsCookie() throws Exception {
        User user = createActiveUser("logout@example.com", PASSWORD);

        mockMvc.perform(browserPost(LOGOUT_URL)
                        .cookie(new Cookie("refreshToken", newSession(user))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.message").isNotEmpty())
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
    }

    @Test
    void logout_revokesToken_subsequentRefreshFails() throws Exception {
        User user = createActiveUser("logout2@example.com", PASSWORD);
        String token = newSession(user);

        mockMvc.perform(browserPost(LOGOUT_URL)
                        .cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isOk());

        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logout_noCookie_stillReturns200() throws Exception {
        mockMvc.perform(browserPost(LOGOUT_URL))
                .andExpect(status().isOk());
    }

    @Test
    void logout_blacklistsAccessToken_subsequentRequestRejected() throws Exception {
        User user = createActiveUser("blacklist@example.com", PASSWORD);
        String accessToken = accessTokenFor(user);

        mockMvc.perform(browserPost(LOGOUT_URL)
                        .header("Authorization", bearer(accessToken))
                        .cookie(new Cookie("refreshToken", newSession(user))))
                .andExpect(status().isOk());

        // Blacklisted access token must be rejected even though it hasn't expired yet.
        mockMvc.perform(get("/auth/hello")
                        .header("Authorization", bearer(accessToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logout_byCookieAlone_revokesThatSessionsAccessTokens_only() throws Exception {
        User user = createActiveUser("logout3@example.com", PASSWORD);
        TokenService.IssuedSession here = tokenService.startSession(
                user.getId(), user.getRole().name(), user.getEmail(), TokenService.SessionClient.UNKNOWN);
        TokenService.IssuedSession elsewhere = tokenService.startSession(
                user.getId(), user.getRole().name(), user.getEmail(), TokenService.SessionClient.UNKNOWN);

        // Another tab may still hold this session's access token without sending it here.
        mockMvc.perform(browserPost(LOGOUT_URL).cookie(new Cookie("refreshToken", here.refreshToken())))
                .andExpect(status().isOk());

        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(here.accessToken())))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(elsewhere.accessToken())))
                .andExpect(status().isOk());
    }

    @Test
    void revokeAllSessions_rejectsOutstandingAccessTokens() throws Exception {
        User user = createActiveUser("revokeall@example.com", PASSWORD);
        TokenService.IssuedSession session = tokenService.startSession(
                user.getId(), user.getRole().name(), user.getEmail(), TokenService.SessionClient.UNKNOWN);
        String legacy = accessTokenFor(user);

        tokenService.revokeAllRefreshTokensForUser(user.getId());

        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(session.accessToken())))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(legacy)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(browserPost(REFRESH_URL).cookie(new Cookie("refreshToken", session.refreshToken())))
                .andExpect(status().isUnauthorized());
    }

    // ── Storage ───────────────────────────────────────────────────────────────

    @Test
    void refreshTokensAreNeverStoredRaw() throws Exception {
        User user = createActiveUser("hashed@example.com", PASSWORD);
        String token = refresh(newSession(user));

        assertFalse(stringRedisTemplate.keys("*" + token + "*").iterator().hasNext());
    }

    // ── Cookie attributes ─────────────────────────────────────────────────────

    @Test
    void refresh_cookieAttributes() throws Exception {
        User user = createActiveUser("cookie-attrs@example.com", PASSWORD);

        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", newSession(user))))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
                // The integration profile uses local-HTTP settings: Lax and not Secure.
                .andExpect(header().string("Set-Cookie", containsString("SameSite=Lax")))
                .andExpect(header().string("Set-Cookie", not(containsString("Secure"))))
                .andExpect(header().string("Set-Cookie", containsString("Path=/")))
                // Max-Age follows app.security.jwt.refresh-token-ttl-seconds.
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=604800")));
    }

    // ── Account state ─────────────────────────────────────────────────────────

    @Test
    void refresh_suspendedUser_returns403_andEndsTheSession() throws Exception {
        User user = createActiveUser("suspended-refresh@example.com", PASSWORD);
        TokenService.IssuedSession session = tokenService.startSession(
                user.getId(), user.getRole().name(), user.getEmail(), TokenService.SessionClient.UNKNOWN);

        user.setStatus(UserStatus.SUSPENDED);
        userRepository.save(user);

        mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", session.refreshToken())))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(session.accessToken())))
                .andExpect(status().isUnauthorized());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Refreshes once and returns the rotated refresh token. */
    private String refresh(String token) throws Exception {
        MvcResult result = mockMvc.perform(browserPost(REFRESH_URL)
                        .cookie(new Cookie("refreshToken", token)))
                .andExpect(status().isOk())
                .andReturn();
        String next = extractRefreshTokenFromCookieHeader(result.getResponse().getHeader("Set-Cookie"));
        assertNotNull(next);
        return next;
    }

    /**
     * Moves a consumed token's spent marker past the reuse grace window, as if the replay
     * arrived well after the legitimate rotation.
     */
    private void ageSpentMarker(String consumedToken) {
        String key = "refresh:spent:" + TokenHashing.sha256(consumedToken);
        String marker = cacheService.get(key);
        assertNotNull(marker, "spent marker should exist after rotation");
        String sid = marker.substring(0, marker.lastIndexOf('|'));
        cacheService.set(key, sid + "|0", 3600);
    }

    private String extractRefreshTokenFromCookieHeader(String setCookieHeader) {
        if (setCookieHeader == null) return null;
        for (String part : setCookieHeader.split(";")) {
            part = part.trim();
            if (part.startsWith("refreshToken=")) {
                return part.substring("refreshToken=".length());
            }
        }
        return null;
    }
}
