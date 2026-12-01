package backend.dtos.responses.search;

import java.util.UUID;

/**
 * Outcome of an admin re-drive of one indexing failure.
 *
 * @param resolved true when the document was written (the failure row is gone); false when it
 *                 failed again and is back in the automatic retry queue with a fresh attempt budget
 */
public record IndexingRetryResponse(UUID failureId, boolean resolved) {}
