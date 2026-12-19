package backend.integration.auth;

import backend.integration.AbstractIntegrationIT;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #174 — visitors behind the trusted frontend (here 127.0.0.1) have separate rate limits. */
@TestPropertySource(properties = {
        "app.proxy.trusted-proxies=127.0.0.1",
        "app.security.rate-limits.login-per-ip-limit=3"
})
class ClientIpIT extends AbstractIntegrationIT {

    @Test
    void eachVisitorHasTheirOwnLimit_andCannotEscapeIt() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertEquals(401, login("203.0.113.1"));
        }
        assertEquals(429, login("203.0.113.1"));
        assertEquals(429, login("198.51.100.99, 203.0.113.1"), "a made-up address in front");
        assertEquals(401, login("203.0.113.2"));
    }

    /** A new address each time, so only the per-IP limit can apply. */
    private int login(String forwardedFor) throws Exception {
        return mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", TEST_USER_AGENT)
                        .header("X-Forwarded-For", forwardedFor)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", UUID.randomUUID() + "@example.com",
                                "password", "Password1!",
                                "captcha", "test-captcha"))))
                .andReturn().getResponse().getStatus();
    }
}
