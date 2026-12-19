package backend.services.impl.orders;

import backend.dtos.requests.order.CreateOrderRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class OrderRequestKeysTest {

    @Test
    void fingerprintIgnoresTheStepUpToken() {
        CreateOrderRequest first = request("SAVE10");
        CreateOrderRequest confirmed = request("SAVE10");
        confirmed.setRiskVerificationToken("token");

        assertEquals(OrderRequestKeys.fingerprint(first), OrderRequestKeys.fingerprint(confirmed));
    }

    @Test
    void fingerprintChangesWithTheOrder() {
        assertNotEquals(OrderRequestKeys.fingerprint(request("SAVE10")), OrderRequestKeys.fingerprint(request("SAVE20")));
    }

    private static CreateOrderRequest request(String coupon) {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setCouponCode(coupon);
        return request;
    }
}
