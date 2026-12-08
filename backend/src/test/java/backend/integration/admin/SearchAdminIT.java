package backend.integration.admin;

import backend.integration.AbstractIntegrationIT;
import backend.models.core.User;
import backend.models.enums.UserRole;
import backend.models.enums.UserStatus;
import backend.models.core.IndexingFailure;
import backend.models.enums.IndexingFailureStatus;
import backend.repositories.IndexingFailureRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Covers SearchAdminController (POST /admin/search/reindex) — ADMIN-only.
 *
 * IndexVersionManager.rolloverIndex is a no-op (app.elasticsearch.versioning.enabled=false).
 * ProductIndexingService.reindexAll iterates an empty DB — no tasks submitted.
 *
 * Rate limit: 1 reindex per hour globally (key ratelimit:admin:reindex:global).
 * Redis is flushed before each test, so limit resets per test.
 */
class SearchAdminIT extends AbstractIntegrationIT {

    // users table cleaned by AbstractIntegrationIT.cleanDatabase()

    private User createAdmin(String email) {
        User u = new User();
        u.setEmail(email);
        u.setPassword(passwordEncoder.encode("Password1!"));
        u.setRole(UserRole.ADMIN);
        u.setStatus(UserStatus.ACTIVE);
        return userRepository.save(u);
    }

    // ── POST /admin/search/reindex ─────────────────────────────────────────────

    @Test
    void reindex_admin_returns202WithPollableJob() throws Exception {
        User admin = createAdmin("sa-admin@example.com");
        String auth = bearer(accessTokenFor(admin));

        String body = mockMvc.perform(post("/admin/search/reindex").header("Authorization", auth))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("RUNNING"))
                // Versioning is disabled in this profile, so the job re-queues into the live index.
                .andExpect(jsonPath("$.data.mode").value("INCREMENTAL"))
                .andReturn().getResponse().getContentAsString();
        String jobId = objectMapper.readTree(body).path("data").path("jobId").asText();

        // The job runs on a background thread; poll until it settles.
        String status = "RUNNING";
        for (int i = 0; i < 50 && "RUNNING".equals(status); i++) {
            Thread.sleep(100);
            String poll = mockMvc.perform(get("/admin/search/reindex/{id}", jobId).header("Authorization", auth))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            status = objectMapper.readTree(poll).path("data").path("status").asText();
        }
        org.junit.jupiter.api.Assertions.assertEquals("COMPLETED", status);
    }

    @Test
    void reindexStatus_unknownJob_returns404() throws Exception {
        User admin = createAdmin("sa-admin-404@example.com");

        mockMvc.perform(get("/admin/search/reindex/{id}", UUID.randomUUID())
                        .header("Authorization", bearer(accessTokenFor(admin))))
                .andExpect(status().isNotFound());
    }

    @Test
    void reindex_rateLimitedOnSecondCall_returns429() throws Exception {
        User admin = createAdmin("sa-admin-rl@example.com");
        String auth = bearer(accessTokenFor(admin));

        // First call: counter hits 1 — within limit of 1
        mockMvc.perform(post("/admin/search/reindex")
                        .header("Authorization", auth))
                .andExpect(status().isAccepted());

        // Second call: counter hits 2 — exceeds limit of 1
        mockMvc.perform(post("/admin/search/reindex")
                        .header("Authorization", auth))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void reindex_nonAdmin_returns403() throws Exception {
        User user = createAdmin("sa-user-403@example.com");
        // Override to USER role
        user.setRole(UserRole.USER);
        userRepository.save(user);

        mockMvc.perform(post("/admin/search/reindex")
                        .header("Authorization", bearer(accessTokenFor(user))))
                .andExpect(status().isForbidden());
    }

    @Test
    void reindex_unauthenticated_returns401() throws Exception {
        mockMvc.perform(post("/admin/search/reindex"))
                .andExpect(status().isUnauthorized());
    }

    // ── GET /admin/search/failures, POST /admin/search/failures/{id}/retry ─────

    @Autowired private IndexingFailureRepository failureRepository;

    private IndexingFailure exhaustedFailure() {
        IndexingFailure f = new IndexingFailure();
        f.setDocumentType("PRODUCT");
        f.setDocumentId(UUID.randomUUID());
        f.setOperation("INDEX");
        f.setStatus(IndexingFailureStatus.EXHAUSTED);
        f.setAttempts(5);
        f.setErrorMessage("ES down");
        return failureRepository.save(f);
    }

    @Test
    void listFailures_admin_filtersByStatus() throws Exception {
        User admin = createAdmin("sa-fail-list@example.com");
        IndexingFailure f = exhaustedFailure();

        mockMvc.perform(get("/admin/search/failures").param("status", "EXHAUSTED")
                        .header("Authorization", bearer(accessTokenFor(admin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(f.getId().toString()))
                .andExpect(jsonPath("$.data[0].attempts").value(5));

        mockMvc.perform(get("/admin/search/failures").param("status", "PENDING")
                        .header("Authorization", bearer(accessTokenFor(admin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void listFailures_nonAdmin_returns403() throws Exception {
        User user = createActiveUser("sa-fail-user@example.com", "Password1!");

        mockMvc.perform(get("/admin/search/failures")
                        .header("Authorization", bearer(accessTokenFor(user))))
                .andExpect(status().isForbidden());
    }

    @Test
    void retryFailure_productGone_isResolvedByRemovingTheDocument() throws Exception {
        User admin = createAdmin("sa-fail-retry@example.com");
        IndexingFailure f = exhaustedFailure(); // its product id doesn't exist → state-based delete

        mockMvc.perform(post("/admin/search/failures/{id}/retry", f.getId())
                        .header("Authorization", bearer(accessTokenFor(admin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resolved").value(true));

        org.junit.jupiter.api.Assertions.assertTrue(failureRepository.findById(f.getId()).isEmpty());
    }

    @Test
    void retryFailure_unknownId_returns404() throws Exception {
        User admin = createAdmin("sa-fail-404@example.com");

        mockMvc.perform(post("/admin/search/failures/{id}/retry", UUID.randomUUID())
                        .header("Authorization", bearer(accessTokenFor(admin))))
                .andExpect(status().isNotFound());
    }
}
