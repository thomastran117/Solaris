package backend.kafka.workers;

import backend.configurations.environment.EnvironmentSetting;
import backend.documents.ProductDocument;
import backend.models.core.Company;
import backend.models.core.IndexingFailure;
import backend.models.core.MarketplaceVendor;
import backend.models.core.Product;
import backend.models.core.ProductAttribute;
import backend.models.core.ProductBundle;
import backend.models.core.ProductVariant;
import backend.models.core.PromotionRule;
import backend.models.enums.PromotionRuleType;
import backend.models.enums.VendorStatus;
import backend.repositories.BundleRepository;
import backend.repositories.CollectionProductRepository;
import backend.repositories.IndexingFailureRepository;
import backend.repositories.MarketplaceVendorRepository;
import backend.repositories.ProductRepository;
import backend.repositories.PromotionRuleRepository;
import backend.repositories.search.BundleSearchRepository;
import backend.repositories.search.ProductSearchRepository;
import backend.services.pricing.config.FixedOffConfig;
import backend.services.pricing.config.PercentageOffConfig;
import backend.services.pricing.config.PromotionConfigValidator;
import backend.services.pricing.config.PromotionScope;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductIndexingServiceTest {

    private static final UUID COMPANY_ID     = TestIds.uuid(1);
    private static final UUID PRODUCT_ID     = TestIds.uuid(2);
    private static final UUID BUNDLE_ID      = TestIds.uuid(3);
    private static final UUID MARKETPLACE_ID = TestIds.uuid(4);

    private ProductRepository            productRepository;
    private BundleRepository             bundleRepository;
    private ProductSearchRepository      productSearchRepository;
    private BundleSearchRepository       bundleSearchRepository;
    private IndexVersionManager          indexVersionManager;
    private PromotionRuleRepository      promotionRuleRepository;
    private CollectionProductRepository  collectionProductRepository;
    private MarketplaceVendorRepository  marketplaceVendorRepository;
    private PromotionConfigValidator     configValidator;
    private IndexingFailureRepository    failureRepository;

    private ProductIndexingService service;

    @BeforeEach
    void setUp() {
        productRepository           = mock(ProductRepository.class);
        bundleRepository            = mock(BundleRepository.class);
        productSearchRepository     = mock(ProductSearchRepository.class);
        bundleSearchRepository      = mock(BundleSearchRepository.class);
        indexVersionManager         = mock(IndexVersionManager.class);
        promotionRuleRepository     = mock(PromotionRuleRepository.class);
        collectionProductRepository = mock(CollectionProductRepository.class);
        marketplaceVendorRepository = mock(MarketplaceVendorRepository.class);
        configValidator             = mock(PromotionConfigValidator.class);
        failureRepository           = mock(IndexingFailureRepository.class);

        service = new ProductIndexingService(
                productSearchRepository,
                bundleSearchRepository,
                productRepository,
                bundleRepository,
                promotionRuleRepository,
                collectionProductRepository,
                marketplaceVendorRepository,
                configValidator,
                failureRepository,
                indexVersionManager,
                new EnvironmentSetting(),
                mock(PlatformTransactionManager.class));

        ReflectionTestUtils.setField(service, "taskQueue", new LinkedBlockingQueue<>(1000));
        when(promotionRuleRepository.findActiveRulesForProduct(any(), any(), any())).thenReturn(List.of());
        when(collectionProductRepository.findProductCollectionPairs(anyList())).thenReturn(List.of());
    }

    // ─── syncProducts — state-based upsert/delete ────────────────────────────

    @Test
    void syncProducts_existingProduct_isIndexed() {
        when(productRepository.findAllByIdInWithCompany(anyCollection())).thenReturn(List.of(product()));

        service.syncProducts(List.of(PRODUCT_ID));

        ProductDocument doc = singleSavedDocument();
        assertThat(doc.getId()).isEqualTo(PRODUCT_ID);
        assertThat(doc.getCompanyId()).isEqualTo(COMPANY_ID);
        verify(productSearchRepository, never()).deleteAllById(any());
    }

    @Test
    void syncProducts_missingProduct_isRemovedFromIndex() {
        UUID gone = TestIds.uuid(50);
        when(productRepository.findAllByIdInWithCompany(anyCollection())).thenReturn(List.of(product()));

        service.syncProducts(List.of(PRODUCT_ID, gone));

        verify(productSearchRepository).saveAll(anyList());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<UUID>> removed = ArgumentCaptor.forClass(Collection.class);
        verify(productSearchRepository).deleteAllById(removed.capture());
        assertThat(removed.getValue()).containsExactly(gone);
    }

    @Test
    void syncProducts_duplicateIds_areDeduplicated() {
        when(productRepository.findAllByIdInWithCompany(anyCollection())).thenReturn(List.of(product()));

        service.syncProducts(List.of(PRODUCT_ID, PRODUCT_ID, PRODUCT_ID));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<UUID>> loaded = ArgumentCaptor.forClass(Collection.class);
        verify(productRepository).findAllByIdInWithCompany(loaded.capture());
        assertThat(loaded.getValue()).containsExactly(PRODUCT_ID);
    }

    @Test
    void syncProducts_emptyInput_touchesNothing() {
        service.syncProducts(List.of());

        verify(productRepository, never()).findAllByIdInWithCompany(any());
        verify(productSearchRepository, never()).saveAll(any());
    }

    @Test
    void syncProducts_elasticsearchFailure_propagatesSoTheCallerCanRetry() {
        when(productRepository.findAllByIdInWithCompany(anyCollection())).thenReturn(List.of(product()));
        doThrow(new RuntimeException("ES down")).when(productSearchRepository).saveAll(any());

        assertThatThrownBy(() -> service.syncProducts(List.of(PRODUCT_ID))).hasMessage("ES down");
        verify(failureRepository, never()).save(any());
    }

    @Test
    void syncProductsOrDefer_elasticsearchFailure_persistsRetryRowsInsteadOfThrowing() {
        when(productRepository.findAllByIdInWithCompany(anyCollection())).thenReturn(List.of(product()));
        doThrow(new RuntimeException("ES down")).when(productSearchRepository).saveAll(any());

        assertThat(service.syncProductsOrDefer(List.of(PRODUCT_ID))).isEqualTo(1);

        ArgumentCaptor<IndexingFailure> saved = ArgumentCaptor.forClass(IndexingFailure.class);
        verify(failureRepository).save(saved.capture());
        assertThat(saved.getValue().getDocumentId()).isEqualTo(PRODUCT_ID);
        assertThat(saved.getValue().getOperation()).isEqualTo("INDEX");
        assertThat(saved.getValue().getDocumentType()).isEqualTo("PRODUCT");
    }

    @Test
    void syncBundlesOrDefer_success_defersNothing() {
        when(bundleRepository.findAllById(anyCollection())).thenReturn(List.of(bundle()));

        assertThat(service.syncBundlesOrDefer(List.of(BUNDLE_ID))).isZero();
        assertThat(service.syncProductsOrDefer(List.of())).isZero();
        verify(failureRepository, never()).save(any());
    }

    @Test
    void deleteProducts_removesIds() {
        service.deleteProducts(List.of(PRODUCT_ID));
        verify(productSearchRepository).deleteAllById(anyCollection());
    }

    @Test
    void syncBundles_existingAndMissing() {
        UUID gone = TestIds.uuid(51);
        when(bundleRepository.findAllById(anyCollection())).thenReturn(List.of(bundle()));

        service.syncBundles(List.of(BUNDLE_ID, gone));

        verify(bundleSearchRepository).saveAll(anyList());
        verify(bundleSearchRepository).deleteAllById(anyCollection());
    }

    @Test
    void deleteBundles_removesIds() {
        service.deleteBundles(List.of(BUNDLE_ID));
        verify(bundleSearchRepository).deleteAllById(anyCollection());
    }

    // ─── Derived availability / visibility fields ────────────────────────────

    @Test
    void inStock_productWithoutVariants_followsProductStock() {
        Product p = product();
        p.setStock(3);
        assertThat(ProductIndexingService.isInStock(p)).isTrue();
        p.setStock(0);
        assertThat(ProductIndexingService.isInStock(p)).isFalse();
        p.setBackorderEnabled(true);
        assertThat(ProductIndexingService.isInStock(p)).isTrue();
    }

    @Test
    void inStock_untrackedStock_isInStock() {
        Product p = product();
        p.setStock(null);
        assertThat(ProductIndexingService.isInStock(p)).isTrue();
    }

    @Test
    void inStock_notPurchasable_isOutOfStock() {
        Product p = product();
        p.setStock(10);
        p.setPurchasable(false);
        assertThat(ProductIndexingService.isInStock(p)).isFalse();
    }

    @Test
    void inStock_withVariants_requiresOnePurchasableVariantWithStock() {
        Product p = product();
        p.setStock(100); // product-level stock is ignored when variants exist
        ProductVariant soldOut = variant(0, true);
        ProductVariant disabled = variant(5, false);
        p.setVariants(new ArrayList<>(List.of(soldOut, disabled)));
        assertThat(ProductIndexingService.isInStock(p)).isFalse();

        p.getVariants().add(variant(2, true));
        assertThat(ProductIndexingService.isInStock(p)).isTrue();
    }

    @Test
    void vendorActive_suspendedMarketplaceVendor_isFalse() {
        Product p = product();
        p.setMarketplaceId(MARKETPLACE_ID);
        MarketplaceVendor mv = new MarketplaceVendor();
        mv.setId(TestIds.uuid(60));
        mv.setStatus(VendorStatus.SUSPENDED);
        when(marketplaceVendorRepository.findByMarketplaceIdAndVendorCompanyId(MARKETPLACE_ID, COMPANY_ID))
                .thenReturn(Optional.of(mv));

        ProductDocument doc = service.toProductDocument(p, COMPANY_ID);

        assertThat(doc.isVendorActive()).isFalse();
        assertThat(doc.getVendorId()).isEqualTo(mv.getId());
    }

    @Test
    void vendorActive_approvedVendor_andFirstPartyListing_areTrue() {
        Product p = product();
        p.setMarketplaceId(MARKETPLACE_ID);
        MarketplaceVendor mv = new MarketplaceVendor();
        mv.setStatus(VendorStatus.APPROVED);
        when(marketplaceVendorRepository.findByMarketplaceIdAndVendorCompanyId(MARKETPLACE_ID, COMPANY_ID))
                .thenReturn(Optional.of(mv), Optional.empty());

        assertThat(service.toProductDocument(p, COMPANY_ID).isVendorActive()).isTrue();
        assertThat(service.toProductDocument(p, COMPANY_ID).isVendorActive()).isTrue();
        assertThat(service.toProductDocument(product(), COMPANY_ID).isVendorActive()).isTrue();
    }

    // ─── Document builder — discounts, pins, attributes, collections ─────────

    @Test
    void percentageOffRule_computesDiscountedPrice() {
        PromotionRule rule = new PromotionRule();
        rule.setRuleType(PromotionRuleType.PERCENTAGE_OFF);
        rule.setDescription("Sale");
        when(promotionRuleRepository.findActiveRulesForProduct(any(UUID.class), any(UUID.class), any(Instant.class)))
                .thenReturn(List.of(rule));
        when(configValidator.parseStored(PromotionRuleType.PERCENTAGE_OFF, null))
                .thenReturn(new PercentageOffConfig(new BigDecimal("10"), null, PromotionScope.LINE));
        Product p = product();
        p.setPrice(new BigDecimal("100.00"));

        ProductDocument doc = service.toProductDocument(p, COMPANY_ID);

        assertThat(doc.isHasActiveDiscount()).isTrue();
        assertThat(doc.getDiscountedPrice()).isEqualByComparingTo("90.00");
        assertThat(doc.getDiscountCategories()).containsExactly("sale");
    }

    @Test
    void percentageOffRule_withMaxDiscountCap_cappedAtMax() {
        PromotionRule rule = new PromotionRule();
        rule.setRuleType(PromotionRuleType.PERCENTAGE_OFF);
        when(promotionRuleRepository.findActiveRulesForProduct(any(), any(), any())).thenReturn(List.of(rule));
        when(configValidator.parseStored(PromotionRuleType.PERCENTAGE_OFF, null))
                .thenReturn(new PercentageOffConfig(new BigDecimal("50"), new BigDecimal("5"), PromotionScope.LINE));
        Product p = product();
        p.setPrice(new BigDecimal("100.00"));

        assertThat(service.toProductDocument(p, COMPANY_ID).getDiscountedPrice()).isEqualByComparingTo("95.00");
    }

    @Test
    void fixedOffRule_computesDiscount() {
        PromotionRule rule = new PromotionRule();
        rule.setRuleType(PromotionRuleType.FIXED_OFF);
        when(promotionRuleRepository.findActiveRulesForProduct(any(), any(), any())).thenReturn(List.of(rule));
        when(configValidator.parseStored(PromotionRuleType.FIXED_OFF, null))
                .thenReturn(new FixedOffConfig(new BigDecimal("5.00"), PromotionScope.LINE));
        Product p = product();
        p.setPrice(new BigDecimal("20.00"));

        assertThat(service.toProductDocument(p, COMPANY_ID).getDiscountedPrice()).isEqualByComparingTo("15.00");
    }

    @Test
    void bogoRule_noIndexedDiscount() {
        PromotionRule rule = new PromotionRule();
        rule.setRuleType(PromotionRuleType.BOGO);
        when(promotionRuleRepository.findActiveRulesForProduct(any(), any(), any())).thenReturn(List.of(rule));

        ProductDocument doc = service.toProductDocument(product(), COMPANY_ID);

        assertThat(doc.isHasActiveDiscount()).isFalse();
        assertThat(doc.getDiscountedPrice()).isNull();
    }

    @Test
    void futurePin_isKept_expiredPin_isCleared() {
        Product pinned = product();
        pinned.setPinnedUntil(Instant.now().plusSeconds(3600));
        pinned.setPinnedRank(1);
        assertThat(service.toProductDocument(pinned, COMPANY_ID).getPinnedRank()).isEqualTo(1);

        Product expired = product();
        expired.setPinnedUntil(Instant.now().minusSeconds(100));
        expired.setPinnedRank(1);
        ProductDocument doc = service.toProductDocument(expired, COMPANY_ID);
        assertThat(doc.getPinnedUntil()).isNull();
        assertThat(doc.getPinnedRank()).isNull();
    }

    @Test
    void attributes_buildAttributeText_skippingIncompleteOnes() {
        Product p = product();
        ProductAttribute nameless = new ProductAttribute();
        nameless.setValue("red");
        ProductAttribute size = new ProductAttribute();
        size.setName("size");
        size.setValue("M");
        p.setAttributes(List.of(nameless, size));

        assertThat(service.toProductDocument(p, COMPANY_ID).getAttributeText()).isEqualTo("size:M");
    }

    @Test
    void collections_areIndexed_andLookupFailureIsTolerated() {
        UUID collectionId = TestIds.uuid(99);
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{PRODUCT_ID, collectionId});
        when(collectionProductRepository.findProductCollectionPairs(anyList()))
                .thenReturn(rows)
                .thenThrow(new RuntimeException("DB error"));

        assertThat(service.toProductDocument(product(), COMPANY_ID).getCollectionIds()).containsExactly(collectionId);
        assertThat(service.toProductDocument(product(), COMPANY_ID).getCollectionIds()).isNull();
    }

    @Test
    void nameCompletion_includesBrand_andIsNullWithoutName() {
        Product p = product();
        p.setBrand("Acme");
        assertThat(service.toProductDocument(p, COMPANY_ID).getNameCompletion()).isEqualTo("Widget Acme");

        p.setName(null);
        assertThat(service.toProductDocument(p, COMPANY_ID).getNameCompletion()).isNull();
    }

    // ─── Bulk reindex — keyset paging into the worker queue ──────────────────

    @Test
    void reindexAll_pagesThroughAllIds() {
        List<UUID> firstPage = IntStream.range(0, 500).mapToObj(i -> TestIds.uuid(1000 + i)).toList();
        List<UUID> secondPage = List.of(TestIds.uuid(5000));
        when(productRepository.findIdsAfter(any(), any(Pageable.class))).thenReturn(firstPage, secondPage);
        when(bundleRepository.findIdsAfter(any(), any(Pageable.class))).thenReturn(List.of(BUNDLE_ID));

        service.reindexAll();

        verify(productRepository, times(2)).findIdsAfter(any(), any(Pageable.class));
        verify(productRepository).findIdsAfter(eq(firstPage.get(499)), any(Pageable.class));
        assertThat(queue()).hasSize(502);
    }

    @Test
    void reindexCompany_queuesCompanyProductsAndBundles() {
        when(productRepository.findIdsByCompanyAfter(eq(COMPANY_ID), any(), any(Pageable.class)))
                .thenReturn(List.of(PRODUCT_ID));
        when(bundleRepository.findIdsByCompanyAfter(eq(COMPANY_ID), any(), any(Pageable.class)))
                .thenReturn(List.of(BUNDLE_ID));

        service.reindexCompany(COMPANY_ID);

        assertThat(queue()).containsExactly(
                new IndexingTask.IndexProduct(PRODUCT_ID), new IndexingTask.IndexBundle(BUNDLE_ID));
    }

    @Test
    void submit_queueStillFull_recordsFailureInsteadOfDropping() {
        LinkedBlockingQueue<IndexingTask> fullQueue = new LinkedBlockingQueue<>(1);
        fullQueue.offer(new IndexingTask.RemoveProduct(TestIds.uuid(70)));
        ReflectionTestUtils.setField(service, "taskQueue", fullQueue);
        Thread.currentThread().interrupt(); // makes the blocking offer return immediately

        service.submit(new IndexingTask.IndexProduct(PRODUCT_ID));

        assertThat(Thread.interrupted()).isTrue();
        ArgumentCaptor<IndexingFailure> saved = ArgumentCaptor.forClass(IndexingFailure.class);
        verify(failureRepository).save(saved.capture());
        assertThat(saved.getValue().getDocumentId()).isEqualTo(PRODUCT_ID);
        assertThat(saved.getValue().getOperation()).isEqualTo("INDEX");
        assertThat(saved.getValue().getDocumentType()).isEqualTo("PRODUCT");
    }

    // ─── Worker batches — failures are recorded per task ─────────────────────

    @Test
    void processBatch_mixedTasks_dispatchesEachKind() {
        when(productRepository.findAllByIdInWithCompany(anyCollection())).thenReturn(List.of(product()));
        when(bundleRepository.findAllById(anyCollection())).thenReturn(List.of(bundle()));

        service.processBatch(List.of(
                new IndexingTask.IndexProduct(PRODUCT_ID),
                new IndexingTask.RemoveProduct(TestIds.uuid(20)),
                new IndexingTask.IndexBundle(BUNDLE_ID),
                new IndexingTask.RemoveBundle(TestIds.uuid(21))));

        verify(productSearchRepository).saveAll(anyList());
        verify(productSearchRepository).deleteAllById(anyCollection());
        verify(bundleSearchRepository).saveAll(anyList());
        verify(bundleSearchRepository).deleteAllById(anyCollection());
    }

    @Test
    void processBatch_indexFailure_recordsEachTask() {
        when(productRepository.findAllByIdInWithCompany(anyCollection())).thenReturn(List.of(product()));
        doThrow(new RuntimeException("ES down")).when(productSearchRepository).saveAll(any());

        service.processBatch(List.of(new IndexingTask.IndexProduct(PRODUCT_ID)));

        ArgumentCaptor<IndexingFailure> saved = ArgumentCaptor.forClass(IndexingFailure.class);
        verify(failureRepository).save(saved.capture());
        assertThat(saved.getValue().getErrorMessage()).isEqualTo("ES down");
    }

    @Test
    void processBatch_removeFailure_recordsRemoveOperation() {
        doThrow(new RuntimeException("ES down")).when(bundleSearchRepository).deleteAllById(any());

        service.processBatch(List.of(new IndexingTask.RemoveBundle(BUNDLE_ID)));

        ArgumentCaptor<IndexingFailure> saved = ArgumentCaptor.forClass(IndexingFailure.class);
        verify(failureRepository).save(saved.capture());
        assertThat(saved.getValue().getDocumentType()).isEqualTo("BUNDLE");
        assertThat(saved.getValue().getOperation()).isEqualTo("REMOVE");
    }

    @Test
    void processBatch_failureRepositoryAlsoThrows_doesNotPropagate() {
        doThrow(new RuntimeException("ES down")).when(productSearchRepository).deleteAllById(any());
        doThrow(new RuntimeException("DB down")).when(failureRepository).save(any());

        assertDoesNotThrow(() -> service.processBatch(List.of(new IndexingTask.RemoveProduct(PRODUCT_ID))));
    }

    // ─── run (ApplicationRunner startup) ─────────────────────────────────────

    @Test
    void run_whenSearchEmpty_queuesExistingIds() throws Exception {
        when(productSearchRepository.count()).thenReturn(0L);
        when(bundleSearchRepository.count()).thenReturn(0L);
        when(productRepository.findIdsAfter(any(), any(Pageable.class))).thenReturn(List.of(PRODUCT_ID));
        when(bundleRepository.findIdsAfter(any(), any(Pageable.class))).thenReturn(List.of());

        service.run(null);

        verify(indexVersionManager).ensureIndexExists("products");
        verify(indexVersionManager).ensureIndexExists("bundles");
        verify(indexVersionManager).applyCurrentMapping("products");
        assertThat(queue()).containsExactly(new IndexingTask.IndexProduct(PRODUCT_ID));
    }

    @Test
    void run_whenSearchNotEmpty_skipsInitialIndex() throws Exception {
        when(productSearchRepository.count()).thenReturn(5L);
        when(bundleSearchRepository.count()).thenReturn(3L);

        service.run(null);

        verify(productRepository, never()).findIdsAfter(any(), any());
    }

    @Test
    void run_countThrows_doesNotPropagate() {
        when(productSearchRepository.count()).thenThrow(new RuntimeException("ES down"));
        when(bundleSearchRepository.count()).thenThrow(new RuntimeException("ES down"));

        assertDoesNotThrow(() -> service.run(null));
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private LinkedBlockingQueue<IndexingTask> queue() {
        return (LinkedBlockingQueue<IndexingTask>) ReflectionTestUtils.getField(service, "taskQueue");
    }

    @SuppressWarnings("unchecked")
    private ProductDocument singleSavedDocument() {
        ArgumentCaptor<List<ProductDocument>> saved = ArgumentCaptor.forClass(List.class);
        verify(productSearchRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).hasSize(1);
        return saved.getValue().get(0);
    }

    private Product product() {
        Company company = new Company();
        company.setId(COMPANY_ID);
        company.setName("Test Co");

        Product p = new Product();
        p.setId(PRODUCT_ID);
        p.setCompany(company);
        p.setName("Widget");
        p.setPrice(new BigDecimal("10.00"));
        return p;
    }

    private ProductVariant variant(Integer stock, boolean purchasable) {
        ProductVariant v = new ProductVariant();
        v.setStock(stock);
        v.setPurchasable(purchasable);
        return v;
    }

    private ProductBundle bundle() {
        Company company = new Company();
        company.setId(COMPANY_ID);

        ProductBundle b = new ProductBundle();
        b.setId(BUNDLE_ID);
        b.setCompany(company);
        b.setName("Bundle");
        b.setPrice(new BigDecimal("20.00"));
        return b;
    }
}
