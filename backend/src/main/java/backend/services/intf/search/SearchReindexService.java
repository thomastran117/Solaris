package backend.services.intf.search;

import backend.dtos.responses.search.ReindexJobResponse;

import java.util.UUID;

/** Full rebuild of the product and bundle search indexes from PostgreSQL, run as a background job. */
public interface SearchReindexService {

    /** Starts a reindex job; 409 when one is already running anywhere in the cluster. */
    ReindexJobResponse start();

    /** Current status of a job; 404 when unknown or expired (kept for 24 hours). */
    ReindexJobResponse status(UUID jobId);
}
