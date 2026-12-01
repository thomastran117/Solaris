package backend.events;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Published when only <em>derived</em> search fields of existing products changed — stock,
 * variants, images, promotions — so the Elasticsearch projection must be rebuilt from PostgreSQL.
 * Unlike {@link ProductIndexEvent} it does not signal a catalogue edit, so consumers that react to
 * content changes (e.g. similarity recompute) can ignore it.
 */
public record ProductIndexRefreshEvent(Collection<UUID> productIds) {

    public ProductIndexRefreshEvent {
        productIds = productIds == null ? List.of() : List.copyOf(productIds);
    }

    public static ProductIndexRefreshEvent of(UUID productId) {
        return new ProductIndexRefreshEvent(List.of(productId));
    }
}
