package backend.services.pricing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RedeemablePointsTest {

    private final RedeemablePoints points = new RedeemablePoints(5000, 1000, 100, 1);

    @Test
    void leavesNothingOrEnoughToCharge() {
        assertEquals(1000, points.limit(Integer.MAX_VALUE, discount -> 1000 - discount, 50), "nothing left");
        assertEquals(1000, points.limit(1000, discount -> 1200 - discount, 50), "enough left");
        // 10.00 of goods and 0.20 shipping: 0.50 has to stay.
        assertEquals(970, points.limit(1000, discount -> 1020 - discount, 50));
        // With 5% Premium a point given up adds less than its value.
        int withPremium = points.limit(1000, discount -> 20 + Math.round((1000 - discount) * 0.95), 50);
        assertEquals(968, withPremium);
    }

    @Test
    void usesNoneWhenTooFewWouldRemain() {
        assertEquals(0, points.limit(99, discount -> 1000 - discount, 50));
        assertEquals(0, points.limit(110, discount -> 130 - discount, 50));
        assertEquals(0, RedeemablePoints.NONE.limit(500, discount -> 1000, 50));
    }
}
