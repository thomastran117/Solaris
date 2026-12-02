package backend.dtos.responses.search;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Status of an admin search reindex job.
 *
 * @param status    RUNNING, COMPLETED or FAILED
 * @param mode      ROLLOVER (rebuilt into fresh versioned indexes and swapped) or INCREMENTAL
 *                  (index versioning disabled: documents re-queued into the live index)
 * @param documents documents written per index during the rebuild
 * @param replayed  aggregates re-synced after the swap because they changed during the rebuild
 * @param deferred  replayed aggregates whose sync failed and were queued in {@code indexing_failures}
 *                  for the retry scheduler (listed by {@code GET /admin/search/failures})
 * @param error     failure reason when {@code status=FAILED}
 */
public record ReindexJobResponse(
        UUID jobId,
        String status,
        String mode,
        Instant startedAt,
        Instant finishedAt,
        Map<String, Integer> documents,
        int replayed,
        int deferred,
        String error
) {
    public static final String RUNNING = "RUNNING";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";
}
