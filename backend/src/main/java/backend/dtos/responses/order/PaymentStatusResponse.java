package backend.dtos.responses.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * What happened to an order's payment, for the confirmation page. Decided by the server, never by
 * the URL the buyer came back on.
 *
 * @param holdExpiresAt until when the items are held for payment; null once settled
 */
public record PaymentStatusResponse(
        UUID orderId,
        PaymentStatus status,
        String orderStatus,
        BigDecimal totalAmount,
        String currency,
        Instant holdExpiresAt,
        ReceiptStatus receipt) {

    public enum PaymentStatus {
        /** Waiting for the buyer to pay, or for the payment form to be set up. */
        PENDING,
        /** The bank is still deciding. Show no payment form. */
        PROCESSING,
        SUCCEEDED,
        /** The last attempt was declined. The buyer may try again until the hold ends. */
        FAILED_RETRYABLE,
        /** The hold ended without payment. */
        EXPIRED,
        /** The order could not be completed and nothing was charged, or the charge was refunded. */
        FAILED,
        CANCELLED,
        /** Closed, and money is still being returned to the buyer. */
        REFUND_PENDING,
        /** Closed, and every refund owed has gone through. */
        REFUNDED,
        /** A security check is under way; nothing has been charged. */
        UNDER_REVIEW
    }

    public enum ReceiptStatus {
        /** Not paid yet, so no receipt. */
        NONE,
        /** Queued for sending. */
        PENDING,
        SENT
    }
}
