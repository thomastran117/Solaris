package backend.models.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * Remembers which order an {@code Idempotency-Key} created. Written in the transaction that
 * reserves the stock, so the order and its key are committed together or not at all.
 */
@Entity
@Getter
@NoArgsConstructor
@Table(name = "order_requests")
public class OrderRequest {

    @Id
    private UUID id;

    /** Whose key it is, e.g. {@code user:<id>}. */
    @Column(nullable = false, length = 100)
    private String scope;

    @Column(nullable = false, length = 64)
    private String keyHash;

    /** Fingerprint of the request body; the same key with another body is a client error. */
    @Column(nullable = false, length = 64)
    private String requestHash;

    /** Null only inside the transaction that is creating the order. */
    @Column
    private UUID orderId;

    @Column(nullable = false)
    private Instant createdAt;
}
