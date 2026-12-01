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
 * @param error     failure reason when {@code status=FAILED}; the previous index keeps serving
 */
public record ReindexJobResponse(
        UUID jobId,
        String status,
        String mode,
        Instant startedAt,
        Instant finishedAt,
        Map<String, Integer> documents,
        int replayed,
        String error
) {
    public static final String RUNNING = "RUNNING";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";
}
