package backend.integration.auth;

import backend.integration.AbstractIntegrationIT;
import backend.models.core.User;
import backend.models.core.UserDevice;
import backend.models.enums.UserStatus;
import backend.services.intf.auth.TokenService;
import backend.services.intf.auth.TokenService.IssuedSession;
import backend.services.intf.auth.TokenService.SessionClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Account recovery and session management (#91): email verification with distinct token
 * outcomes, verification resend, forgot/reset password, password change, and the session
 * list/revoke API. EmailService is mocked in the base class; links are captured from it.
 */
class AuthAccountRecoveryIT extends AbstractIntegrationIT {

    private static final String PASSWORD = "Password123!";
    private static final String NEW_PASSWORD = "N3w-Password!";

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }

    private String emailAndCaptcha(String email) throws Exception {
        return json(Map.of("email", email, "captcha", "test-captcha"));
    }

    // ── Email verification ────────────────────────────────────────────────────

    private String signUpAndCaptureVerificationToken(String email) throws Exception {
        mockMvc.perform(post("/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(signupBody(email, PASSWORD)))
                .andExpect(status().isCreated());
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendVerificationEmail(eq(email), token.capture());
        return token.getValue();
    }

    @Test
    void verifyEmail_tokenInBody_activatesOnce_thenSaysUsed() throws Exception {
        String token = signUpAndCaptureVerificationToken("verify-body@example.com");

        mockMvc.perform(post("/auth/verify").contentType(MediaType.APPLICATION_JSON).content(json(Map.of("token", token))))
                .andExpect(status().isOk());
        assertEquals(UserStatus.ACTIVE,
                userRepository.findByEmail("verify-body@example.com").orElseThrow().getStatus());

        mockMvc.perform(post("/auth/verify").contentType(MediaType.APPLICATION_JSON).content(json(Map.of("token", token))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_USED"));
    }

    @Test
    void verifyEmail_unknownToken_isInvalid() throws Exception {
        mockMvc.perform(post("/auth/verify").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", "never-issued"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    void verificationTokens_areNeverStoredRaw() throws Exception {
        String token = signUpAndCaptureVerificationToken("verify-hash@example.com");
        assertFalse(stringRedisTemplate.keys("*" + token + "*").iterator().hasNext());
    }

    // ── Resend verification ───────────────────────────────────────────────────

    @Test
    void resend_isAlways202_butOnlyEmailsPendingAccounts() throws Exception {
        createPendingUser("resend-pending@example.com", PASSWORD);
        createActiveUser("resend-active@example.com", PASSWORD);
        clearInvocations(emailService);

        for (String email : new String[]{"resend-pending@example.com", "resend-active@example.com", "nobody@example.com"}) {
            mockMvc.perform(post("/auth/verify/resend").contentType(MediaType.APPLICATION_JSON).content(emailAndCaptcha(email)))
                    .andExpect(status().isAccepted());
        }

        verify(emailService).sendVerificationEmail(eq("resend-pending@example.com"), anyString());
        verify(emailService, never()).sendVerificationEmail(eq("resend-active@example.com"), anyString());
        verify(emailService, never()).sendVerificationEmail(eq("nobody@example.com"), anyString());
    }

    // ── Forgot / reset password ───────────────────────────────────────────────

    private String requestResetAndCaptureToken(String email) throws Exception {
        clearInvocations(emailService);
        mockMvc.perform(post("/auth/password/forgot").contentType(MediaType.APPLICATION_JSON).content(emailAndCaptcha(email)))
                .andExpect(status().isAccepted());
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPasswordResetEmail(eq(email), token.capture(), anyLong());
        return token.getValue();
    }

    @Test
    void forgot_unknownEmail_is202_andSendsNothing() throws Exception {
        clearInvocations(emailService);
        mockMvc.perform(post("/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
                        .content(emailAndCaptcha("ghost@example.com")))
                .andExpect(status().isAccepted());
        verify(emailService, never()).sendPasswordResetEmail(anyString(), anyString(), anyLong());
    }

    @Test
    void reset_setsThePassword_signsOutEverywhere_andTheLinkWorksOnce() throws Exception {
        User user = createActiveUser("reset@example.com", PASSWORD);
        registerKnownDevice(user);
        IssuedSession existing = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);
        String token = requestResetAndCaptureToken("reset@example.com");

        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", token, "password", NEW_PASSWORD))))
                .andExpect(status().isOk());

        // Every earlier session is gone…
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(existing.accessToken())))
                .andExpect(status().isUnauthorized());
        // …the new password works and the old one doesn't.
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", TEST_USER_AGENT)
                        .content(loginBody("reset@example.com", NEW_PASSWORD)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", TEST_USER_AGENT)
                        .content(loginBody("reset@example.com", PASSWORD)))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", token, "password", "An0ther-pass!"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_USED"));
    }

    @Test
    void reset_invalidatesEveryOtherOutstandingLink() throws Exception {
        createActiveUser("reset-two@example.com", PASSWORD);
        String older = requestResetAndCaptureToken("reset-two@example.com");
        String newer = requestResetAndCaptureToken("reset-two@example.com");

        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", newer, "password", NEW_PASSWORD))))
                .andExpect(status().isOk());

        // Someone holding the older link can't take the account back.
        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", older, "password", "Att4cker-pass!"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
        assertTrue(passwordEncoder.matches(NEW_PASSWORD,
                userRepository.findByEmail("reset-two@example.com").orElseThrow().getPassword()));
    }

    @Test
    void changingThePassword_invalidatesOutstandingResetLinks() throws Exception {
        User user = createActiveUser("reset-then-change@example.com", PASSWORD);
        String link = requestResetAndCaptureToken("reset-then-change@example.com");

        mockMvc.perform(post("/auth/password/change").header("Authorization", bearer(accessTokenFor(user)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", link, "password", "Att4cker-pass!"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    void changePassword_alsoRevokesLegacyTokensWithoutASession() throws Exception {
        User user = createActiveUser("change-legacy@example.com", PASSWORD);
        IssuedSession here = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);
        String legacy = accessTokenFor(user); // no sid claim

        mockMvc.perform(post("/auth/password/change").header("Authorization", bearer(here.accessToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(legacy)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(here.accessToken())))
                .andExpect(status().isOk());
    }

    @Test
    void reset_withAWeakPassword_isRejected_andKeepsTheLink() throws Exception {
        createActiveUser("reset-weak@example.com", PASSWORD);
        String token = requestResetAndCaptureToken("reset-weak@example.com");

        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", token, "password", "weak"))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", token, "password", NEW_PASSWORD))))
                .andExpect(status().isOk());
    }

    @Test
    void reset_cannotBeRedeemedWithAVerificationToken() throws Exception {
        String verificationToken = signUpAndCaptureVerificationToken("cross-purpose@example.com");

        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("token", verificationToken, "password", NEW_PASSWORD))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    void forgot_forASuspendedAccount_sendsNothing() throws Exception {
        createSuspendedUser("reset-suspended@example.com", PASSWORD);
        clearInvocations(emailService);
        mockMvc.perform(post("/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
                        .content(emailAndCaptcha("reset-suspended@example.com")))
                .andExpect(status().isAccepted());
        verify(emailService, never()).sendPasswordResetEmail(anyString(), anyString(), anyLong());
    }

    // ── Password change ───────────────────────────────────────────────────────

    @Test
    void changePassword_keepsThisSession_andEndsTheOthers() throws Exception {
        User user = createActiveUser("change@example.com", PASSWORD);
        IssuedSession here = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);
        IssuedSession elsewhere = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);

        mockMvc.perform(post("/auth/password/change").header("Authorization", bearer(here.accessToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(here.accessToken())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(elsewhere.accessToken())))
                .andExpect(status().isUnauthorized());
        assertTrue(passwordEncoder.matches(NEW_PASSWORD,
                userRepository.findById(user.getId()).orElseThrow().getPassword()));
    }

    @Test
    void changePassword_wrongCurrentPassword_isRefused() throws Exception {
        User user = createActiveUser("change-wrong@example.com", PASSWORD);

        mockMvc.perform(post("/auth/password/change").header("Authorization", bearer(accessTokenFor(user)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", "Wrong-pass1!", "newPassword", NEW_PASSWORD))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("CURRENT_PASSWORD_INCORRECT"));
    }

    @Test
    void changePassword_requiresSignIn() throws Exception {
        mockMvc.perform(post("/auth/password/change").contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isUnauthorized());
    }

    // ── Sessions ──────────────────────────────────────────────────────────────

    @Test
    void listSessions_showsOnlyTheCallersSessions_andFlagsTheCurrentOne() throws Exception {
        User user = createActiveUser("sessions@example.com", PASSWORD);
        User other = createActiveUser("sessions-other@example.com", PASSWORD);
        IssuedSession current = tokenService.startSession(user.getId(), "USER", user.getEmail(),
                new SessionClient("fp", TEST_USER_AGENT, "203.0.113.5"));
        tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);
        tokenService.startSession(other.getId(), "USER", other.getEmail(), SessionClient.UNKNOWN);

        String body = mockMvc.perform(get("/auth/sessions").header("Authorization", bearer(current.accessToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andReturn().getResponse().getContentAsString();

        JsonNode sessions = objectMapper.readTree(body).get("data");
        long flagged = 0;
        for (JsonNode s : sessions) {
            if (s.get("current").asBoolean()) {
                flagged++;
                assertEquals(current.sid(), s.get("id").asText());
                assertEquals("203.0.113.5", s.get("ipAddress").asText());
            }
        }
        assertEquals(1, flagged);
    }

    @Test
    void revokeSession_ofAnotherUser_is404_andTheirSessionSurvives() throws Exception {
        User user = createActiveUser("revoke-me@example.com", PASSWORD);
        User other = createActiveUser("revoke-other@example.com", PASSWORD);
        IssuedSession theirs = tokenService.startSession(other.getId(), "USER", other.getEmail(), SessionClient.UNKNOWN);

        mockMvc.perform(delete("/auth/sessions/" + theirs.sid()).header("Authorization", bearer(accessTokenFor(user))))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(theirs.accessToken())))
                .andExpect(status().isOk());
    }

    @Test
    void revokeSession_own_signsThatSessionOut() throws Exception {
        User user = createActiveUser("revoke-own@example.com", PASSWORD);
        IssuedSession here = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);
        IssuedSession laptop = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);

        mockMvc.perform(delete("/auth/sessions/" + laptop.sid()).header("Authorization", bearer(here.accessToken())))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(laptop.accessToken())))
                .andExpect(status().isUnauthorized());
        assertEquals(TokenService.ConsumeStatus.INVALID,
                tokenService.consumeRefreshToken(laptop.refreshToken()).status());
    }

    @Test
    void revokeOthers_keepsOnlyTheCallersSession() throws Exception {
        User user = createActiveUser("revoke-others@example.com", PASSWORD);
        IssuedSession here = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);
        IssuedSession a = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);
        IssuedSession b = tokenService.startSession(user.getId(), "USER", user.getEmail(), SessionClient.UNKNOWN);

        mockMvc.perform(post("/auth/sessions/revoke-others").header("Authorization", bearer(here.accessToken())))
                .andExpect(status().isOk());

        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(here.accessToken()))).andExpect(status().isOk());
        for (IssuedSession gone : new IssuedSession[]{a, b}) {
            mockMvc.perform(get("/auth/hello").header("Authorization", bearer(gone.accessToken())))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    void removingATrustedDevice_signsOutItsSessions() throws Exception {
        User user = createActiveUser("device-revoke@example.com", PASSWORD);
        UserDevice device = registerKnownDevice(user);
        IssuedSession onDevice = tokenService.startSession(user.getId(), "USER", user.getEmail(),
                new SessionClient(device.getFingerprint(), TEST_USER_AGENT, "127.0.0.1"));
        IssuedSession elsewhere = tokenService.startSession(user.getId(), "USER", user.getEmail(),
                new SessionClient("another-device", "Other UA", "127.0.0.2"));

        mockMvc.perform(delete("/auth/devices/" + device.getId()).header("Authorization", bearer(elsewhere.accessToken())))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(onDevice.accessToken())))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/auth/hello").header("Authorization", bearer(elsewhere.accessToken())))
                .andExpect(status().isOk());
    }

    @Test
    void sessionEndpoints_requireSignIn() throws Exception {
        mockMvc.perform(get("/auth/sessions")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/auth/sessions/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/auth/sessions/revoke-others")).andExpect(status().isUnauthorized());
    }
}
