package backend.kafka.producers;

import backend.events.BundleIndexEvent;
import backend.events.BundleRemoveEvent;
import backend.events.CompanyProductsIndexRefreshEvent;
import backend.events.ProductIndexEvent;
import backend.events.ProductIndexRefreshEvent;
import backend.events.ProductRemoveEvent;
import backend.models.core.SearchIndexOutbox;
import backend.repositories.SearchIndexOutboxRepository;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Turns search-index domain events into {@code search_index_outbox} rows.
 *
 * <p>These are plain synchronous {@link EventListener}s, deliberately <em>not</em>
 * {@code @TransactionalEventListener(AFTER_COMMIT)}: the row is written inside the publisher's
 * transaction, so it commits or rolls back atomically with the change that caused it. When an
 * event is published outside a transaction the repository call commits on its own.
 * {@link SearchOutboxRelay} then forwards the rows to Kafka.
 */
@Component
public class SearchIndexOutboxWriter {

    private final SearchIndexOutboxRepository outboxRepository;

    public SearchIndexOutboxWriter(SearchIndexOutboxRepository outboxRepository) {
        this.outboxRepository = outboxRepository;
    }

    @EventListener
    public void onProductIndex(ProductIndexEvent event) {
        // Every product is enqueued — not only marketplace listings — so company-scoped catalog
        // search stays current too. marketplaceId is null for plain products.
        outboxRepository.save(SearchIndexOutbox.of(SearchIndexOutbox.PRODUCT, event.product().getId(),
                event.product().getMarketplaceId(), SearchIndexOutbox.OP_UPSERT, Instant.now()));
    }

    @EventListener
    public void onProductRemove(ProductRemoveEvent event) {
        outboxRepository.save(SearchIndexOutbox.of(SearchIndexOutbox.PRODUCT, event.productId(),
                event.marketplaceId(), SearchIndexOutbox.OP_DELETE, Instant.now()));
    }

    @EventListener
    public void onProductRefresh(ProductIndexRefreshEvent event) {
        if (event.productIds().isEmpty()) return;
        Instant now = Instant.now();
        List<SearchIndexOutbox> rows = new LinkedHashSet<UUID>(event.productIds()).stream()
                .map(id -> SearchIndexOutbox.of(SearchIndexOutbox.PRODUCT, id, null, SearchIndexOutbox.OP_REFRESH, now))
                .toList();
        outboxRepository.saveAll(rows);
    }

    @EventListener
    public void onCompanyRefresh(CompanyProductsIndexRefreshEvent event) {
        Instant now = Instant.now();
        if (event.marketplaceId() == null) {
            outboxRepository.enqueueRefreshForCompany(event.companyId(), now);
        } else {
            outboxRepository.enqueueRefreshForCompanyOnMarketplace(event.companyId(), event.marketplaceId(), now);
        }
    }

    @EventListener
    public void onBundleIndex(BundleIndexEvent event) {
        outboxRepository.save(SearchIndexOutbox.of(SearchIndexOutbox.BUNDLE, event.bundle().getId(),
                null, SearchIndexOutbox.OP_UPSERT, Instant.now()));
    }

    @EventListener
    public void onBundleRemove(BundleRemoveEvent event) {
        outboxRepository.save(SearchIndexOutbox.of(SearchIndexOutbox.BUNDLE, event.bundleId(),
                null, SearchIndexOutbox.OP_DELETE, Instant.now()));
    }
}
