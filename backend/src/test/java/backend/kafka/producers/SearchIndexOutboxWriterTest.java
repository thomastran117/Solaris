package backend.kafka.producers;

import backend.events.BundleIndexEvent;
import backend.events.BundleRemoveEvent;
import backend.events.CompanyProductsIndexRefreshEvent;
import backend.events.ProductIndexEvent;
import backend.events.ProductIndexRefreshEvent;
import backend.events.ProductRemoveEvent;
import backend.models.core.Product;
import backend.models.core.ProductBundle;
import backend.models.core.SearchIndexOutbox;
import backend.repositories.SearchIndexOutboxRepository;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class SearchIndexOutboxWriterTest {

    private static final UUID PRODUCT_ID     = TestIds.uuid(1);
    private static final UUID MARKETPLACE_ID = TestIds.uuid(2);
    private static final UUID COMPANY_ID     = TestIds.uuid(3);
    private static final UUID BUNDLE_ID      = TestIds.uuid(4);

    private SearchIndexOutboxRepository repository;
    private SearchIndexOutboxWriter writer;

    @BeforeEach
    void setUp() {
        repository = mock(SearchIndexOutboxRepository.class);
        writer = new SearchIndexOutboxWriter(repository);
    }

    @Test
    void productIndex_writesUpsertRow_withMarketplace() {
        Product p = new Product();
        p.setId(PRODUCT_ID);
        p.setMarketplaceId(MARKETPLACE_ID);

        writer.onProductIndex(new ProductIndexEvent(p, COMPANY_ID));

        SearchIndexOutbox row = savedRow();
        assertThat(row.getAggregateType()).isEqualTo(SearchIndexOutbox.PRODUCT);
        assertThat(row.getAggregateId()).isEqualTo(PRODUCT_ID);
        assertThat(row.getMarketplaceId()).isEqualTo(MARKETPLACE_ID);
        assertThat(row.getOperation()).isEqualTo(SearchIndexOutbox.OP_UPSERT);
        assertThat(row.getPublishedAt()).isNull();
        assertThat(row.getNextAttemptAt()).isEqualTo(row.getCreatedAt());
    }

    @Test
    void plainProduct_isEnqueuedToo() {
        Product p = new Product();
        p.setId(PRODUCT_ID);

        writer.onProductIndex(new ProductIndexEvent(p, COMPANY_ID));

        assertThat(savedRow().getMarketplaceId()).isNull();
    }

    @Test
    void productRemove_writesDeleteRow() {
        writer.onProductRemove(new ProductRemoveEvent(PRODUCT_ID, MARKETPLACE_ID));

        SearchIndexOutbox row = savedRow();
        assertThat(row.getOperation()).isEqualTo(SearchIndexOutbox.OP_DELETE);
        assertThat(row.getMarketplaceId()).isEqualTo(MARKETPLACE_ID);
    }

    @Test
    @SuppressWarnings("unchecked")
    void productRefresh_writesOneRefreshRowPerDistinctId() {
        UUID other = TestIds.uuid(9);
        writer.onProductRefresh(new ProductIndexRefreshEvent(List.of(PRODUCT_ID, other, PRODUCT_ID)));

        ArgumentCaptor<List<SearchIndexOutbox>> rows = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(rows.capture());
        assertThat(rows.getValue()).extracting(SearchIndexOutbox::getAggregateId).containsExactly(PRODUCT_ID, other);
        assertThat(rows.getValue()).extracting(SearchIndexOutbox::getOperation)
                .containsOnly(SearchIndexOutbox.OP_REFRESH);
    }

    @Test
    void productRefresh_empty_writesNothing() {
        writer.onProductRefresh(new ProductIndexRefreshEvent(List.of()));
        verify(repository, never()).saveAll(any());
    }

    @Test
    void companyRefresh_isSetBased_scopedToMarketplaceWhenGiven() {
        writer.onCompanyRefresh(new CompanyProductsIndexRefreshEvent(COMPANY_ID, null));
        verify(repository).enqueueRefreshForCompany(eq(COMPANY_ID), any(Instant.class));

        writer.onCompanyRefresh(new CompanyProductsIndexRefreshEvent(COMPANY_ID, MARKETPLACE_ID));
        verify(repository).enqueueRefreshForCompanyOnMarketplace(eq(COMPANY_ID), eq(MARKETPLACE_ID), any(Instant.class));
    }

    @Test
    void bundleEvents_writeBundleRows() {
        ProductBundle bundle = new ProductBundle();
        bundle.setId(BUNDLE_ID);
        writer.onBundleIndex(new BundleIndexEvent(bundle));
        writer.onBundleRemove(new BundleRemoveEvent(BUNDLE_ID));

        ArgumentCaptor<SearchIndexOutbox> rows = ArgumentCaptor.forClass(SearchIndexOutbox.class);
        verify(repository, org.mockito.Mockito.times(2)).save(rows.capture());
        assertThat(rows.getAllValues()).extracting(SearchIndexOutbox::getAggregateType)
                .containsOnly(SearchIndexOutbox.BUNDLE);
        assertThat(rows.getAllValues()).extracting(SearchIndexOutbox::getOperation)
                .containsExactly(SearchIndexOutbox.OP_UPSERT, SearchIndexOutbox.OP_DELETE);
    }

    private SearchIndexOutbox savedRow() {
        ArgumentCaptor<SearchIndexOutbox> row = ArgumentCaptor.forClass(SearchIndexOutbox.class);
        verify(repository).save(row.capture());
        return row.getValue();
    }
}
