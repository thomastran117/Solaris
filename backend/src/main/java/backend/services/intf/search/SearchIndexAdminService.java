package backend.services.intf.search;

import backend.dtos.responses.general.PagedResponse;
import backend.dtos.responses.search.IndexingFailureResponse;
import backend.dtos.responses.search.IndexingRetryResponse;
import backend.models.enums.IndexingFailureStatus;

import java.util.UUID;

/** Operator tooling for the search projection's failure records. */
public interface SearchIndexAdminService {

    /** Lists {@code indexing_failures} rows, newest first, optionally filtered by status. */
    PagedResponse<IndexingFailureResponse> listFailures(IndexingFailureStatus status, int page, int size);

    /** Re-drives one failure synchronously; 404 when the id is unknown. */
    IndexingRetryResponse retryFailure(UUID failureId);
}
