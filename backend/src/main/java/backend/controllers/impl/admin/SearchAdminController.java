package backend.controllers.impl.admin;

import backend.annotations.requireAuth.RequireAuth;
import backend.dtos.responses.general.PagedResponse;
import backend.dtos.responses.search.IndexingFailureResponse;
import backend.dtos.responses.search.IndexingRetryResponse;
import backend.exceptions.http.AppHttpException;
import backend.exceptions.http.InternalServerErrorException;
import backend.dtos.responses.search.ReindexJobResponse;
import backend.models.enums.IndexingFailureStatus;
import backend.services.intf.RateLimitService;
import backend.services.intf.search.SearchIndexAdminService;
import backend.services.intf.search.SearchReindexService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Validated
@RestController
@RequestMapping("/admin/search")
public class SearchAdminController {

    private final SearchReindexService searchReindexService;
    private final RateLimitService rateLimitService;
    private final SearchIndexAdminService searchIndexAdminService;

    public SearchAdminController(SearchReindexService searchReindexService,
                                  RateLimitService rateLimitService,
                                  SearchIndexAdminService searchIndexAdminService) {
        this.searchReindexService = searchReindexService;
        this.rateLimitService = rateLimitService;
        this.searchIndexAdminService = searchIndexAdminService;
    }

    /**
     * Starts a background rebuild of the product and bundle indexes from PostgreSQL into fresh
     * versioned indexes, swapped in atomically (see SearchReindexServiceImpl). Run after deploying
     * mapping changes or to recover from drift. Returns 202 with the job to poll.
     */
    @PostMapping("/reindex")
    @RequireAuth(roles = {"ADMIN"})
    public ResponseEntity<ReindexJobResponse> reindex() {
        // Rate-limit to 1 reindex per hour globally — a full reindex is expensive and
        // should not be triggered more than once per deployment window regardless of
        // which admin account initiates it.
        rateLimitService.enforce("admin:reindex", "global", 1, 3600);
        try {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(searchReindexService.start());
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    @GetMapping("/reindex/{jobId}")
    @RequireAuth(roles = {"ADMIN"})
    public ResponseEntity<ReindexJobResponse> reindexStatus(@PathVariable UUID jobId) {
        try {
            return ResponseEntity.ok(searchReindexService.status(jobId));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    /** Documents whose indexing failed and are waiting for (or exhausted) automatic retries. */
    @GetMapping("/failures")
    @RequireAuth(roles = {"ADMIN"})
    public ResponseEntity<PagedResponse<IndexingFailureResponse>> listFailures(
            @RequestParam(required = false) IndexingFailureStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        try {
            return ResponseEntity.ok(searchIndexAdminService.listFailures(status, page, size));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    /**
     * Re-drives one failure now. {@code resolved=false} means it failed again and is back in the
     * automatic retry queue with a fresh attempt budget.
     */
    @PostMapping("/failures/{id}/retry")
    @RequireAuth(roles = {"ADMIN"})
    public ResponseEntity<IndexingRetryResponse> retryFailure(@PathVariable UUID id) {
        rateLimitService.enforce("admin:index-retry", "global", 60, 60);
        try {
            return ResponseEntity.ok(searchIndexAdminService.retryFailure(id));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }
}
