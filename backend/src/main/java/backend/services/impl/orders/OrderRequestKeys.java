package backend.services.impl.orders;

import backend.dtos.requests.order.CreateOrderRequest;
import backend.utilities.TokenHashing;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.UUID;

/** How an {@code Idempotency-Key} and the request it belongs to are stored. */
final class OrderRequestKeys {

    /** Nulls are left out so that adding an optional field does not change existing fingerprints. */
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .serializationInclusion(JsonInclude.Include.NON_NULL)
            .build();

    private OrderRequestKeys() {}

    static String userScope(UUID userId) {
        return "user:" + userId;
    }

    static String guestScope(String contactEmail) {
        return "guest:" + TokenHashing.sha256(contactEmail);
    }

    static String keyHash(String idempotencyKey) {
        return TokenHashing.sha256(idempotencyKey);
    }

    static String fingerprint(CreateOrderRequest request) {
        ObjectNode body = MAPPER.valueToTree(request);
        // Differs between attempts at the same order: it is only known after the risk step-up.
        body.remove("riskVerificationToken");
        // Fetching the shipping prices again does not make it another order.
        body.remove("shippingQuoteId");
        try {
            return TokenHashing.sha256(MAPPER.writeValueAsString(body));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not fingerprint the order request", e);
        }
    }
}
