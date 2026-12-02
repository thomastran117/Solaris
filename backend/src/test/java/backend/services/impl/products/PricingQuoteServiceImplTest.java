package backend.services.impl.products;

import backend.dtos.requests.pricing.PricingQuoteRequest;
import backend.dtos.responses.pricing.LineAvailabilityResponse;
import backend.dtos.responses.pricing.PricingQuoteResponse;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.Company;
import backend.models.core.Product;
import backend.models.core.ProductBundle;
import backend.models.core.ProductVariant;
import backend.models.enums.ProductStatus;
import backend.repositories.BundleRepository;
import backend.repositories.ProductRepository;
import backend.repositories.ProductVariantRepository;
import backend.repositories.UserRepository;
import backend.services.intf.pricing.PricingEngine;
import backend.services.pricing.AppliedPromotion;
import backend.services.pricing.LineBreakdown;
import backend.services.pricing.PricingResult;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PricingQuoteServiceImplTest {

    private static final UUID PRODUCT_ID = TestIds.uuid(1);
    private static final UUID BUNDLE_ID  = TestIds.uuid(2);
    private static final UUID VARIANT_ID = TestIds.uuid(3);
    private static final UUID COMPANY_ID = TestIds.uuid(4);
    private static final UUID USER_ID    = TestIds.uuid(5);

    private PricingEngine           pricingEngine;
    private ProductRepository       productRepository;
    private ProductVariantRepository variantRepository;
    private BundleRepository        bundleRepository;
    private UserRepository          userRepository;

    private PricingQuoteServiceImpl service;

    @BeforeEach
    void setUp() {
        pricingEngine     = mock(PricingEngine.class);
        productRepository = mock(ProductRepository.class);
        variantRepository = mock(ProductVariantRepository.class);
        bundleRepository  = mock(BundleRepository.class);
        userRepository    = mock(UserRepository.class);

        service = new PricingQuoteServiceImpl(
                pricingEngine, productRepository, variantRepository,
                bundleRepository, userRepository);
    }

    @Test
    void quote_emptyItems_throwsBadRequestException() {
        PricingQuoteRequest req = new PricingQuoteRequest();
        req.setItems(List.of());

        assertThrows(BadRequestException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_bundleNotFound_throwsResourceNotFoundException() {
        PricingQuoteRequest.Item item = new PricingQuoteRequest.Item();
        item.setBundleId(BUNDLE_ID);
        item.setQuantity(1);
        PricingQuoteRequest req = request(item);

        when(bundleRepository.findById(BUNDLE_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_bundleNotActive_throwsBadRequestException() {
        PricingQuoteRequest.Item item = new PricingQuoteRequest.Item();
        item.setBundleId(BUNDLE_ID);
        item.setQuantity(1);
        PricingQuoteRequest req = request(item);

        ProductBundle bundle = bundle();
        bundle.setStatus(ProductStatus.DRAFT);
        when(bundleRepository.findById(BUNDLE_ID)).thenReturn(Optional.of(bundle));

        assertThrows(BadRequestException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_productNotFound_throwsResourceNotFoundException() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));

        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_productNotActive_throwsBadRequestException() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));

        Product product = product();
        product.setStatus(ProductStatus.DRAFT);
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product));

        assertThrows(BadRequestException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_productWithVariant_usesVariantPrice() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, VARIANT_ID));

        Product product = product();
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product));

        ProductVariant variant = new ProductVariant();
        variant.setId(VARIANT_ID);
        variant.setPrice(new BigDecimal("29.99"));
        when(variantRepository.findByIdAndProductId(VARIANT_ID, PRODUCT_ID)).thenReturn(Optional.of(variant));
        when(pricingEngine.quote(any())).thenReturn(emptyResult());

        service.quote(req, null);

        verify(variantRepository).findByIdAndProductId(VARIANT_ID, PRODUCT_ID);
    }

    @Test
    void quote_productWithoutVariant_usesProductPrice() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));

        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        when(pricingEngine.quote(any())).thenReturn(emptyResult());

        service.quote(req, null);

        verify(variantRepository, never()).findByIdAndProductId(any(), any());
    }

    @Test
    void quote_anonymousUser_doesNotCallUserRepository() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        when(pricingEngine.quote(any())).thenReturn(emptyResult());

        service.quote(req, null);

        verify(userRepository, never()).findSegmentIdsByUserId(any());
    }

    @Test
    void quote_authenticatedUser_callsUserRepositoryForSegments() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        when(userRepository.findSegmentIdsByUserId(USER_ID)).thenReturn(List.of());
        when(pricingEngine.quote(any())).thenReturn(emptyResult());

        service.quote(req, USER_ID);

        verify(userRepository).findSegmentIdsByUserId(USER_ID);
    }

    @Test
    void quote_nullCurrency_defaultsToUSD() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));
        req.setCurrency(null);
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        when(pricingEngine.quote(any())).thenReturn(emptyResult());

        PricingQuoteResponse resp = service.quote(req, null);

        assert resp.currency().equals("USD");
    }

    @Test
    void quote_bundleNotListed_throwsBadRequest() {
        PricingQuoteRequest.Item item = new PricingQuoteRequest.Item();
        item.setBundleId(BUNDLE_ID);
        item.setQuantity(1);
        PricingQuoteRequest req = request(item);

        ProductBundle bundle = bundle();
        bundle.setListed(false); // active but not listed
        when(bundleRepository.findById(BUNDLE_ID)).thenReturn(Optional.of(bundle));

        assertThrows(BadRequestException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_variantNotFound_throwsResourceNotFound() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, VARIANT_ID));
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        when(variantRepository.findByIdAndProductId(VARIANT_ID, PRODUCT_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_nullItems_throwsBadRequest() {
        PricingQuoteRequest req = new PricingQuoteRequest();
        req.setItems(null);

        assertThrows(BadRequestException.class, () -> service.quote(req, null));
    }

    @Test
    void quote_bundleHappyPath_returnsResponse() {
        PricingQuoteRequest.Item item = new PricingQuoteRequest.Item();
        item.setBundleId(BUNDLE_ID);
        item.setQuantity(2);
        PricingQuoteRequest req = request(item);

        when(bundleRepository.findById(BUNDLE_ID)).thenReturn(Optional.of(bundle()));
        when(pricingEngine.quote(any())).thenReturn(emptyResult());

        PricingQuoteResponse resp = service.quote(req, null);

        assertNotNull(resp);
        verify(bundleRepository).findById(BUNDLE_ID);
    }

    @Test
    void quote_hiddenProduct_isQuotable_likeOrderCreation() {
        // listed=false hides a product from browse/search, but it stays buyable by direct link.
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));
        Product product = product();
        product.setListed(false);
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product));
        stubEngine();

        PricingQuoteResponse resp = service.quote(req, null);

        assertTrue(resp.availability().get(0).available());
    }

    @Test
    void quote_productNotActive_throwsBadRequest() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));
        Product product = product();
        product.setStatus(ProductStatus.DRAFT);
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product));

        assertThrows(BadRequestException.class, () -> service.quote(req, null));
    }

    // ─── availability ─────────────────────────────────────────────────────────

    @Test
    void availability_outOfStockVariant_isReportedPerLine() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, VARIANT_ID));
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        ProductVariant variant = new ProductVariant();
        variant.setId(VARIANT_ID);
        variant.setPrice(new BigDecimal("12.00"));
        variant.setStock(0);
        when(variantRepository.findByIdAndProductId(VARIANT_ID, PRODUCT_ID)).thenReturn(Optional.of(variant));
        stubEngine();

        LineAvailabilityResponse line = service.quote(req, null).availability().get(0);

        assertFalse(line.available());
        assertEquals(LineAvailabilityResponse.OUT_OF_STOCK, line.reason());
        assertEquals(0, line.availableQuantity());
    }

    @Test
    void availability_variantNotPurchasable() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, VARIANT_ID));
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        ProductVariant variant = new ProductVariant();
        variant.setPrice(new BigDecimal("12.00"));
        variant.setStock(10);
        variant.setPurchasable(false);
        when(variantRepository.findByIdAndProductId(VARIANT_ID, PRODUCT_ID)).thenReturn(Optional.of(variant));
        stubEngine();

        assertEquals(LineAvailabilityResponse.NOT_PURCHASABLE, service.quote(req, null).availability().get(0).reason());
    }

    @Test
    void availability_productWithVariants_requiresAVariant() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        when(variantRepository.existsByProductId(PRODUCT_ID)).thenReturn(true);
        stubEngine();

        assertEquals(LineAvailabilityResponse.VARIANT_REQUIRED, service.quote(req, null).availability().get(0).reason());
    }

    @Test
    void availability_preorderItem_needsTheCompanySwitchToo() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, null));
        Product product = product();
        product.setStock(0);
        product.setPreorderEnabled(true);
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product));
        stubEngine();

        // Company pre-orders are off by default: order creation would reject this line.
        assertEquals(LineAvailabilityResponse.OUT_OF_STOCK, service.quote(req, null).availability().get(0).reason());

        product.getCompany().setPreordersEnabled(true);
        assertTrue(service.quote(req, null).availability().get(0).available());
    }

    @Test
    void availability_preorderVariant_needsTheCompanySwitchToo() {
        PricingQuoteRequest req = request(productItem(PRODUCT_ID, VARIANT_ID));
        Product product = product();
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product));
        ProductVariant variant = new ProductVariant();
        variant.setPrice(new BigDecimal("12.00"));
        variant.setStock(0);
        variant.setPreorderEnabled(true);
        when(variantRepository.findByIdAndProductId(VARIANT_ID, PRODUCT_ID)).thenReturn(Optional.of(variant));
        stubEngine();

        assertFalse(service.quote(req, null).availability().get(0).available());

        product.getCompany().setPreordersEnabled(true);
        assertTrue(service.quote(req, null).availability().get(0).available());
    }

    @Test
    void availability_duplicateLines_areCheckedAgainstCombinedDemand() {
        PricingQuoteRequest.Item first = productItem(PRODUCT_ID, VARIANT_ID);
        first.setQuantity(3);
        PricingQuoteRequest.Item second = productItem(PRODUCT_ID, VARIANT_ID);
        second.setQuantity(3);
        PricingQuoteRequest req = new PricingQuoteRequest();
        req.setItems(List.of(first, second));
        when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product()));
        ProductVariant variant = new ProductVariant();
        variant.setPrice(new BigDecimal("12.00"));
        variant.setStock(5);
        when(variantRepository.findByIdAndProductId(VARIANT_ID, PRODUCT_ID)).thenReturn(Optional.of(variant));
        stubEngine();

        List<LineAvailabilityResponse> lines = service.quote(req, null).availability();

        // 3 + 3 > 5: neither line can be ordered as requested, though each fits on its own.
        assertEquals(2, lines.size());
        for (int i = 0; i < 2; i++) {
            assertEquals(i, lines.get(i).index());
            assertFalse(lines.get(i).available());
            assertEquals(LineAvailabilityResponse.INSUFFICIENT_STOCK, lines.get(i).reason());
            assertEquals(5, lines.get(i).availableQuantity());
        }
    }

    @Test
    void stockAvailability_rules() {
        assertTrue(PricingQuoteServiceImpl.stockAvailability(0, 3, null, false).available(), "untracked");
        assertTrue(PricingQuoteServiceImpl.stockAvailability(0, 3, 3, false).available(), "exact stock");
        assertTrue(PricingQuoteServiceImpl.stockAvailability(0, 3, 0, true).available(), "backorder/pre-order");
        LineAvailabilityResponse short_ = PricingQuoteServiceImpl.stockAvailability(1, 3, 2, false);
        assertFalse(short_.available());
        assertEquals(LineAvailabilityResponse.INSUFFICIENT_STOCK, short_.reason());
        assertEquals(2, short_.availableQuantity());
        assertEquals(1, short_.index());
    }

    private void stubEngine() {
        when(userRepository.findSegmentIdsByUserId(any())).thenReturn(List.of());
        when(pricingEngine.quote(any())).thenReturn(new PricingResult(
                List.of(), List.of(), BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO, null,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO,
                backend.models.enums.TaxSource.NONE, BigDecimal.TEN, List.of()));
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private PricingQuoteRequest request(PricingQuoteRequest.Item item) {
        PricingQuoteRequest req = new PricingQuoteRequest();
        req.setItems(List.of(item));
        return req;
    }

    private PricingQuoteRequest.Item productItem(UUID productId, UUID variantId) {
        PricingQuoteRequest.Item item = new PricingQuoteRequest.Item();
        item.setProductId(productId);
        item.setVariantId(variantId);
        item.setQuantity(1);
        return item;
    }

    private Product product() {
        Company company = new Company();
        company.setId(COMPANY_ID);

        Product p = new Product();
        p.setId(PRODUCT_ID);
        p.setStatus(ProductStatus.ACTIVE);
        p.setListed(true);
        p.setPrice(new BigDecimal("49.99"));
        p.setCompany(company);
        return p;
    }

    private ProductBundle bundle() {
        Company company = new Company();
        company.setId(COMPANY_ID);

        ProductBundle b = new ProductBundle();
        b.setId(BUNDLE_ID);
        b.setStatus(ProductStatus.ACTIVE);
        b.setListed(true);
        b.setPrice(new BigDecimal("99.00"));
        b.setCompany(company);
        return b;
    }

    private PricingResult emptyResult() {
        return new PricingResult(
                List.of(), List.of(),
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                null, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, backend.models.enums.TaxSource.NONE,
                BigDecimal.ZERO,
                List.of());
    }
}
