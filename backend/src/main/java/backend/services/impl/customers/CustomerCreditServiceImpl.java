package backend.services.impl.customers;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import backend.dtos.requests.credit.IssueCreditRequest;
import backend.dtos.responses.credit.CreditBalanceResponse;
import backend.dtos.responses.credit.CreditEntryResponse;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.CustomerCredit;
import backend.models.core.User;
import backend.models.enums.CreditEntryType;
import backend.repositories.CustomerCreditRepository;
import backend.repositories.UserRepository;
import backend.services.intf.customers.CustomerCreditService;
import backend.utilities.SecurityUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class CustomerCreditServiceImpl implements CustomerCreditService {

    private static final Logger log = LoggerFactory.getLogger(CustomerCreditServiceImpl.class);

    private final CustomerCreditRepository creditRepository;
    private final UserRepository userRepository;

    public CustomerCreditServiceImpl(CustomerCreditRepository creditRepository, UserRepository userRepository) {
        this.creditRepository = creditRepository;
        this.userRepository = userRepository;
    }

    @Override
    @Transactional
    public CreditEntryResponse issueCredit(UUID userId, IssueCreditRequest request,
                                           UUID issuedByUserId, UUID sourceTicketId, UUID sourceOrderIssueId) {
        if (sourceOrderIssueId != null) {
            java.util.Optional<CustomerCredit> existing = creditRepository.findFirstBySourceOrderIssueId(sourceOrderIssueId);
            if (existing.isPresent()) {
                log.info("Idempotent credit re-request for orderIssue={} — returning existing entry {}",
                        sourceOrderIssueId, existing.get().getId());
                return toResponse(existing.get());
            }
        }

        User customer = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        User issuedBy = userRepository.findById(issuedByUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Staff user not found: " + issuedByUserId));
        SecurityUtils.requireStaff(issuedBy);

        CustomerCredit entry = new CustomerCredit();
        entry.setUser(customer);
        entry.setAmountCents(request.amountCents());
        entry.setType(request.type());
        entry.setReason(request.reason());
        entry.setIssuedBy(issuedBy);
        entry.setSourceTicketId(sourceTicketId);
        entry.setSourceOrderIssueId(sourceOrderIssueId);
        entry.setExpiresAt(request.expiresAt());

        creditRepository.save(entry);
        log.info("Issued {} cents credit to user {} by staff {}", request.amountCents(), userId, issuedByUserId);
        return toResponse(entry);
    }

    @Override
    @Transactional(readOnly = true)
    public CreditBalanceResponse getBalance(UUID userId) {
        userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));

        long balance = creditRepository.sumBalanceByUserId(userId, Instant.now());
        List<CreditEntryResponse> entries = creditRepository
                .findAllByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(this::toResponse)
                .toList();

        return new CreditBalanceResponse(userId, balance, "USD", entries);
    }

    @Override
    @Transactional(readOnly = true)
    public long getSpendableCents(UUID userId) {
        return Math.max(0L, creditRepository.sumBalanceByUserId(userId, Instant.now()));
    }

    @Override
    @Transactional
    public void redeemCredit(UUID userId, UUID orderId, long amountCents) {
        if (amountCents <= 0) {
            throw new BadRequestException("Redemption amount must be greater than zero");
        }

        // Pessimistic lock prevents concurrent double-spend. Read again afterwards: entries added
        // while waiting for the lock are not part of the locked result.
        creditRepository.findAllByUserIdForUpdate(userId);
        List<CustomerCredit> entries = creditRepository.findActiveByUserId(userId, Instant.now());

        Map<UUID, Long> left = new HashMap<>();
        for (CustomerCredit entry : entries) {
            if (entry.getAmountCents() > 0) left.put(entry.getId(), entry.getAmountCents());
        }
        long debt = 0; // negative entries whose credit is unknown or gone
        for (CustomerCredit entry : entries) {
            if (entry.getAmountCents() >= 0) continue;
            if (entry.getSourceCreditId() != null && left.containsKey(entry.getSourceCreditId())) {
                left.merge(entry.getSourceCreditId(), entry.getAmountCents(), Long::sum);
            } else {
                debt -= entry.getAmountCents();
            }
        }

        User customer = userRepository.getReferenceById(userId);
        long needed = amountCents;
        for (CustomerCredit source : entries) {
            long available = left.getOrDefault(source.getId(), 0L);
            long absorbed = Math.min(available, debt);
            debt -= absorbed;
            long spent = Math.min(available - absorbed, needed);
            if (spent <= 0) continue;
            needed -= spent;
            CustomerCredit entry = orderEntry(customer, orderId, -spent, CreditEntryType.REDEEMED, source.getExpiresAt());
            entry.setSourceCreditId(source.getId());
            creditRepository.save(entry);
        }
        if (needed > 0) {
            throw new BadRequestException("Insufficient credit balance. Available: "
                    + (amountCents - needed) + " cents, requested: " + amountCents + " cents");
        }
        log.info("User {} redeemed {} cents credit on order {}", userId, amountCents, orderId);
    }

    @Override
    @Transactional(readOnly = true)
    public long getRefundedCents(UUID orderId) {
        return creditRepository.sumRefundedOnOrder(orderId);
    }

    @Override
    @Transactional
    public void refundOrderCredit(UUID orderId, Long amountCents, Duration minimumValidity) {
        List<CustomerCredit> redemptions = creditRepository.findAllByRedeemedOnOrderId(orderId).stream()
                .filter(entry -> entry.getType() == CreditEntryType.REDEEMED)
                .sorted(Comparator.comparing(CustomerCredit::getExpiresAt,
                        Comparator.nullsFirst(Comparator.reverseOrder())))
                .toList();
        if (redemptions.isEmpty()) return;
        User customer = redemptions.get(0).getUser();
        creditRepository.findAllByUserIdForUpdate(customer.getId());

        long alreadyRefunded = creditRepository.sumRefundedOnOrder(orderId);
        long needed = amountCents != null ? amountCents : Long.MAX_VALUE;
        Instant earliestExpiry = Instant.now().plus(minimumValidity);
        for (CustomerCredit redemption : redemptions) {
            long spent = -redemption.getAmountCents();
            long skipped = Math.min(spent, alreadyRefunded);
            alreadyRefunded -= skipped;
            long refund = Math.min(spent - skipped, needed);
            if (refund <= 0) continue;
            needed -= refund;
            Instant expiresAt = redemption.getExpiresAt();
            if (expiresAt != null && !minimumValidity.isZero() && expiresAt.isBefore(earliestExpiry)) {
                expiresAt = earliestExpiry;
            }
            creditRepository.save(orderEntry(customer, orderId, refund, CreditEntryType.ORDER_REFUND, expiresAt));
            log.info("Returned {} cents credit to user {} for order {}", refund, customer.getId(), orderId);
        }
    }

    private static CustomerCredit orderEntry(User customer, UUID orderId, long amountCents, CreditEntryType type,
                                             Instant expiresAt) {
        CustomerCredit entry = new CustomerCredit();
        entry.setUser(customer);
        entry.setAmountCents(amountCents);
        entry.setType(type);
        entry.setRedeemedOnOrderId(orderId);
        entry.setExpiresAt(expiresAt);
        return entry;
    }

    @Override
    @Transactional
    public CreditEntryResponse reverseCredit(UUID creditEntryId, UUID actorUserId) {
        CustomerCredit original = creditRepository.findById(creditEntryId)
                .orElseThrow(() -> new ResourceNotFoundException("Credit entry not found: " + creditEntryId));

        if (creditRepository.claimForReversal(original.getId()) == 0) {
            throw new BadRequestException("Cannot reverse an already reversed or expired credit entry");
        }

        User actor = userRepository.findById(actorUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Staff user not found: " + actorUserId));
        SecurityUtils.requireStaff(actor);

        CustomerCredit reversal = new CustomerCredit();
        reversal.setUser(original.getUser());
        reversal.setAmountCents(-original.getAmountCents());
        reversal.setType(CreditEntryType.REVERSED);
        reversal.setReason("Reversal of credit entry #" + creditEntryId);
        reversal.setIssuedBy(actor);

        creditRepository.save(reversal);

        log.info("Staff {} reversed credit entry {} for user {}", actorUserId, creditEntryId, original.getUser().getId());
        return toResponse(reversal);
    }

    @Override
    @Transactional
    @Scheduled(cron = "0 0 2 * * *")
    public void expireCredits() {
        List<CustomerCredit> expired = creditRepository.findExpiredCredits(Instant.now());
        int count = 0;
        for (CustomerCredit credit : expired) {
            if (creditRepository.claimForExpiry(credit.getId()) == 0) {
                continue; // already claimed by a concurrent scheduler run
            }
            CustomerCredit expiry = new CustomerCredit();
            expiry.setUser(credit.getUser());
            expiry.setAmountCents(-credit.getAmountCents());
            expiry.setType(CreditEntryType.EXPIRED);
            expiry.setReason("Credit expired — original entry #" + credit.getId());
            creditRepository.save(expiry);
            count++;
        }
        if (count > 0) {
            log.info("Expired {} customer credit entries", count);
        }
    }

    private CreditEntryResponse toResponse(CustomerCredit c) {
        return new CreditEntryResponse(
                c.getId(),
                c.getAmountCents(),
                c.getCurrency(),
                c.getType().name(),
                c.getReason(),
                c.getIssuedBy() != null ? c.getIssuedBy().getId() : null,
                c.getSourceTicketId(),
                c.getSourceOrderIssueId(),
                c.getRedeemedOnOrderId(),
                c.getExpiresAt(),
                c.getCreatedAt()
        );
    }
}
