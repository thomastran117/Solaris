package backend.dtos.responses.search;

import backend.models.core.IndexingFailure;
import backend.models.enums.IndexingFailureStatus;

import java.time.Instant;
import java.util.UUID;

/** Admin view of one {@code indexing_failures} row. */
public record IndexingFailureResponse(
        UUID id,
        String documentType,
        UUID documentId,
        String operation,
        IndexingFailureStatus status,
        int attempts,
        String errorMessage,
        Instant lastAttemptAt,
        Instant createdAt
) {
    public static IndexingFailureResponse from(IndexingFailure f) {
        return new IndexingFailureResponse(f.getId(), f.getDocumentType(), f.getDocumentId(), f.getOperation(),
                f.getStatus(), f.getAttempts(), f.getErrorMessage(), f.getLastAttemptAt(), f.getCreatedAt());
    }
}
