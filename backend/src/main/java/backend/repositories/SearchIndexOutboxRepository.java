package backend.repositories;

import backend.models.core.SearchIndexOutbox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SearchIndexOutboxRepository extends JpaRepository<SearchIndexOutbox, UUID> {

    /**
     * Claims up to {@code limit} due rows for this transaction. {@code SKIP LOCKED} lets several
     * application instances relay concurrently without double-claiming a row; locks are released
     * when the caller's transaction ends.
     */
    @Query(value = """
            SELECT * FROM search_index_outbox
            WHERE published_at IS NULL AND next_attempt_at <= :now
            ORDER BY created_at
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<SearchIndexOutbox> claimDue(@Param("now") Instant now, @Param("limit") int limit);

    @Transactional
    @Modifying
    @Query("UPDATE SearchIndexOutbox o SET o.publishedAt = :now WHERE o.id IN :ids")
    int markPublished(@Param("ids") Collection<UUID> ids, @Param("now") Instant now);

    @Transactional
    @Modifying
    @Query("DELETE FROM SearchIndexOutbox o WHERE o.publishedAt IS NOT NULL AND o.publishedAt < :cutoff")
    int deletePublishedBefore(@Param("cutoff") Instant cutoff);

    long countByPublishedAtIsNull();

    /**
     * Distinct aggregates that changed at or after {@code since} — the replay set after an index
     * rollover, covering writes this instance didn't mirror (other instances, failed mirrors).
     */
    @Query("SELECT DISTINCT o.aggregateId FROM SearchIndexOutbox o WHERE o.aggregateType = :type AND o.createdAt >= :since")
    List<UUID> findAggregateIdsChangedSince(@Param("type") String aggregateType, @Param("since") Instant since);

    /**
     * Set-based enqueue of a REFRESH row for every product a company owns — used when a
     * company-wide derived field changes (vendor status, promotion rules) without loading the
     * products into memory.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO search_index_outbox
                (id, aggregate_type, aggregate_id, marketplace_id, operation, created_at, next_attempt_at, attempts)
            SELECT gen_random_uuid(), 'PRODUCT', p.id, p.marketplace_id, 'REFRESH', :now, :now, 0
            FROM products p
            WHERE p.company_id = :companyId
            """, nativeQuery = true)
    int enqueueRefreshForCompany(@Param("companyId") UUID companyId, @Param("now") Instant now);

    /** As {@link #enqueueRefreshForCompany} but limited to the company's listings on one marketplace. */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO search_index_outbox
                (id, aggregate_type, aggregate_id, marketplace_id, operation, created_at, next_attempt_at, attempts)
            SELECT gen_random_uuid(), 'PRODUCT', p.id, p.marketplace_id, 'REFRESH', :now, :now, 0
            FROM products p
            WHERE p.company_id = :companyId AND p.marketplace_id = :marketplaceId
            """, nativeQuery = true)
    int enqueueRefreshForCompanyOnMarketplace(@Param("companyId") UUID companyId,
                                              @Param("marketplaceId") UUID marketplaceId,
                                              @Param("now") Instant now);
}
