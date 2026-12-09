package backend.models.enums;

public enum CreditEntryType {
    COMPENSATION_ISSUED,
    MANUAL_ADJUSTMENT,
    REDEEMED,
    /** Credit spent on an order, given back when the order was cancelled or refunded. */
    ORDER_REFUND,
    EXPIRED,
    REVERSED,
    LOYALTY_CASHBACK,
    GIFT_CARD_CREDIT
}
