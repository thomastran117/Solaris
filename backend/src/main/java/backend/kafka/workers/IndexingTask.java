package backend.kafka.workers;

import java.util.UUID;

/**
 * Sealed work-item type submitted to the ProductIndexingService bulk-reindex queue.
 *
 * <p>Tasks carry identifiers only. Workers re-read the current PostgreSQL row when they build the
 * document, so a queued task can never write a stale snapshot and never holds a detached entity
 * (whose lazy associations would be unreadable on a worker thread).
 */
sealed interface IndexingTask
        permits IndexingTask.IndexProduct, IndexingTask.RemoveProduct,
                IndexingTask.IndexBundle, IndexingTask.RemoveBundle {

    UUID id();

    record IndexProduct(UUID id) implements IndexingTask {}

    record RemoveProduct(UUID id) implements IndexingTask {}

    record IndexBundle(UUID id) implements IndexingTask {}

    record RemoveBundle(UUID id) implements IndexingTask {}
}
