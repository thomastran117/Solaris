package backend.integration.search;

import backend.events.CompanyProductsIndexRefreshEvent;
import backend.events.ProductIndexEvent;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.Product;
import backend.models.core.SearchIndexOutbox;
import backend.models.core.User;
import backend.models.enums.ProductStatus;
import backend.repositories.CompanyRepository;
import backend.repositories.ProductRepository;
import backend.repositories.SearchIndexOutboxRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #96 — the search-index outbox on real PostgreSQL (the relay is disabled in this profile, so
 * rows stay pending and can be asserted on).
 *
 * <p>Covers what unit tests can't: the row commits or rolls back with the domain change, the
 * native {@code FOR UPDATE SKIP LOCKED} claim never hands the same row to two transactions, and
 * the set-based {@code INSERT … SELECT} enqueue.
 */
class SearchIndexOutboxIT extends AbstractIntegrationIT {

    @Autowired private SearchIndexOutboxRepository outboxRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ApplicationEventPublisher eventPublisher;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void productEvent_insideCommittedTransaction_writesPendingRow() {
        Product product = product(company(), null);

        tx().executeWithoutResult(s -> eventPublisher.publishEvent(
                new ProductIndexEvent(product, product.getCompany().getId())));

        List<SearchIndexOutbox> rows = outboxRepository.findAll();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getAggregateId()).isEqualTo(product.getId());
        assertThat(rows.get(0).getOperation()).isEqualTo(SearchIndexOutbox.OP_UPSERT);
        assertThat(rows.get(0).getPublishedAt()).isNull();
    }

    @Test
    void productEvent_insideRolledBackTransaction_leavesNoRow() {
        Product product = product(company(), null);

        assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
            eventPublisher.publishEvent(new ProductIndexEvent(product, product.getCompany().getId()));
            throw new IllegalStateException("business failure after the change");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(outboxRepository.count()).isZero();
    }

    @Test
    void companyRefresh_enqueuesEveryCompanyProduct_scopedByMarketplace() {
        Company company = company();
        UUID marketplaceA = UUID.randomUUID();
        Product onA = product(company, marketplaceA);
        Product onB = product(company, UUID.randomUUID());
        Product plain = product(company, null);
        product(company(), marketplaceA); // another company — never enqueued

        tx().executeWithoutResult(s -> eventPublisher.publishEvent(
                new CompanyProductsIndexRefreshEvent(company.getId(), marketplaceA)));
        assertThat(outboxRepository.findAll()).extracting(SearchIndexOutbox::getAggregateId)
                .containsExactly(onA.getId());

        outboxRepository.deleteAll();
        tx().executeWithoutResult(s -> eventPublisher.publishEvent(
                new CompanyProductsIndexRefreshEvent(company.getId(), null)));
        assertThat(outboxRepository.findAll())
                .extracting(SearchIndexOutbox::getAggregateId)
                .containsExactlyInAnyOrder(onA.getId(), onB.getId(), plain.getId());
        assertThat(outboxRepository.findAll()).extracting(SearchIndexOutbox::getOperation)
                .containsOnly(SearchIndexOutbox.OP_REFRESH);
    }

    @Test
    void claimDue_skipsRowsLockedByAnotherTransaction_andRowsNotYetDue() throws Exception {
        Instant now = Instant.now();
        SearchIndexOutbox first = outboxRepository.save(
                SearchIndexOutbox.of(SearchIndexOutbox.PRODUCT, UUID.randomUUID(), null, SearchIndexOutbox.OP_UPSERT, now.minusSeconds(2)));
        SearchIndexOutbox second = outboxRepository.save(
                SearchIndexOutbox.of(SearchIndexOutbox.PRODUCT, UUID.randomUUID(), null, SearchIndexOutbox.OP_UPSERT, now.minusSeconds(1)));
        SearchIndexOutbox later = SearchIndexOutbox.of(SearchIndexOutbox.PRODUCT, UUID.randomUUID(), null,
                SearchIndexOutbox.OP_UPSERT, now.minusSeconds(1));
        later.setNextAttemptAt(now.plusSeconds(600)); // backing off
        outboxRepository.save(later);

        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<List<UUID>> holder = CompletableFuture.supplyAsync(() -> tx().execute(s -> {
            List<UUID> ids = outboxRepository.claimDue(now, 1).stream().map(SearchIndexOutbox::getId).toList();
            claimed.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ids;
        }));
        assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();

        // While the first transaction holds the oldest row, a second one skips it.
        List<UUID> concurrent = tx().execute(s ->
                outboxRepository.claimDue(now, 10).stream().map(SearchIndexOutbox::getId).toList());
        release.countDown();

        assertThat(holder.get(10, TimeUnit.SECONDS)).containsExactly(first.getId());
        assertThat(concurrent).containsExactly(second.getId());
    }

    @Test
    void markPublished_andPurge_removeOnlyOldPublishedRows() {
        Instant now = Instant.now();
        SearchIndexOutbox old = outboxRepository.save(SearchIndexOutbox.of(
                SearchIndexOutbox.PRODUCT, UUID.randomUUID(), null, SearchIndexOutbox.OP_UPSERT, now));
        SearchIndexOutbox pending = outboxRepository.save(SearchIndexOutbox.of(
                SearchIndexOutbox.PRODUCT, UUID.randomUUID(), null, SearchIndexOutbox.OP_UPSERT, now));

        outboxRepository.markPublished(List.of(old.getId()), now.minusSeconds(30 * 86400L));
        assertThat(outboxRepository.countByPublishedAtIsNull()).isEqualTo(1);

        assertThat(outboxRepository.deletePublishedBefore(now.minusSeconds(7 * 86400L))).isEqualTo(1);
        assertThat(outboxRepository.findAll()).extracting(SearchIndexOutbox::getId).containsExactly(pending.getId());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    private Company company() {
        User owner = createActiveUser("outbox-" + UUID.randomUUID() + "@example.com", "Password1!");
        Company c = new Company();
        c.setOwner(owner);
        c.setName("Outbox Co " + UUID.randomUUID());
        return companyRepository.save(c);
    }

    private Product product(Company company, UUID marketplaceId) {
        Product p = new Product();
        p.setCompany(company);
        p.setName("Outbox Widget");
        p.setPrice(new BigDecimal("9.99"));
        p.setStatus(ProductStatus.ACTIVE);
        p.setMarketplaceId(marketplaceId);
        return productRepository.save(p);
    }
}
