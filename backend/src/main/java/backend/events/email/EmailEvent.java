package backend.events.email;

import backend.dtos.responses.order.OrderResponse;
import backend.dtos.responses.support.TicketMessageResponse;
import backend.dtos.responses.support.TicketResponse;
import backend.models.enums.AnnouncementType;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.List;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = EmailEvent.VerificationEmail.class,       name = "VERIFICATION"),
    @JsonSubTypes.Type(value = EmailEvent.DeviceVerificationEmail.class, name = "DEVICE_VERIFICATION"),
    @JsonSubTypes.Type(value = EmailEvent.OrderReceiptEmail.class,       name = "ORDER_RECEIPT"),
    @JsonSubTypes.Type(value = EmailEvent.LowStockAlertEmail.class,      name = "LOW_STOCK_ALERT"),
    @JsonSubTypes.Type(value = EmailEvent.TicketCreatedEmail.class,      name = "TICKET_CREATED"),
    @JsonSubTypes.Type(value = EmailEvent.TicketReplyEmail.class,        name = "TICKET_REPLY"),
    @JsonSubTypes.Type(value = EmailEvent.CreditIssuedEmail.class,       name = "CREDIT_ISSUED"),
    @JsonSubTypes.Type(value = EmailEvent.ReplacementOrderEmail.class,   name = "REPLACEMENT_ORDER"),
    @JsonSubTypes.Type(value = EmailEvent.BackInStockEmail.class,        name = "BACK_IN_STOCK"),
    @JsonSubTypes.Type(value = EmailEvent.TeamInviteEmail.class,         name = "TEAM_INVITE"),
    @JsonSubTypes.Type(value = EmailEvent.AnnouncementEmail.class,       name = "ANNOUNCEMENT"),
    @JsonSubTypes.Type(value = EmailEvent.AbandonedCartEmail.class,      name = "ABANDONED_CART"),
    @JsonSubTypes.Type(value = EmailEvent.QuestionPostedEmail.class,     name = "QUESTION_POSTED"),
    @JsonSubTypes.Type(value = EmailEvent.GiftCardIssuedEmail.class,    name = "GIFT_CARD_ISSUED"),
    @JsonSubTypes.Type(value = EmailEvent.PriceDropEmail.class,         name = "PRICE_DROP"),
    @JsonSubTypes.Type(value = EmailEvent.DeliverySlotUnavailableEmail.class, name = "DELIVERY_SLOT_UNAVAILABLE"),
    @JsonSubTypes.Type(value = EmailEvent.MarketingWorkflowEmail.class,       name = "MARKETING_WORKFLOW"),
    @JsonSubTypes.Type(value = EmailEvent.PurchaseOrderEmail.class,           name = "PURCHASE_ORDER"),
    @JsonSubTypes.Type(value = EmailEvent.QuoteReceivedEmail.class,           name = "QUOTE_RECEIVED"),
    @JsonSubTypes.Type(value = EmailEvent.QuoteRespondedEmail.class,          name = "QUOTE_RESPONDED"),
    @JsonSubTypes.Type(value = EmailEvent.InvoiceIssuedEmail.class,           name = "INVOICE_ISSUED"),
    @JsonSubTypes.Type(value = EmailEvent.MfaOtpEmail.class,                  name = "MFA_OTP"),
    @JsonSubTypes.Type(value = EmailEvent.DisputeAlertEmail.class,            name = "DISPUTE_ALERT"),
    @JsonSubTypes.Type(value = EmailEvent.CheckoutVerificationEmail.class,    name = "CHECKOUT_VERIFICATION"),
    @JsonSubTypes.Type(value = EmailEvent.GuestOrderLinkEmail.class,          name = "GUEST_ORDER_LINK"),
    @JsonSubTypes.Type(value = EmailEvent.PasswordResetEmail.class,           name = "PASSWORD_RESET"),
})
public sealed interface EmailEvent
        permits EmailEvent.VerificationEmail,
                EmailEvent.DeviceVerificationEmail,
                EmailEvent.OrderReceiptEmail,
                EmailEvent.LowStockAlertEmail,
                EmailEvent.TicketCreatedEmail,
                EmailEvent.TicketReplyEmail,
                EmailEvent.CreditIssuedEmail,
                EmailEvent.ReplacementOrderEmail,
                EmailEvent.BackInStockEmail,
                EmailEvent.TeamInviteEmail,
                EmailEvent.AnnouncementEmail,
                EmailEvent.AbandonedCartEmail,
                EmailEvent.QuestionPostedEmail,
                EmailEvent.GiftCardIssuedEmail,
                EmailEvent.PriceDropEmail,
                EmailEvent.DeliverySlotUnavailableEmail,
                EmailEvent.MarketingWorkflowEmail,
                EmailEvent.PurchaseOrderEmail,
                EmailEvent.QuoteReceivedEmail,
                EmailEvent.QuoteRespondedEmail,
                EmailEvent.InvoiceIssuedEmail,
                EmailEvent.MfaOtpEmail,
                EmailEvent.DisputeAlertEmail,
                EmailEvent.CheckoutVerificationEmail,
                EmailEvent.GuestOrderLinkEmail,
                EmailEvent.PasswordResetEmail {

    /**
     * Identifies the email itself rather than the Kafka message, for events that may be published
     * more than once (an outbox relay whose transaction rolled back after Kafka accepted the
     * message). The consumer sends each key once. {@code null}: deduplicate by Kafka offset only.
     */
    default String deliveryKey() {
        return null;
    }

    record VerificationEmail(
        String toEmail,
        String token
    ) implements EmailEvent {}

    /**
     * Risk step-up at checkout: links back to the checkout with the token so the
     * buyer can resubmit. Uses the same single-use token store as account
     * verification, but must not land on /verify-email, which would consume it.
     */
    record CheckoutVerificationEmail(
        String toEmail,
        String token
    ) implements EmailEvent {}

    record GuestOrderLinkEmail(
        String toEmail,
        java.util.UUID orderId,
        String token
    ) implements EmailEvent {}

    /**
     * Password reset link. The token travels in the URL fragment (/reset-password#token=…)
     * so it never reaches a server log or a Referer header.
     */
    record PasswordResetEmail(
        String toEmail,
        String token,
        long expiresInMinutes
    ) implements EmailEvent {}

    record DeviceVerificationEmail(
        String toEmail,
        String token,
        String browser,
        String os,
        String ip
    ) implements EmailEvent {}

    /**
     * @param guestOrderToken set for guest orders: the access token for the link in the email
     * @param deliveryKey     set by the order email outbox, so a republished receipt is sent once
     */
    record OrderReceiptEmail(
        String toEmail,
        String firstName,
        OrderResponse order,
        String guestOrderToken,
        String deliveryKey
    ) implements EmailEvent {
        public OrderReceiptEmail(String toEmail, String firstName, OrderResponse order) {
            this(toEmail, firstName, order, null, null);
        }
    }

    record LowStockAlertEmail(
        String toEmail,
        String firstName,
        java.util.UUID productId,
        String productName,
        java.util.UUID variantId,
        String variantSku,
        int currentStock,
        Integer threshold,
        boolean outOfStock
    ) implements EmailEvent {}

    record TicketCreatedEmail(
        String toEmail,
        String firstName,
        TicketResponse ticket
    ) implements EmailEvent {}

    record TicketReplyEmail(
        String toEmail,
        String firstName,
        TicketResponse ticket,
        TicketMessageResponse message
    ) implements EmailEvent {}

    record CreditIssuedEmail(
        String toEmail,
        String firstName,
        long amountCents,
        String reason
    ) implements EmailEvent {}

    record ReplacementOrderEmail(
        String toEmail,
        String firstName,
        OrderResponse replacementOrder
    ) implements EmailEvent {}

    record BackInStockEmail(
        String toEmail,
        String firstName,
        java.util.UUID productId,
        String productName,
        java.util.UUID variantId,
        String variantTitle,
        String productUrl
    ) implements EmailEvent {}

    record TeamInviteEmail(
        String toEmail,
        String companyName,
        String role,
        String inviterDisplayName,
        String acceptUrl
    ) implements EmailEvent {}

    record AnnouncementEmail(
        String toEmail,
        String firstName,
        java.util.UUID companyId,
        String companyName,
        java.util.UUID announcementId,
        String announcementTitle,
        String announcementBody,
        AnnouncementType announcementType
    ) implements EmailEvent {}

    record AbandonedItem(
        java.util.UUID productId,
        String name,
        String imageUrl,
        long priceCents
    ) {}

    record AbandonedCartEmail(
        String toEmail,
        String firstName,
        java.util.UUID userId,
        java.util.UUID orderId,
        List<AbandonedItem> items
    ) implements EmailEvent {}

    record QuestionPostedEmail(
        java.util.UUID vendorUserId,
        String toEmail,
        String vendorFirstName,
        String productName,
        String questionText,
        java.util.UUID questionId
    ) implements EmailEvent {}

    record GiftCardIssuedEmail(
        String toEmail,
        String firstName,
        String giftCardCode,
        int originalValueCents,
        String companyName
    ) implements EmailEvent {}

    record PriceDropEmail(
        java.util.UUID userId,
        String recipientEmail,
        String productName,
        String productUrl,
        int oldPriceCents,
        int newPriceCents
    ) implements EmailEvent {}

    record DeliverySlotUnavailableEmail(
        java.util.UUID userId,
        String recipientEmail,
        String orderReference,
        java.time.LocalDate requestedDate,
        String vendorReason
    ) implements EmailEvent {}

    record MarketingWorkflowEmail(
        String toEmail,
        String firstName,
        java.util.UUID workflowId,
        java.util.UUID companyId,
        String subject,
        String body
    ) implements EmailEvent {}

    record POLineItemSummary(
        String productName,
        String variantSku,
        int orderedQty,
        long unitCostCents
    ) {}

    record PurchaseOrderEmail(
        String supplierEmail,
        String supplierName,
        String companyName,
        String poReference,
        List<POLineItemSummary> items,
        java.time.LocalDate expectedArrival
    ) implements EmailEvent {}

    // ─── B2B / Wholesale Quoting (Feature 12) ──────────────────────────────────

    /** Sent to the vendor when a buyer submits a new quote request. */
    record QuoteReceivedEmail(
        String vendorEmail,
        String vendorName,
        String buyerCompanyName,
        java.util.UUID quoteId,
        long totalCents
    ) implements EmailEvent {}

    /** Sent to the buyer when the vendor approves or counter-proposes a quote. */
    record QuoteRespondedEmail(
        String buyerEmail,
        String buyerName,
        String vendorName,
        java.util.UUID quoteId,
        String responseStatus
    ) implements EmailEvent {}

    record InvoiceLineItem(
        String description,
        int quantity,
        long unitPriceCents,
        long totalPriceCents
    ) {}

    /** Sent to the buyer when a net-terms invoice is issued; a PDF invoice is attached. */
    record InvoiceIssuedEmail(
        String buyerEmail,
        String buyerName,
        String vendorName,
        String invoiceNumber,
        long totalCents,
        java.time.LocalDate dueDate,
        String currency,
        List<InvoiceLineItem> items
    ) implements EmailEvent {}

    /** Sent to the user during MFA enrollment to deliver a 6-digit one-time code. */
    record MfaOtpEmail(
        String toEmail,
        String code
    ) implements EmailEvent {}

    // ─── Chargeback & Dispute Automation (Feature 15) ───────────────────────────

    /**
     * Sent to the support team the moment Stripe reports a new chargeback. The deadline is the
     * point of the alert — evidence not submitted by then loses the dispute automatically.
     *
     * @param orderId          null when the disputed charge could not be mapped to an order
     * @param evidenceDeadline null when Stripe supplied no deadline (e.g. inquiries)
     */
    record DisputeAlertEmail(
        String recipientEmail,
        String stripeDisputeId,
        java.util.UUID orderId,
        long amountCents,
        String currency,
        String reason,
        java.time.Instant evidenceDeadline
    ) implements EmailEvent {}
}
