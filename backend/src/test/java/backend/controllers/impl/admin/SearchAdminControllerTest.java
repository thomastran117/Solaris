package backend.controllers.impl.admin;

import backend.configurations.application.GlobalExceptionHandler;
import backend.dtos.responses.search.ReindexJobResponse;
import backend.exceptions.http.ConflictException;
import backend.services.intf.search.SearchReindexService;
import backend.dtos.responses.general.PagedResponse;
import backend.dtos.responses.search.IndexingFailureResponse;
import backend.dtos.responses.search.IndexingRetryResponse;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.enums.IndexingFailureStatus;
import backend.services.intf.RateLimitService;
import backend.services.intf.search.SearchIndexAdminService;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SearchAdminControllerTest {

    private SearchReindexService searchReindexService;
    private RateLimitService rateLimitService;
    private SearchIndexAdminService searchIndexAdminService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        searchReindexService  = mock(SearchReindexService.class);
        rateLimitService       = mock(RateLimitService.class);
        searchIndexAdminService = mock(SearchIndexAdminService.class);

        mockMvc = MockMvcBuilders.standaloneSetup(
                        new SearchAdminController(searchReindexService, rateLimitService, searchIndexAdminService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .defaultRequest(get("/").accept(MediaType.APPLICATION_JSON))
                .build();
    }

    // ─── POST /admin/search/reindex ───────────────────────────────────────────

    @Test
    void reindex_startsJob_returns202WithJob() throws Exception {
        UUID jobId = UUID.randomUUID();
        when(searchReindexService.start()).thenReturn(new ReindexJobResponse(jobId, ReindexJobResponse.RUNNING,
                "ROLLOVER", Instant.now(), null, java.util.Map.of(), 0, 0, null));

        mockMvc.perform(post("/admin/search/reindex"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value(jobId.toString()))
                .andExpect(jsonPath("$.status").value("RUNNING"));

        verify(rateLimitService).enforce("admin:reindex", "global", 1, 3600);
    }

    @Test
    void reindex_alreadyRunning_returns409() throws Exception {
        when(searchReindexService.start()).thenThrow(new ConflictException("A search reindex is already running"));

        mockMvc.perform(post("/admin/search/reindex"))
                .andExpect(status().isConflict());
    }

    @Test
    void reindex_unexpectedFailure_returns500() throws Exception {
        when(searchReindexService.start()).thenThrow(new RuntimeException("redis down"));

        mockMvc.perform(post("/admin/search/reindex"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void reindexStatus_returnsJob_or404() throws Exception {
        UUID jobId = UUID.randomUUID();
        when(searchReindexService.status(jobId)).thenReturn(new ReindexJobResponse(jobId, ReindexJobResponse.COMPLETED,
                "ROLLOVER", Instant.now(), Instant.now(), java.util.Map.of("products", 3), 1, 0, null));
        when(searchReindexService.status(org.mockito.ArgumentMatchers.argThat(id -> !jobId.equals(id))))
                .thenThrow(new ResourceNotFoundException("nope"));

        mockMvc.perform(get("/admin/search/reindex/{id}", jobId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documents.products").value(3))
                .andExpect(jsonPath("$.replayed").value(1));
        mockMvc.perform(get("/admin/search/reindex/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }

    // ─── GET /admin/search/failures ───────────────────────────────────────────

    @Test
    void listFailures_passesStatusFilterAndPaging() throws Exception {
        UUID id = UUID.randomUUID();
        IndexingFailureResponse row = new IndexingFailureResponse(id, "PRODUCT", UUID.randomUUID(), "INDEX",
                IndexingFailureStatus.EXHAUSTED, 5, "ES down", Instant.now(), Instant.now());
        when(searchIndexAdminService.listFailures(IndexingFailureStatus.EXHAUSTED, 1, 10))
                .thenReturn(new PagedResponse<>(new PageImpl<>(List.of(row), PageRequest.of(1, 10), 11)));

        mockMvc.perform(get("/admin/search/failures").param("status", "EXHAUSTED").param("page", "1").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(id.toString()))
                .andExpect(jsonPath("$.items[0].status").value("EXHAUSTED"))
                .andExpect(jsonPath("$.totalElements").value(11));
    }

    @Test
    void listFailures_invalidStatus_returns400() throws Exception {
        mockMvc.perform(get("/admin/search/failures").param("status", "NOPE"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(searchIndexAdminService);
    }

    // ─── POST /admin/search/failures/{id}/retry ───────────────────────────────

    @Test
    void retryFailure_returnsOutcome_andIsRateLimited() throws Exception {
        UUID id = UUID.randomUUID();
        when(searchIndexAdminService.retryFailure(id)).thenReturn(new IndexingRetryResponse(id, true));

        mockMvc.perform(post("/admin/search/failures/{id}/retry", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failureId").value(id.toString()))
                .andExpect(jsonPath("$.resolved").value(true));

        verify(rateLimitService).enforce("admin:index-retry", "global", 60, 60);
    }

    @Test
    void retryFailure_unknownId_returns404() throws Exception {
        UUID id = UUID.randomUUID();
        when(searchIndexAdminService.retryFailure(id)).thenThrow(new ResourceNotFoundException("nope"));

        mockMvc.perform(post("/admin/search/failures/{id}/retry", id))
                .andExpect(status().isNotFound());
    }
}
