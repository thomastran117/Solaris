package backend.services.impl.seo;

import backend.dtos.responses.seo.ProductSitemapEntry;
import backend.dtos.responses.seo.SitemapPageResponse;
import backend.exceptions.http.ResourceNotFoundException;
import backend.repositories.CollectionRepository;
import backend.repositories.MarketplaceProfileRepository;
import backend.repositories.ProductRepository;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SitemapServiceImplTest {

    private static final UUID MARKETPLACE_ID = TestIds.uuid(1);

    private ProductRepository productRepository;
    private CollectionRepository collectionRepository;
    private MarketplaceProfileRepository marketplaceProfileRepository;
    private SitemapServiceImpl service;

    @BeforeEach
    void setUp() {
        productRepository = mock(ProductRepository.class);
        collectionRepository = mock(CollectionRepository.class);
        marketplaceProfileRepository = mock(MarketplaceProfileRepository.class);
        service = new SitemapServiceImpl(productRepository, collectionRepository, marketplaceProfileRepository);
    }

    @Test
    void unknownMarketplace_isNotFound() {
        assertThatThrownBy(() -> service.productEntries(MARKETPLACE_ID, 0, 10))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.collectionEntries(MARKETPLACE_ID, 0, 10))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(productRepository, never()).findSitemapEntries(any(), any());
    }

    @Test
    void productEntries_clampsThePageSize_andReportsTotals() {
        when(marketplaceProfileRepository.existsByCompanyId(MARKETPLACE_ID)).thenReturn(true);
        ProductSitemapEntry entry = new ProductSitemapEntry(TestIds.uuid(2), Instant.parse("2026-11-01T00:00:00Z"));
        when(productRepository.findSitemapEntries(eq(MARKETPLACE_ID), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(entry), PageRequest.of(2, 1000), 2001));

        SitemapPageResponse<ProductSitemapEntry> page = service.productEntries(MARKETPLACE_ID, 2, 50_000);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(productRepository).findSitemapEntries(eq(MARKETPLACE_ID), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(SitemapServiceImpl.MAX_PAGE_SIZE);
        assertThat(page.entries()).containsExactly(entry);
        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(page.totalElements()).isEqualTo(2001);
    }
}
