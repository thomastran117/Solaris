package backend.services.intf.customers;

import java.time.Duration;
import java.util.UUID;
import backend.dtos.requests.credit.IssueCreditRequest;
import backend.dtos.responses.credit.CreditBalanceResponse;
import backend.dtos.responses.credit.CreditEntryResponse;

public interface CustomerCreditService {

    /**
     * Issues store credit to a customer. Creates a positive ledger entry.
     *
     * @param userId            the customer receiving the credit
     * @param request           amount, type, reason, and optional expiry
     * @param issuedByUserId    staff member authorising the issuance
     * @param sourceTicketId    optional linked ticket ID
     * @param sourceOrderIssueId optional linked order issue ID
     * @return the new ledger entry
     */
    CreditEntryResponse issueCredit(UUID userId, IssueCreditRequest request,
                                    UUID issuedByUserId, UUID sourceTicketId, UUID sourceOrderIssueId);

    /** Returns the customer's current balance and full ledger history. */
    CreditBalanceResponse getBalance(UUID userId);

    /** What the customer can spend now, in USD cents. Never negative. */
    long getSpendableCents(UUID userId);

    /**
     * Spends credit on an order, earliest expiry first.
     *
     * @throws backend.exceptions.http.BadRequestException when the balance is too low
     */
    void redeemCredit(UUID userId, UUID orderId, long amountCents);

    /** Credit already given back for an order. */
    long getRefundedCents(UUID orderId);

    /**
     * Gives back credit that was spent on an order, with the expiry it had. Never gives back more
     * than is left, so repeating a full refund does nothing.
     *
     * @param amountCents     null gives back everything that is left
     * @param minimumValidity extends an expiry that is closer than this; zero to leave it alone
     */
    void refundOrderCredit(UUID orderId, Long amountCents, Duration minimumValidity);

    /**
     * Reverses a credit entry by appending an offsetting REVERSED entry.
     * Staff-only; caller must validate the actor role before calling.
     */
    CreditEntryResponse reverseCredit(UUID creditEntryId, UUID actorUserId);

    /** Scheduled job: expires credits past their expiry date. */
    void expireCredits();
}
