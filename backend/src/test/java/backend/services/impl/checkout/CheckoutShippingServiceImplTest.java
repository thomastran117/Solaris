package backend.services.impl.checkout;

import backend.configurations.environment.EnvironmentSetting;
import backend.dtos.requests.checkout.CheckoutShippingRequest;
import backend.dtos.requests.order.CreateOrderRequest;
import backend.dtos.requests.order.CreateOrderRequest.KitSelectionRequest;
import backend.dtos.requests.order.CreateOrderRequest.OrderItemRequest;
import backend.dtos.responses.checkout.CheckoutShippingResponse;
import backend.dtos.shipping.ShippingRate;
import backend.dtos.shipping.ShippingRateRequest;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ShippingRateExpiredException;
import backend.models.core.Company;
import backend.models.core.InventoryLocation;
import backend.models.core.Product;
import backend.models.core.ProductKit;
import backend.models.enums.ProductStatus;
import backend.models.enums.ProductType;
import backend.repositories.BundleRepository;
import backend.repositories.InventoryLocationRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.services.intf.CacheService;
import backend.services.intf.shipping.ShippingRateService;
import backend.testutil.TestIds;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CheckoutShippingServiceImplTest {

    private static final UUID PRODUCT_ID = TestIds.uuid(1);
    private static final UUID KIT_ID = TestIds.uuid(2);
    private static final UUID COMPANY_ID = TestIds.uuid(3);
    private static final ShippingRate UPS = new ShippingRate("rate_ups", "UPS", "Ground", "Ground", 4, 599, "USD");

    private final ShippingRateService rates = mock(ShippingRateService.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final ProductKitRepository kits = mock(ProductKitRepository.class);
    private final InventoryLocationRepository locations = mock(InventoryLocationRepository.class);
    private final CacheService cache = mock(CacheService.class);

    private CheckoutShippingServiceImpl service;
    private Product product;

    @BeforeEach
    void setUp() {
        EnvironmentSetting settings = new EnvironmentSetting();
        settings.getEasyPost().setDefaultWeightGrams(500);
        service = new CheckoutShippingServiceImpl(rates, products, mock(BundleRepository.class), kits, locations,
                cache, new ObjectMapper(), settings);

        Company company = new Company();
        company.setId(COMPANY_ID);
        product = new Product();
        product.setId(PRODUCT_ID);
        product.setCompany(company);
        product.setStatus(ProductStatus.ACTIVE);
        product.setWeightGrams(200);
        product.setLengthCm(30);
        when(products.findAllById(any())).thenReturn(List.of(product));
        ProductKit kit = new ProductKit();
        kit.setCompany(company);
        when(kits.findById(KIT_ID)).thenReturn(Optional.of(kit));
        InventoryLocation origin = new InventoryLocation();
        origin.setPostalCode("98101");
        when(locations.findFirstByCompanyIdAndActiveTrueOrderByDisplayOrderAscNameAsc(COMPANY_ID))
                .thenReturn(Optional.of(origin));
        when(rates.getRates(any())).thenReturn(List.of(UPS));
    }

    @Test
    void quote_pricesTheCartAsOneParcel() {
        CheckoutShippingResponse response = service.quote(request(productLine(2), kitLine()));

        ArgumentCaptor<ShippingRateRequest> parcel = ArgumentCaptor.forClass(ShippingRateRequest.class);
        verify(rates).getRates(parcel.capture());
        assertEquals(2 * 200 + 500, parcel.getValue().weightGrams(), "kits use the default weight");
        assertEquals(30, parcel.getValue().lengthCm());
        assertEquals(30, parcel.getValue().heightCm(), "three items of the default height");
        assertEquals("98101", parcel.getValue().fromPostalCode());
        assertEquals(List.of(UPS), response.rates());
    }

    @Test
    void quote_skipsCarriersWhenNothingIsShipped() {
        product.setProductType(ProductType.GIFT_CARD);

        assertFalse(service.quote(request(productLine(1))).shippingRequired());
        verify(rates, never()).getRates(any());
        verify(cache, never()).set(anyString(), anyString(), anyLong());
    }

    @Test
    void quote_rejectsItemsThatAreGone() {
        product.setStatus(ProductStatus.DRAFT);
        CheckoutShippingRequest withdrawn = request(productLine(1));
        assertThrows(BadRequestException.class, () -> service.quote(withdrawn));

        OrderItemRequest empty = new OrderItemRequest();
        empty.setQuantity(1);
        CheckoutShippingRequest nothing = request(empty);
        assertThrows(BadRequestException.class, () -> service.quote(nothing));
    }

    @Test
    void requireRate_acceptsTheSameCartInAnyOrder() {
        CreateOrderRequest order = quotedOrder(kitLine(), productLine(2));

        assertEquals(UPS, service.requireRate(order));

        order.setShipCity("  SPRINGFIELD ");
        assertEquals(UPS, service.requireRate(order));
    }

    @Test
    void requireRate_refusesAnythingElse() {
        CreateOrderRequest order = quotedOrder(kitLine(), productLine(2));

        order.setShippingRateId("rate_other");
        assertExpired(order);
        order.setShippingRateId(null);
        assertExpired(order);
        order.setShippingRateId("rate_ups");
        order.setItems(List.of(kitLine(), productLine(3)));
        assertExpired(order);
        order.setItems(List.of(kitLine(), productLine(2)));
        order.setShipPostalCode("10001");
        assertExpired(order);
        when(cache.get(anyString())).thenReturn("not json");
        assertExpired(order);
        when(cache.get(anyString())).thenReturn(null);
        assertExpired(order);
    }

    private void assertExpired(CreateOrderRequest order) {
        ShippingRateExpiredException e =
                assertThrows(ShippingRateExpiredException.class, () -> service.requireRate(order));
        assertEquals("SHIPPING_RATE_EXPIRED", e.errorCode());
    }

    /** Quotes product then kit, and returns an order for {@code items} that uses that quote. */
    private CreateOrderRequest quotedOrder(OrderItemRequest... items) {
        CheckoutShippingResponse quote = service.quote(request(productLine(2), kitLine()));
        ArgumentCaptor<String> stored = ArgumentCaptor.forClass(String.class);
        verify(cache).set(anyString(), stored.capture(), anyLong());
        when(cache.get(anyString())).thenReturn(stored.getValue());

        CreateOrderRequest order = new CreateOrderRequest();
        order.setItems(List.of(items));
        order.setShippingQuoteId(quote.shippingQuoteId());
        order.setShippingRateId("rate_ups");
        order.setShipStreet("1 Main St");
        order.setShipCity("Springfield");
        order.setShipState("IL");
        order.setShipPostalCode("62701");
        order.setShipCountry("US");
        return order;
    }

    private static CheckoutShippingRequest request(OrderItemRequest... items) {
        CheckoutShippingRequest request = new CheckoutShippingRequest();
        request.setItems(List.of(items));
        request.setShipStreet("1 Main St");
        request.setShipCity("Springfield");
        request.setShipState("IL");
        request.setShipPostalCode("62701");
        request.setShipCountry("US");
        return request;
    }

    private static OrderItemRequest productLine(int quantity) {
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(PRODUCT_ID);
        item.setQuantity(quantity);
        return item;
    }

    private static OrderItemRequest kitLine() {
        KitSelectionRequest selection = new KitSelectionRequest();
        selection.setSlotId(TestIds.uuid(7));
        selection.setProductId(PRODUCT_ID);
        OrderItemRequest item = new OrderItemRequest();
        item.setKitId(KIT_ID);
        item.setKitSelections(List.of(selection));
        item.setQuantity(1);
        return item;
    }
}
