package backend.services.impl.checkout;

import backend.configurations.environment.EnvironmentSetting;
import backend.dtos.requests.checkout.CheckoutShippingRequest;
import backend.dtos.requests.order.CreateOrderRequest;
import backend.dtos.requests.order.CreateOrderRequest.KitSelectionRequest;
import backend.dtos.requests.order.CreateOrderRequest.OrderItemRequest;
import backend.dtos.responses.checkout.CheckoutShippingResponse;
import backend.dtos.shipping.ShippingRate;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ShippingRateExpiredException;
import backend.models.core.InventoryLocation;
import backend.models.core.Product;
import backend.models.enums.ProductStatus;
import backend.models.enums.ProductType;
import backend.repositories.BundleRepository;
import backend.repositories.InventoryLocationRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.services.impl.shipping.ParcelRequests;
import backend.services.intf.CacheService;
import backend.services.intf.checkout.CheckoutShippingService;
import backend.services.intf.shipping.ShippingRateService;
import backend.utilities.TokenHashing;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Shipping prices for a cart, before anything is reserved. The prices live in Redis only: losing
 * them makes the buyer fetch new ones, never pay a different amount.
 */
@Service
public class CheckoutShippingServiceImpl implements CheckoutShippingService {

    private static final Duration QUOTE_TTL = Duration.ofMinutes(30);
    private static final String KEY_PREFIX = "checkout:shipping-quote:";

    private final ShippingRateService shippingRateService;
    private final ProductRepository productRepository;
    private final BundleRepository bundleRepository;
    private final ProductKitRepository kitRepository;
    private final InventoryLocationRepository locationRepository;
    private final CacheService cacheService;
    private final ObjectMapper objectMapper;
    private final EnvironmentSetting environmentSetting;

    public CheckoutShippingServiceImpl(
            ShippingRateService shippingRateService,
            ProductRepository productRepository,
            BundleRepository bundleRepository,
            ProductKitRepository kitRepository,
            InventoryLocationRepository locationRepository,
            CacheService cacheService,
            ObjectMapper objectMapper,
            EnvironmentSetting environmentSetting) {
        this.shippingRateService = shippingRateService;
        this.productRepository = productRepository;
        this.bundleRepository = bundleRepository;
        this.kitRepository = kitRepository;
        this.locationRepository = locationRepository;
        this.cacheService = cacheService;
        this.objectMapper = objectMapper;
        this.environmentSetting = environmentSetting;
    }

    /** What is stored in Redis. {@code fingerprint} ties the prices to one cart and address. */
    record StoredQuote(String fingerprint, List<ShippingRate> rates) {}

    @Override
    public CheckoutShippingResponse quote(CheckoutShippingRequest request) {
        Map<UUID, Product> products = productRepository.findAllById(request.getItems().stream()
                        .map(OrderItemRequest::getProductId).filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(Product::getId, Function.identity()));

        List<ParcelRequests.Line> parcel = new ArrayList<>();
        UUID originCompanyId = null;
        for (OrderItemRequest item : request.getItems()) {
            Product product = null;
            UUID companyId;
            if (item.getProductId() != null) {
                product = products.get(item.getProductId());
                if (product == null || product.getStatus() != ProductStatus.ACTIVE) throw unavailable();
                if (product.getProductType() == ProductType.GIFT_CARD) continue;
                companyId = product.getCompany().getId();
            } else if (item.getBundleId() != null) {
                companyId = bundleRepository.findById(item.getBundleId())
                        .orElseThrow(CheckoutShippingServiceImpl::unavailable).getCompany().getId();
            } else if (item.getKitId() != null) {
                companyId = kitRepository.findById(item.getKitId())
                        .orElseThrow(CheckoutShippingServiceImpl::unavailable).getCompany().getId();
            } else {
                throw new BadRequestException("Each item must specify a productId, a bundleId, or a kitId");
            }
            parcel.add(new ParcelRequests.Line(product, item.getQuantity()));
            if (originCompanyId == null) originCompanyId = companyId;
        }
        if (parcel.isEmpty()) {
            return new CheckoutShippingResponse(false, null, null, List.of());
        }

        // The whole cart is priced as one parcel from the first seller, also when there are several.
        InventoryLocation origin = locationRepository
                .findFirstByCompanyIdAndActiveTrueOrderByDisplayOrderAscNameAsc(originCompanyId).orElse(null);
        List<ShippingRate> rates = shippingRateService.getRates(ParcelRequests.of(
                origin,
                new ParcelRequests.Address(request.getShipStreet(), request.getShipStreet2(), request.getShipCity(),
                        request.getShipState(), request.getShipPostalCode(), request.getShipCountry()),
                parcel,
                environmentSetting.getEasyPost().getDefaultWeightGrams(),
                request.getCurrency()));

        String quoteId = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now().plus(QUOTE_TTL);
        cacheService.set(KEY_PREFIX + quoteId, write(new StoredQuote(
                fingerprint(request.getItems(), request.getCurrency(), request.getShipStreet(),
                        request.getShipStreet2(), request.getShipCity(), request.getShipState(),
                        request.getShipPostalCode(), request.getShipCountry()),
                rates)), QUOTE_TTL.toSeconds());
        return new CheckoutShippingResponse(true, quoteId, expiresAt, rates);
    }

    @Override
    public ShippingRate requireRate(CreateOrderRequest request) {
        if (request.getShippingQuoteId() == null || request.getShippingRateId() == null) {
            throw new ShippingRateExpiredException();
        }
        String stored = cacheService.get(KEY_PREFIX + request.getShippingQuoteId());
        if (stored == null) throw new ShippingRateExpiredException();
        StoredQuote quote = read(stored);
        String fingerprint = fingerprint(request.getItems(), request.getCurrency(), request.getShipStreet(),
                request.getShipStreet2(), request.getShipCity(), request.getShipState(),
                request.getShipPostalCode(), request.getShipCountry());
        if (!quote.fingerprint().equals(fingerprint)) throw new ShippingRateExpiredException();
        return quote.rates().stream()
                .filter(rate -> rate.rateId().equals(request.getShippingRateId()))
                .findFirst()
                .orElseThrow(ShippingRateExpiredException::new);
    }

    private static BadRequestException unavailable() {
        return new BadRequestException("An item in this cart is no longer available");
    }

    /** Neither the order of the items nor the case and spacing of the address matter. */
    private static String fingerprint(List<OrderItemRequest> items, String currency, String... address) {
        String cart = items.stream()
                .map(CheckoutShippingServiceImpl::describe)
                .sorted()
                .collect(Collectors.joining(";"));
        return TokenHashing.sha256(cart + "|" + Stream.concat(Stream.of(currency != null ? currency : "USD"), Stream.of(address))
                .map(CheckoutShippingServiceImpl::normalize)
                .collect(Collectors.joining("|")));
    }

    private static String describe(OrderItemRequest item) {
        String selections = item.getKitSelections() == null ? "" : item.getKitSelections().stream()
                .sorted(Comparator.comparing(KitSelectionRequest::getSlotId))
                .map(s -> s.getSlotId() + "=" + s.getProductId() + "/" + s.getVariantId() + "x" + s.getQuantity())
                .collect(Collectors.joining(","));
        return item.getProductId() + ":" + item.getVariantId() + ":" + item.getBundleId() + ":" + item.getKitId()
                + ":" + selections + "x" + item.getQuantity();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private String write(StoredQuote quote) {
        try {
            return objectMapper.writeValueAsString(quote);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not store the shipping quote", e);
        }
    }

    private StoredQuote read(String json) {
        try {
            return objectMapper.readValue(json, StoredQuote.class);
        } catch (JsonProcessingException e) {
            throw new ShippingRateExpiredException();
        }
    }
}
