package backend.models.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * One pending (or published) search-index change. Written in the same transaction as the domain
 * change by {@code SearchIndexOutboxWriter}; drained to Kafka by {@code SearchOutboxRelay}.
 *
 * <p>Rows carry only identifiers: the indexing consumer always re-reads current PostgreSQL state,
 * so the projection converges on the latest committed data regardless of event order.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "search_index_outbox")
public class SearchIndexOutbox {

    public static final String PRODUCT = "PRODUCT";
    public static final String BUNDLE = "BUNDLE";

    /** Searchable fields changed (name, price, status, attributes…). */
    public static final String OP_UPSERT = "UPSERT";
    /** Only derived fields changed (stock, variants, images, promotions, vendor status). */
    public static final String OP_REFRESH = "REFRESH";
    /** The aggregate was deleted. */
    public static final String OP_DELETE = "DELETE";

    @Id
    @org.hibernate.annotations.UuidGenerator(style = org.hibernate.annotations.UuidGenerator.Style.TIME)
    private UUID id;

    @Column(nullable = false, length = 20)
    private String aggregateType;

    @Column(nullable = false)
    private UUID aggregateId;

    @Column
    private UUID marketplaceId;

    @Column(nullable = false, length = 10)
    private String operation;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant nextAttemptAt;

    @Column
    private Instant publishedAt;

    @Column(nullable = false)
    private int attempts = 0;

    @Column(length = 500)
    private String lastError;

    public static SearchIndexOutbox of(String aggregateType, UUID aggregateId, UUID marketplaceId,
                                       String operation, Instant now) {
        SearchIndexOutbox row = new SearchIndexOutbox();
        row.aggregateType = aggregateType;
        row.aggregateId = aggregateId;
        row.marketplaceId = marketplaceId;
        row.operation = operation;
        row.createdAt = now;
        row.nextAttemptAt = now;
        return row;
    }
}
